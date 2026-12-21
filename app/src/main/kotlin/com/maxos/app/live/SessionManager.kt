package com.maxos.app.live

import com.maxos.app.agent.ToolCall
import com.maxos.app.agent.ToolResult
import com.maxos.app.agent.Usage
import com.maxos.app.audio.AudioIO
import com.maxos.app.core.AgentPhase
import com.maxos.app.core.AgentState
import com.maxos.app.core.Captioner
import com.maxos.app.core.DiagLog
import com.maxos.app.core.IdleEnder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** What the session needs from the agent side. */
interface SessionTools {
    suspend fun execute(call: ToolCall): ToolResult
    fun cancel(ids: List<String>)

    /** Barge-in: stops whatever is running right now (A4). */
    fun cancelActing() = Unit
    fun takeOver() = cancelActing()
    fun steer() = takeOver()
    fun onUserSaid(text: String)
    fun onMaxSaid(text: String) = Unit

    /** Every finished Max turn, also in text-only sessions (the Capability Observer reads it). */
    fun onMaxTurnFinished(text: String) = Unit
    fun onUsage(usage: Usage)
    val busy: Boolean
    val lastTask: String?

    /** Name of the app being operated right now, or null. */
    val workingIn: String? get() = null

    /** Recent words of this session, or empty. */
    val talkSoFar: String get() = ""
}

/**
 * Wires audio <-> backend <-> tools <-> state. Transport-agnostic: wire details live in [LiveBackend].
 * Runs on a single-threaded [scope]. [onEnded] fires exactly once.
 */
