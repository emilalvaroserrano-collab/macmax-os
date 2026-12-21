package com.maxos.app.agent

import com.maxos.app.access.Pt
import com.maxos.app.coworkers.FieldKind
import com.maxos.app.coworkers.ScreenRead
import com.maxos.app.planner.TaskPlan
import com.maxos.app.storage.AppMapStore

/** What a target points at, for the SafetyGuard. [password] also covers codes, cards and account numbers. */
data class TargetInfo(
    val label: String,
    val packageName: String?,
    val password: Boolean,
    val secureScreen: Boolean,
    /** Node id on the latest read, when the target is a form field or button. */
    val id: String? = null,
    val kind: FieldKind? = null
)

/** Outcome of one physical action. */
data class ActionOutcome(
    val ok: Boolean,
    val summary: String,
    val candidates: List<String> = emptyList(),
    val screenAfter: String? = null
)

/** One `type_text`. */
data class TypeRequest(
    val text: String,
    val target: String? = null,
    val clearFirst: Boolean = false,
    val submit: Boolean = false,
    /** The user approved typing into a password or code field. */
    val secretOk: Boolean = false,
    /** What the user just said, to pick a field when no target was given. */
    val userWords: String = "",
    /** Whether a button with this label in this app may be pressed to submit; null never presses one. */
    val mayPress: ((label: String, packageName: String?) -> Boolean)? = null
)

/** The phone as the tools see it. Implemented by the accessibility service; faked in tests. */
interface PhoneController {
    val maps: AppMapStore? get() = null
    suspend fun readScreen(interactiveOnly: Boolean): ScreenRead

    /** A verification read must never change the ids the guard just inspected. */
    suspend fun peekScreen(): ScreenRead = readScreen(false)

    /** Details of [target] (id, visible text or "x,y"), or of the app on screen when null. */
    suspend fun inspect(target: String?): TargetInfo?

    /** The field [typeText] (or, with [anyControl], [fillField]) would use; null if there is none. */
    suspend fun inspectField(target: String?, userWords: String, anyControl: Boolean = false): TargetInfo?

    /** Details of whatever is under a point given in last-screenshot pixels. */
    suspend fun inspectAt(x: Int, y: Int): TargetInfo?

    /** The button that sends the form on screen, or null. */
    suspend fun findSubmit(): TargetInfo?
    suspend fun tap(target: String, long: Boolean): ActionOutcome
    suspend fun tapXy(x: Int, y: Int): ActionOutcome
    suspend fun typeText(r: TypeRequest): ActionOutcome

    /** Sets one form control, chosen by id or name. Never submits. */
    suspend fun fillField(field: String, value: String, secretOk: Boolean): ActionOutcome
    suspend fun pressKey(key: String): ActionOutcome
    suspend fun scroll(direction: String, target: String?, amount: String): ActionOutcome
    suspend fun scrollUntil(text: String, direction: String, max: Int): ActionOutcome
    suspend fun swipe(from: String, to: String, ms: Long): ActionOutcome
    suspend fun drag(from: String, to: String, holdMs: Long): ActionOutcome
    suspend fun doubleTap(target: String): ActionOutcome
    suspend fun longPress(target: String, ms: Long): ActionOutcome
    suspend fun pinch(target: String?, direction: String): ActionOutcome

    /** One continuous stroke through [points] (last-screenshot pixels) in [durationMs], for drawing/canvas apps. */
    suspend fun draw(points: List<Pt>, durationMs: Long): ActionOutcome
    suspend fun go(action: String): ActionOutcome
    suspend fun openApp(name: String): ActionOutcome
    suspend fun openApp(name: String, screen: String?, query: String?): ActionOutcome = openApp(name)
    suspend fun waitFor(text: String?, timeoutMs: Long): ScreenRead

    /** Waits for the screen to settle after an action: at least 80 ms, at most [maxMs]. */
    suspend fun settle(maxMs: Long = 1_500) {
        waitFor(null, maxMs)
    }
}

/** Background multi-step tasks (Operator). */
interface TaskRunner {
    val running: Boolean
    fun paused(id: String): Boolean
    suspend fun run(goal: String, plan: TaskPlan = TaskPlan(emptyList()), replaceId: String? = null, resumeApproved: Boolean = false): ToolResult
    fun status(taskId: String): ToolResult
    fun stop(taskId: String?): ToolResult
}

/** Takes and sends one screenshot to the model (§5.7). */
interface SnapshotSender {
    suspend fun lookAtScreen(reason: String?): ToolResult
}
