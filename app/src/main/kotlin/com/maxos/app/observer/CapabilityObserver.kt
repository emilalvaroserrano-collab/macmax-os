package com.maxos.app.observer

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What the report and the Settings page show about the observer itself. */
enum class ObserverStatus(val label: String) {
    ACTIVE("ACTIVE"),
    LOCAL_ONLY("ACTIVE (local rules only)"),
    DEGRADED("DEGRADED (model unavailable, using local rules)"),
    IDLE("IDLE (no conversation running)")
}

/**
 * max-capability-observer: a silent background agent. The conversation hands it events and never
 * waits for it; a bounded queue drops the oldest turn under pressure, analysis runs one turn at a
 * time on its own scope, and any failure here stays here. It never speaks, never answers the user,
 * never runs tools. [classify] is the same text model the Operator uses (JSON in, JSON out), and
 * only turns with a local signal are sent to it, redacted.
 */
class CapabilityObserver(
    private val ledger: CapabilityLedger,
    private val classify: (suspend (String) -> String)?,
    private val useModel: () -> Boolean = { true },
    private val conversationId: String,
    private val paused: () -> Boolean = { false },
    private val onStatus: (ObserverStatus) -> Unit = {},
    private val timeoutMs: Long = 25_000,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
) {
    private val queue = Channel<TurnBundle>(capacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var user = StringBuilder()
    private val tools = ArrayList<ToolEvent>()
    private val updates = ArrayList<String>()

    init {
        onStatus(if (classify != null && useModel()) ObserverStatus.ACTIVE else ObserverStatus.LOCAL_ONLY)
        scope.launch {
            for (bundle in queue) runCatching { analyze(bundle) }
        }
    }

    @Synchronized
    fun userSaid(text: String) {
        if (paused()) return
        if (tools.isNotEmpty() || updates.isNotEmpty()) flush("")
        if (user.isNotEmpty()) user.append(' ')
        user.append(text.take(MAX_TEXT))
    }

    @Synchronized
    fun toolDone(name: String, status: String, summary: String) {
        if (paused() || tools.size >= MAX_TOOLS) return
        tools += ToolEvent(name, status, summary.take(MAX_TEXT))
    }

    @Synchronized
    fun update(text: String) {
        if (paused() || updates.size >= MAX_UPDATES) return
        updates += text.take(MAX_TEXT)
    }

    /** End of Max's turn: the exchange is complete, hand it to the worker. */
    @Synchronized
    fun maxSaid(text: String) {
        if (paused()) {
            reset()
            return
        }
        flush(text)
    }

    private fun flush(maxText: String) {
        if (user.isEmpty() && tools.isEmpty() && updates.isEmpty()) return
        val bundle = TurnBundle(conversationId, user.toString(), maxText.take(MAX_TEXT), tools.toList(), updates.toList())
        reset()
        queue.trySend(bundle)
    }

    private fun reset() {
        user = StringBuilder()
        tools.clear()
        updates.clear()
    }

    /** One exchange: local signals first; only then, maybe, the model; then the ledger. */
    suspend fun analyze(b: TurnBundle) {
        val signals = GapSignals.find(b)
        if (signals.isEmpty()) return
        val model = classify?.takeIf { useModel() }
        val found = if (model == null) {
            null
        } else {
            val answer = runCatching { withTimeoutOrNull(timeoutMs) { model(ObserverPrompt.build(b, signals, ledger.knownKeys())) } }.getOrNull()
            answer?.let { ObserverPrompt.parse(it, b.conversationId) }
        }
        onStatus(
            when {
                model == null -> ObserverStatus.LOCAL_ONLY
                found == null -> ObserverStatus.DEGRADED
                else -> ObserverStatus.ACTIVE
            }
        )
        (found ?: ObserverPrompt.fallback(b, signals)).forEach { runCatching { ledger.record(it) } }
    }

    fun close() {
        queue.close()
        scope.cancel()
        onStatus(ObserverStatus.IDLE)
    }

    private companion object {
        const val MAX_TEXT = 2_000
        const val MAX_TOOLS = 24
        const val MAX_UPDATES = 8
    }
}

/** One ledger, access gate and status per app process, shared by sessions and the Settings page. */
object ObserverHub {
    @Volatile private var ledger: CapabilityLedger? = null

    @Volatile private var gate: ObserverAccess? = null

    private val _status = MutableStateFlow(ObserverStatus.IDLE)
    val status: StateFlow<ObserverStatus> = _status

    fun setStatus(s: ObserverStatus) {
        _status.value = s
    }

    @Synchronized
    fun ledger(context: Context): CapabilityLedger = ledger ?: CapabilityLedger(SqliteCapabilityDb(context)).also { ledger = it }

    @Synchronized
    fun access(context: Context): ObserverAccess = gate ?: run {
        val prefs = context.applicationContext.getSharedPreferences("maxos_observer", Context.MODE_PRIVATE)
        ObserverAccess({ k -> prefs.getLong(k, -1).takeIf { it >= 0 } }, { k, v -> prefs.edit().putLong(k, v).apply() })
    }.also { gate = it }

    fun reports(context: Context) = ObserverReports(access(context), ledger(context), { _status.value.label })

    /** Whether redacted failing turns may go to the text model for classification. */
    fun modelAllowed(context: Context): Boolean = context.applicationContext.getSharedPreferences("maxos_observer", Context.MODE_PRIVATE).getBoolean("use_model", true)

    fun setModelAllowed(context: Context, on: Boolean) {
        context.applicationContext.getSharedPreferences("maxos_observer", Context.MODE_PRIVATE).edit().putBoolean("use_model", on).apply()
    }
}