class SessionManager(
    private val backend: LiveBackend,
    private val audio: AudioIO,
    private val state: MutableStateFlow<AgentState>,
    private val captioner: Captioner,
    private val idle: IdleEnder,
    scope: CoroutineScope,
    private val tools: SessionTools? = null,
    /** Frees the mic and returns what was said while connecting, starting with the wake word. */
    private val leadIn: () -> List<ByteArray> = { emptyList() },
    /** News that made the app start this session, e.g. a reminder that is due. */
    private val opening: String? = null,
    private val onEnded: (error: String?) -> Unit = {}
) {
    private val scope = CoroutineScope(scope.coroutineContext + SupervisorJob(scope.coroutineContext[Job]))
    private var ended = false
    private var ending = false
    private val userTurn = StringBuilder()
    private val maxTurn = StringBuilder()
    private var pendingSilent: String? = null

    private var audioStarted = false
    private var activeCalls = 0
    private var controlRevision = 0L
    private val recentCalls = LinkedHashSet<String>()

    fun start(firstMessage: String? = null) {
        state.value = AgentState(phase = AgentPhase.Connecting, textOnly = firstMessage != null)
        scope.launch {
            try {
                backend.connect()
                if (firstMessage == null) {
                    val early = leadIn()
                    audio.start()
                    audioStarted = true
                    early.forEach(backend::sendAudio)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                finish(t.message ?: "Could not connect")
                return@launch
            }
            idle.noteActivity()
            state.update { it.copy(phase = AgentPhase.Listening) }
            launchPipes()
            opening?.let(::pushUpdate)
            firstMessage?.let(::submit)
        }
    }

    fun enableVoice() {
        if (!state.value.ready || state.value.takenOver || ended || audioStarted) return
        try {
            audio.start()
            audioStarted = true
            state.update { it.copy(textOnly = false, muted = false) }
        } catch (e: Exception) {
            finish(e.message ?: "Could not start voice")
        }
    }

    /** Release the device, including the capture thread, while keeping this connection. */
    fun useText() {
        if (ended || !audioStarted || !state.value.ready) return
        audioStarted = false
        audio.stop()
        userTurn.clear()
        state.update { it.copy(textOnly = true, muted = false, level = 0f, phase = AgentPhase.Listening) }
    }

    fun setMuted(muted: Boolean) = state.update { it.copy(muted = muted) }

    /** Cancel work locally. No server response can restart it while the user has control. */
    fun takeOver() {
        if (ended || !state.value.ready || state.value.takenOver) return
        controlRevision++
        state.update { it.copy(takenOver = true, phase = AgentPhase.Listening, activity = null, level = 0f) }
        pendingSilent = null
        userTurn.clear()
        maxTurn.clear()
        if (audioStarted) audio.flush()
        tools?.takeOver()
        idle.noteActivity()
    }

    fun resume() {
        if (ended || !state.value.ready || !state.value.takenOver) return
        state.update { it.copy(takenOver = false) }
        pushUpdate("The user handed control back. Read the current screen before continuing. Never repeat completed actions.")
    }

    /** A typed turn is user content, never a synthetic voice transcript or payment approval. */
    fun submit(raw: String) {
        val message = raw.trim().take(MAX_MESSAGE)
        if (message.isEmpty() || ended || ending || !state.value.ready) return
        controlRevision++
        if (!state.value.takenOver) {
            if (audioStarted) audio.flush()
            tools?.steer()
        }
        userTurn.clear()
        maxTurn.clear()
        pendingSilent = null
        captioner.clear()
        idle.noteActivity()
        state.update {
            it.copy(userLine = message, captions = emptyList(), phase = AgentPhase.Thinking, takenOver = false, activity = null)
        }
        backend.sendText(message)
    }

    fun stop() = finish(null)

    fun spendingLimitReached() = finish("Your estimated session spending limit was reached. Check Usage in Settings.")

    /** App-side news for the model (§3.4). [text] is built by code, never raw screen text. */
    fun pushUpdate(text: String) {
        if (ended || state.value.takenOver) return
        idle.noteActivity()
        val silent = drainSilent()
        val body = if (silent == null) text else "$text\nContext: $silent"
        backend.sendText("(Max OS update) $body")
    }

    /**
     * A5: context that changed without Max asking. Rate-limited and latest-wins.
     * Fallback mode (default until real-device wire capture proves turnComplete:false is silent):
     * do not send a turn; attach the latest context to the next real update/tool result.
     */
    fun pushSilentUpdate(text: String) {
        if (ended || state.value.takenOver) return
        val clean = text.trim().take(MAX_SILENT)
        if (clean.isEmpty()) return
        pendingSilent = clean
    }

    private fun drainSilent(): String? = pendingSilent?.also { pendingSilent = null }

    /** Let the goodbye finish playing, then close. */
    fun endAfterGoodbye() {
        if (ending || ended) return
        ending = true
        scope.launch {
            delay(GOODBYE_MIN_MS)
            var waited = GOODBYE_MIN_MS
            while (audio.playbackRemainingMs > 0 && waited < GOODBYE_MAX_MS) {
                delay(100)
                waited += 100
            }
            finish(null)
        }
    }

    private fun launchPipes() {
        scope.launch {
            audio.micFrames.collect { if (audioStarted && !state.value.muted && !state.value.takenOver) backend.sendAudio(it) }
        }
        scope.launch {
            // The server drops a session after 120 s without client input, so keep it alive while muted.
            while (isActive) {
                delay(KEEPALIVE_MS)
                if (audioStarted && (state.value.muted || state.value.takenOver)) backend.sendAudio(SILENCE)
            }
        }
        scope.launch {
            while (isActive) {
                state.update { s ->
                    s.copy(
                        workingIn = tools?.workingIn,
                        level = when {
                            !audioStarted || s.takenOver -> 0f
                            s.phase == AgentPhase.Speaking -> audio.speakerLevel.value
                            s.muted -> 0f
                            else -> audio.micLevel.value
                        }
                    )
                }
                delay(50)
            }
        }
        // Silent updates are attached to the next real update/tool result until
        // a real-device capture proves turnComplete:false does not trigger speech.
        scope.launch {
            while (isActive) {
                delay(1_000)
                if (tools?.busy == true) idle.noteActivity()
                if (!ending && idle.isIdle()) {
                    if (state.value.textOnly || state.value.takenOver) {
                        finish(null)
                        return@launch
                    }
                    backend.sendText("(Max OS update) Nobody has spoken for two minutes. Say a short goodbye; the session is closing.")
                    endAfterGoodbye()
                }
            }
        }
        scope.launch { backend.events.collect(::onEvent) }
    }

    private fun onEvent(e: LiveEvent) {
        if (state.value.takenOver) {
            when (e) {
                is LiveEvent.ToolCalls -> {
                    e.calls.forEach { backend.sendToolResponse(it.id, it.name, ToolResult.cancelled().toJson()) }
                    return
                }

                is LiveEvent.Closed, is LiveEvent.UsageUpdate, LiveEvent.Reconnecting, is LiveEvent.Reconnected -> Unit

                else -> return
            }
        }
        when (e) {
            is LiveEvent.AudioChunk -> {
                flushUserTurn()
                idle.noteActivity()
                if (!audioStarted) return
                audio.play(e.pcm)
                state.update { it.copy(phase = AgentPhase.Speaking) }
            }

            is LiveEvent.InputTranscript -> {
                if (!audioStarted) return
                idle.noteActivity()
                if (userTurn.isEmpty()) state.update { it.copy(userLine = "") }
                userTurn.append(e.text)
                state.update {
                    it.copy(
                        userLine = (it.userLine + e.text).takeLast(160),
                        phase = if (it.phase == AgentPhase.Speaking) it.phase else AgentPhase.Thinking
                    )
                }
            }

            is LiveEvent.OutputTranscript -> {
                idle.noteActivity()
                maxTurn.append(e.text)
                state.update { it.copy(captions = if (it.textOnly) listOf(maxTurn.toString().takeLast(4000)) else captioner.onFragment(e.text)) }
            }

            LiveEvent.Interrupted -> {
                controlRevision++
                if (audioStarted) audio.flush() // barge-in: silence now
                tools?.cancelActing()
                flushMaxTurn()
                state.update { it.copy(phase = AgentPhase.Listening) }
            }

            LiveEvent.TurnComplete -> {
                flushUserTurn()
                flushMaxTurn()
                state.update { it.copy(phase = AgentPhase.Listening) }
            }

            is LiveEvent.ToolCalls -> {
                flushUserTurn() // confirm_action must see what the user just said
                e.calls.forEach(::runTool)
            }

            is LiveEvent.ToolCancelled -> tools?.cancel(e.ids)

            is LiveEvent.UsageUpdate -> tools?.onUsage(e.usage)

            LiveEvent.Reconnecting -> {
                if (audioStarted) audio.flush()
                state.update { it.copy(phase = AgentPhase.Reconnecting) }
            }

            is LiveEvent.Reconnected -> {
                state.update { if (it.phase == AgentPhase.Reconnecting) it.copy(phase = AgentPhase.Listening) else it }
                if (!e.resumed) {
                    val talk = tools?.talkSoFar.orEmpty()
                    pushUpdate(
                        "Resumed after a disconnect. Last task: ${tools?.lastTask ?: "none"}. " +
                            if (talk.isEmpty()) "Earlier conversation was lost." else "Carry on naturally. The conversation so far, as notes:\n$talk"
                    )
                }
            }

            is LiveEvent.Closed -> finish(if (e.error) e.reason ?: "Connection closed" else null)
        }
    }

    private fun runTool(call: ToolCall) {
        // A reconnect can replay a tool frame. Never dispatch the same call twice.
        if (call.id.isNotBlank() && !recentCalls.add(call.id)) {
            backend.sendToolResponse(call.id, call.name, ToolResult.blocked("Duplicate request. Check the current state before proceeding.").toJson())
            return
        }
        if (recentCalls.size > 512) recentCalls.remove(recentCalls.first())
        val revision = controlRevision
        scope.launch {
            DiagLog.log { "call ${call.id} ${call.name} ${call.sizes()}" }
            activeCalls++
            state.update { it.copy(acting = true) }
            val result = try {
                if (state.value.takenOver || revision != controlRevision) {
                    ToolResult.cancelled()
                } else {
                    val r = tools?.execute(call) ?: ToolResult.failed("Phone control isn't available.")
                    if (revision != controlRevision) {
                        ToolResult.cancelled()
                    } else {
                        drainSilent()?.let { ctx -> r.copy(summary = "${r.summary} [Context: $ctx]") } ?: r
                    }
                }
            } finally {
                activeCalls--
                if (!ended) state.update { it.copy(acting = activeCalls > 0) }
            }
            DiagLog.log { "result ${call.id} ${result.diag(call.name)}" }
            backend.sendToolResponse(call.id, call.name, result.toJson())
        }
    }

    private fun flushUserTurn() {
        if (userTurn.isEmpty()) return
        tools?.onUserSaid(userTurn.toString().trim())
        userTurn.clear()
    }

    private fun flushMaxTurn() {
        if (maxTurn.isEmpty()) return
        val text = maxTurn.toString().trim()
        if (!state.value.textOnly) tools?.onMaxSaid(text)
        tools?.onMaxTurnFinished(text)
        maxTurn.clear()
    }

    private fun finish(error: String?) {
        if (ended) return
        ended = true
        flushUserTurn()
        flushMaxTurn()
        backend.close()
        audio.stop()
        captioner.clear()
        state.value = AgentState(phase = if (error != null) AgentPhase.Error else AgentPhase.Idle, error = error)
        onEnded(error)
        scope.cancel()
    }

    companion object {
        const val MAX_MESSAGE = 2000
        const val GOODBYE_MIN_MS = 4_000L
        const val GOODBYE_MAX_MS = 12_000L
        const val KEEPALIVE_MS = 30_000L
        const val MAX_SILENT = 150
        val SILENCE = ByteArray(3_200)
    }
}
