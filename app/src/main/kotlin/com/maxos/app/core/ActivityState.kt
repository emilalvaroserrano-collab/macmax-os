package com.maxos.app.core

import com.maxos.app.storage.ConversationStore
import com.maxos.app.storage.SavedActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** One finished tool action, as the model and the user saw it. */
data class ActionRecord(val at: Long, val tool: String, val summary: String, val ok: Boolean)

/** One background task (Operator, GameRunner, Studio job) at its latest step. */
data class TaskRecord(
    val id: String,
    val goal: String,
    val step: Int,
    val maxSteps: Int,
    val lastAction: String = "",
    val status: String = "running",
    val at: Long = 0,
    val revision: Int = 1,
    val verified: Int = 0
)

/** A named piece of state (Studio, Browser) with the time it last changed. */
data class Note(val what: String, val at: Long)

data class PendingNote(val id: String, val question: String, val at: Long)

/**
 * What Max is doing right now, in one place (A5). Every tool, the Operator, the game runner,
 * Studio, Browser and the connectors update it; `whats_happening` and the orb chip read it.
 * Never holds screen text from private apps.
 */
data class ActivityState(
    val app: String? = null,
    val screen: String? = null,
    val tasks: List<TaskRecord> = emptyList(),
    val actions: List<ActionRecord> = emptyList(),
    val studio: Note? = null,
    val browser: Note? = null,
    val pending: List<PendingNote> = emptyList(),
    /** One system line (an app installed, a task finished) for the next now line. */
    val news: String? = null,
    /** The screen in front is secure or belongs to a sensitive app: nothing from it is recorded. */
    val privateScreen: Boolean = false,
    val changedAt: Long = 0
) {
    /** The short "now" line on every tool result: app › screen · task t2 step 6/25. */
    fun nowLine(max: Int = 150): String {
        if (privateScreen) return "Private screen"
        val parts = ArrayList<String>()
        news?.let { parts += it }
        app?.let { a -> parts += listOfNotNull(a, screen).joinToString(" › ") }
        tasks.firstOrNull { it.status == "running" }?.let { parts += "task ${it.id} step ${it.step}/${it.maxSteps}" }
        studio?.let { parts += "Studio: ${it.what}" }
        browser?.let { parts += "Browser: ${it.what}" }
        if (pending.isNotEmpty()) parts += "waiting for OK"
        if (parts.isEmpty()) actions.lastOrNull()?.let { parts += it.summary }
        return parts.joinToString(" · ").take(max)
    }

    /** Compact JSON for `whats_happening` (kept under 1.5 KB by the caps). */
    fun toJson(): JsonObject = buildJsonObject {
        if (privateScreen) {
            put("private", true)
            return@buildJsonObject
        }
        news?.let { put("news", it.take(60)) }
        app?.let { put("app", it.take(40)) }
        screen?.let { put("screen", it.take(60)) }
        if (tasks.isNotEmpty()) {
            putJsonArray("tasks") {
                tasks.take(3).forEach {
                    addJsonObject {
                        put("id", it.id)
                        put("goal", it.goal.take(60))
                        put("step", it.step)
                        put("revision", it.revision)
                        put("verified", it.verified)
                        put("of", it.maxSteps)
                        put("last", it.lastAction.take(40))
                        put("status", it.status)
                    }
                }
            }
        }
        if (actions.isNotEmpty()) {
            putJsonArray("actions") {
                actions.takeLast(5).forEach {
                    addJsonObject {
                        put("tool", it.tool)
                        put("ok", it.ok)
                        put("summary", it.summary.take(40))
                    }
                }
            }
        }
        studio?.let { put("studio", it.what.take(60)) }
        browser?.let { put("browser", it.what.take(60)) }
        if (pending.isNotEmpty()) {
            putJsonArray("pending") {
                pending.take(2).forEach {
                    addJsonObject {
                        put("id", it.id)
                        put("question", it.question.take(60))
                    }
                }
            }
        }
    }
}

/** The single writer of [ActivityState] for one session. Thread-safe through the flow's atomic update. */
class ActivityTracker(private val clock: () -> Long) {
    private val _state = MutableStateFlow(ActivityState())
    val state: StateFlow<ActivityState> = _state

    fun now(): String = _state.value.nowLine()

    fun restore(saved: SavedActivity) = change { s ->
        s.copy(
            tasks = saved.tasks.map { TaskRecord(it.id, it.goal, it.step, it.maxSteps, status = "paused", revision = it.revision, verified = it.verified) },
            studio = saved.studio?.let { Note(it, clock()) },
            browser = saved.browser?.let { Note(it, clock()) }
        )
    }

    fun location(app: String?, screen: String? = null) = change {
        it.copy(app = app, screen = screen, privateScreen = false, news = null)
    }

    fun privateScreen(private: Boolean) = change {
        if (private) it.copy(app = null, screen = null, news = null, privateScreen = true) else it.copy(privateScreen = false)
    }

    /** A system line for the next now line and silent update, e.g. "Viber was uninstalled." */
    fun news(text: String) = change { it.copy(news = text.take(90)) }

    fun action(tool: String, summary: String, ok: Boolean) = change {
        it.copy(actions = (it.actions + ActionRecord(clock(), tool, summary.take(90), ok)).takeLast(5), news = null)
    }

    fun task(t: TaskRecord) = change { s ->
        val at = t.copy(at = clock(), goal = ConversationStore.clean(t.goal) ?: "private task", lastAction = "")
        s.copy(tasks = (s.tasks.filterNot { it.id == t.id } + at).takeLast(3))
    }

    fun taskDone(id: String, status: String) = change { s ->
        s.copy(tasks = s.tasks.filterNot { it.id == id })
            .let { if (status == "done") it else it.copy(actions = (it.actions + ActionRecord(clock(), "task", "Task $id $status", false)).takeLast(5)) }
    }

    fun studio(what: String?) = change { it.copy(studio = what?.let { w -> Note(w.take(80), clock()) }) }

    fun browser(what: String?) = change { it.copy(browser = what?.let { w -> Note(w.take(80), clock()) }) }

    fun pending(notes: List<PendingNote>) = change { it.copy(pending = notes.take(2).map { n -> n.copy(question = "Awaiting approval") }) }

    private fun change(f: (ActivityState) -> ActivityState) {
        _state.update { f(it).copy(changedAt = clock()) }
    }
}

/** Lets Android-side code (the accessibility service, launcher) feed the running session's activity. */
object ActivityBridge {
    @Volatile var tracker: ActivityTracker? = null
}
