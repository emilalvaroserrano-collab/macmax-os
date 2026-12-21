package com.maxos.app.agent

import com.maxos.app.access.Pt
import com.maxos.app.access.SensitiveApps
import com.maxos.app.core.ActivityTracker
import com.maxos.app.core.DiagLog
import com.maxos.app.core.PendingNote
import com.maxos.app.core.SpeedLog
import com.maxos.app.coworkers.FieldFinder
import com.maxos.app.coworkers.FieldKind
import com.maxos.app.coworkers.Resolution
import com.maxos.app.coworkers.ScreenContext
import com.maxos.app.coworkers.ScreenFormatter
import com.maxos.app.coworkers.ScreenRead
import com.maxos.app.planner.TaskPlan
import com.maxos.app.skills.NeedsAccess
import com.maxos.app.skills.Skill
import com.maxos.app.skills.Step
import com.maxos.app.storage.AppMapStore
import com.maxos.app.storage.ControlMode
import com.maxos.app.storage.EffectJournal
import com.maxos.app.storage.MapPath
import com.maxos.app.storage.MemoryStore
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Executes model tool calls (§4). Actuating tools are single-flight; every call has a hard timeout
 * and can be cancelled by id. Every action passes through [guard] first.
 */
class ToolRouter(
    private val phone: PhoneController,
    private val guard: SafetyGuard,
    private val broker: ConfirmationBroker,
    private val ledger: Ledger,
    private val scope: CoroutineScope,
    private val tasks: TaskRunner? = null,
    private val snapshots: SnapshotSender? = null,
    private val onEndSession: () -> Unit = {},
    private val onHold: (id: String, question: String) -> Unit = { _, _ -> },
    private val onResolved: (id: String) -> Unit = {},
    private val effects: EffectJournal? = null,
    private val controlMode: () -> ControlMode = { ControlMode.APPROVAL },
    private val memory: MemoryStore? = null,
    skills: List<Skill> = emptyList(),
    private val timeoutMs: Long = 15_000,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val activity: ActivityTracker = ActivityTracker(clock),
    private val annotate: (suspend (String, String) -> ToolResult)? = null,
    private val actionDelay: () -> Long = { 0L },
    private val canConfirm: () -> Boolean = { true },
    private val canAct: () -> Boolean = { true },
    private val forgetConversation: () -> Unit = {}
) {
    private val actuation = Mutex()
    private val skillFor = skills.flatMap { s -> s.tools.map { it to s } }.toMap()
    private val heldSkills = ConcurrentHashMap<String, suspend () -> ToolResult>()
    private val waiters = ConcurrentHashMap<String, CompletableDeferred<ToolResult>>()
    private val inFlight = ConcurrentHashMap<String, Deferred<ToolResult>>()

    /** What a cancelled batch was doing when it stopped, for its (cancelled) result. */
    private val interrupts = ConcurrentHashMap<String, String>()

    @Volatile private var speechAt: Long? = null

    /** The user finished speaking: the next action's latency is measured from here (A2). */
    fun noteUserSpeech() {
        speechAt = clock()
    }

    suspend fun execute(call: ToolCall): ToolResult {
        val started = clock()
        val job = scope.async { guarded(call) }
        inFlight[call.id] = job
        val result = try {
            job.await()
        } catch (e: CancellationException) {
            if (!job.isCancelled) {
                job.cancel()
                throw e
            }
            ToolResult(ToolStatus.CANCELLED, interrupts.remove(call.id) ?: "Cancelled.")
        } finally {
            inFlight.remove(call.id)
            interrupts.remove(call.id)
        }
        val ms = clock() - started
        SpeedLog.record(call.name, ms, result.screenAfter?.length ?: 0)
        DiagLog.log { "speed ${call.name} ${ms}ms" }
        ledger.record(call.name, result.status.wire, ledgerArgs(call))
        recordActivity(call.name, result)
        return result.copy(now = activity.now())
    }

    /** toolCallCancellation: a cancelled id never reports success. */
    fun cancel(ids: List<String>) = ids.forEach { inFlight[it]?.cancel() }

    /** Barge-in: stops whatever is running (a batch stops at once), but keeps held questions. */
    fun cancelInFlight() = inFlight.values.forEach { it.cancel() }

    /** Orb "stop": cancel everything, including held confirmations. */
    fun cancelAll(clearDrafts: Boolean = true) {
        cancelInFlight()
        cancelConfirmations()
        tasks?.stop(null)
        if (clearDrafts) skillFor.values.distinct().forEach { it.clearTransient() }
        lastDirect = null
    }

    fun cancelConfirmations() {
        broker.cancelAll()
        waiters.keys.toList().forEach { resolve(it, ToolResult.cancelled()) }
    }

    /** User pressed Cancel on the confirmation card. */
    fun declined(id: String) {
        broker.cancel(id)
        resolve(id, ToolResult(ToolStatus.CANCELLED, "The user declined."))
    }

    // Only access generation under actuation. Another task may leave and return to
    // an identical screen while the model is thinking.
    private var generation = 0L
    private class Binding(read: ScreenRead, val generation: Long, val interactiveOnly: Boolean = false) {
        val context = ScreenContext(read)
    }

    private var lastDirect: Binding? = null

    class Observation(val read: ScreenRead, val generation: Long) {
        val context = ScreenContext(read)
    }

    suspend fun observe(): Observation = actuation.withLock {
        Observation(if (canAct()) phone.peekScreen() else ScreenRead.SECURE, generation)
    }

    suspend fun stillCurrent(observed: Observation): Boolean = actuation.withLock {
        canAct() && generation == observed.generation && observed.context.matches(phone.peekScreen())
    }

    private fun stale() = ToolResult(
        ToolStatus.FAILED,
        "The screen changed. Nothing was pressed. Read the current screen and decide again.",
        buildJsonObject { put("reason", "stale_screen") }
    )

    /** One guarded action on behalf of the Operator, which owns the phone while it runs. */
    suspend fun operatorAct(name: String, args: JsonObject, observed: Observation): ToolResult {
        val call = ToolCall("operator", name, args)
        val started = clock()
        val r = try {
            withTimeout(timeoutMs) {
                if (name in ACTUATING) {
                    actuation.withLock {
                        if (!permitted(name) || !permitted("run_task")) return@withLock modeBlocked()
                        if (generation != observed.generation) return@withLock stale()
                        checkThenAct(call, expected = observed.context)
                    }
                } else {
                    route(call)
                }
            }
        } catch (e: TimeoutCancellationException) {
            ToolResult.failed("That took too long.")
        }
        SpeedLog.record("op:$name", clock() - started)
        DiagLog.log { "op ${call.name} ${call.sizes()} ${r.diag(name)}" }
        ledger.record("op:$name", r.status.wire, ledgerArgs(call))
        recordActivity(name, r)
        return r.copy(now = activity.now())
    }

    private fun recordActivity(name: String, result: ToolResult) {
        val tool = name.takeIf { it in ALL } ?: "unknown"
        activity.action(tool, "${tool.replace('_', ' ')}: ${result.status.wire}", result.status == ToolStatus.DONE)
    }

    private fun markActionStart() {
        speechAt?.let {
            SpeedLog.record("speech→action", clock() - it)
            speechAt = null
        }
    }

    /** For a form: each field's name with its value, of which [Ledger] keeps only the length. */
    private fun ledgerArgs(call: ToolCall): Map<String, String> = if (call.name == "fill_form") {
        formFields(call.args).toMap()
    } else {
        call.args.mapValues { (_, v) -> (v as? JsonPrimitive)?.contentOrNull ?: v.toString() }
    }

    /** Suspends until a held action was run, declined, or expired. */
    suspend fun awaitConfirmation(id: String): ToolResult = waiters[id]?.await() ?: ToolResult.cancelled()

    private fun resolve(id: String, r: ToolResult) {
        heldSkills.remove(id)
        val waiter = waiters.remove(id) ?: return
        waiter.complete(r)
        activity.pending(emptyList())
        onResolved(id)
    }

    private suspend fun guarded(call: ToolCall): ToolResult = try {
        // A batch is many actions in one call, so it gets its own, longer budget.
        withTimeout(if (call.name == "do_steps") BATCH_MS else timeoutMs) { route(call) }
    } catch (e: TimeoutCancellationException) {
        ToolResult.failed("That took too long.")
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        ToolResult.failed("Couldn't do that: ${e.message ?: e::class.simpleName}")
    }

    private fun permitted(tool: String) = BuildCapabilities.allows(tool) && when (controlMode()) {
        ControlMode.GUIDE -> tool in GUIDANCE
        ControlMode.DIRECT -> tool !in MULTI_STEP
        ControlMode.APPROVAL -> true
    }

    private fun modeBlocked() = ToolResult.blocked("This action is outside the selected control mode.")

    private suspend fun route(call: ToolCall): ToolResult {
        if (!permitted(call.name)) return modeBlocked()
        val a = call.args
        return when (call.name) {
            "read_screen" -> actuation.withLock {
                val interactive = a.bool("interactive_only") ?: false
                val read = phone.readScreen(interactive)
                lastDirect = Binding(read, generation, interactive)
                screenResult(read)
            }

            "wait_for" -> actuation.withLock {
                val text = a.str("text")
                val read = phone.waitFor(text, (a.long("timeout_ms") ?: 3_000).coerceIn(0, 8_000))
                lastDirect = Binding(read, generation)
                if (text == null || read.has(text)) screenResult(read) else ToolResult.failed("Expected text did not appear.")
            }

            "task_status" -> tasks?.status(a.str("task_id").orEmpty()) ?: noTasks()

            "stop_task" -> {
                if (a.str("task_id") == null) cancelConfirmations()
                tasks?.stop(a.str("task_id")) ?: noTasks()
            }

            "run_task" -> {
                val goal = a.str("goal") ?: return missing("goal")
                val plan = TaskPlan.parse(a["checks"]) ?: return ToolResult.failed("Use one to eight visible control checks.")
                val runner = tasks ?: return noTasks()
                val replace = a.str("replace_task_id")
                if (replace != null && runner.paused(replace)) {
                    if (goal.length > 200 || MemoryStore.isSecret(goal)) return ToolResult.blocked("Restate the task briefly without private details.")
                    actuation.withLock {
                        if (broker.hasPending()) return@withLock waiting()
                        if (!canAct() || effects?.needsReview?.value == true) return@withLock ToolResult.blocked("Review the previous action before resuming.")
                        hold(HeldAction("run_task", emptyMap(), "Resume $replace and recheck progress for $goal?", false)) {
                            if (!runner.paused(replace) || !canAct()) ToolResult.cancelled() else runner.run(goal, plan, replace, resumeApproved = true)
                        }
                    }
                } else {
                    runner.run(goal, plan, replace)
                }
            }

            "annotate" -> {
                if (broker.hasPending()) return waiting()
                val target = a.str("target") ?: return missing("target")
                val hint = a.str("hint")?.replace(Regex("[\\p{C}\\s]+"), " ")?.trim()?.take(48) ?: return missing("hint")
                if (hint.isBlank() || MemoryStore.isSecret(hint)) return ToolResult.blocked("Use a short, non-private hint.")
                annotate?.invoke(target, hint) ?: ToolResult.failed("Can't show a hint here.")
            }

            "look_at_screen" -> actuation.withLock {
                val before = Binding(phone.peekScreen(), generation)
                val result = snapshots?.lookAtScreen(a.str("reason")) ?: return@withLock ToolResult.failed("Screenshots aren't available yet.")
                if (result.status == ToolStatus.DONE) lastDirect = before
                result
            }

            "end_session" -> {
                onEndSession()
                ToolResult.done("Goodbye.")
            }

            "remember_note" -> remember(a.str("text") ?: return missing("text"))

            "forget" -> forget(a)

            "whats_happening" -> ToolResult.done("Here's what I'm doing now.", activity.state.value.toJson())

            "forget_conversation" -> {
                tasks?.stop(null)
                cancelConfirmations()
                lastDirect = null
                skillFor.values.distinct().forEach { it.clearTransient() }
                forgetConversation()
                ToolResult.done("Forgotten. This conversation won't be remembered.")
            }

            "confirm_action" -> confirm(a)

            in ACTUATING -> {
                if (tasks?.running == true) return ToolResult.blocked("A background task is using the phone. Say stop to cancel it.")
                actuation.withLock {
                    if (tasks?.running == true) return@withLock ToolResult.blocked("A background task is using the phone.")
                    val observed = lastDirect?.takeUnless { call.name == "open_app" || call.name == "go" }
                    if (observed != null && observed.generation != generation) return@withLock stale()
                    val result = checkThenAct(call, expected = observed?.context, interactive = observed?.interactiveOnly == true)
                    if (result.status == ToolStatus.DONE && canAct()) {
                        val read = phone.peekScreen()
                        if (read.text == result.screenAfter || read.withHints() == result.screenAfter) lastDirect = Binding(read, generation)
                    }
                    result
                }
            }

            in skillFor -> runSkill(skillFor.getValue(call.name), call)

            else -> ToolResult.failed("Unknown tool ${call.name}.")
        }
    }

    /** Notes are saved only at the user's request, and never from a private screen. */
    private suspend fun remember(text: String): ToolResult {
        val m = memory?.takeIf { it.enabled } ?: return memoryOff()
        if (MemoryStore.isSecret(text)) return ToolResult.blocked("Passwords, codes, card and account numbers are never saved.")
        if (!broker.userAskedToRemember()) return ToolResult.blocked("Notes are saved only when the user asks. Don't save this.")
        val screen = runCatching { phone.readScreen(false) }.getOrNull()
        if (screen != null && (screen.secure || SensitiveApps.isSensitive(screen.packageName))) return ToolResult.blocked("Nothing is saved while a private screen is open.")
        m.remember(text)
        return ToolResult.done("Saved as [${m.facts.first { it.text.equals(m.clean(text), ignoreCase = true) }.id}].")
    }

    private fun forget(a: JsonObject): ToolResult {
        val m = memory ?: return memoryOff()
        if (a.bool("everything") == true) {
            m.forgetEverything()
            return ToolResult.done("Everything was forgotten.")
        }
        val id = a.int("id") ?: return missing("id")
        return if (m.forget(id)) ToolResult.done("Forgotten.") else ToolResult.failed("There is no note [$id].")
    }

    private fun memoryOff() = ToolResult.failed("Max notes are turned off in Settings.")

    private suspend fun checkThenAct(call: ToolCall, edge: MapPath? = null, expected: ScreenContext? = null, interactive: Boolean = false): ToolResult {
        val a = call.args
        // Also stops the agent from pressing its own Approve button.
        if (broker.hasPending()) return ToolResult.blocked("Waiting for the user to confirm the last question.")
        if (!permitted(call.name)) return modeBlocked()
        if (!canAct()) return ToolResult.blocked("Phone control is paused.")
        if (call.name != "do_steps") delay(actionDelay())
        currentCoroutineContext().ensureActive()
        if (!permitted(call.name)) return modeBlocked()
        if (!canAct()) return ToolResult.blocked("Phone control is paused.")
        // Rebind the controller's node IDs only to an equivalent observation.
        val current = if (expected == null) phone.peekScreen() else phone.readScreen(interactive)
        if (expected != null && !expected.matches(current)) return stale()
        val origin = if (interactive) phone.peekScreen() else current
        val bound = ScreenContext(origin)
        generation++
        if (call.name == "do_steps") return doSteps(call.id, a)
        if (edge != null && phone.peekScreen().mapId != edge.from) return ToolResult.failed("The app changed before the tap.")
        if (call.name == "fill_form") {
            markActionStart()
            return fillForm(a)
        }
        val info = when (call.name) {
            "tap_xy" -> phone.inspectAt(a.int("x") ?: return missing("x"), a.int("y") ?: return missing("y"))

            "tap" -> phone.inspect(a.str("target") ?: return missing("target"))

            "double_tap", "long_press" -> phone.inspect(a.str("target") ?: return missing("target"))

            "swipe", "drag" -> strokeInfo(a.str("from") ?: return missing("from"), a.str("to") ?: return missing("to"))

            "draw_path" -> {
                val first = parsePoints(a.str("points").orEmpty())?.firstOrNull() ?: return missing("points")
                phone.inspectAt(first.x.toInt(), first.y.toInt())
            }

            "type_text" -> phone.inspectField(a.str("target"), broker.recentWords())

            "scroll", "pinch" -> phone.inspect(a.str("target"))

            else -> phone.inspect(null)
        }
        if (info?.secureScreen == true || info?.password == true || SensitiveApps.isSensitive(info?.packageName)) {
            activity.privateScreen(true)
        } else {
            activity.location(info?.packageName)
        }
        if (!origin.secure && !bound.matches(phone.peekScreen())) return stale()
        val text = a.str("text")
        val ctx = ActionContext(
            tool = call.name,
            packageName = info?.packageName,
            label = if (call.name in PRESSES) info?.label ?: a.str("target").orEmpty() else info?.label.orEmpty(),
            submit = a.bool("submit") ?: (call.name == "press_key" && a.str("key") == "enter"),
            targetPassword = info?.password ?: false,
            secureScreen = info?.secureScreen ?: false,
            textFromUser = text == null || broker.userSaid(text)
        )
        val secretOk = ctx.targetPassword
        return when (val v = guard.check(ctx)) {
            is Verdict.Block -> ToolResult.blocked(v.message)

            is Verdict.Hold -> {
                val q = question(call, ctx, v)
                hold(HeldAction(call.name, a.toStringMap(), q, v.approveTap, info?.label.orEmpty(), info?.packageName, bound))
            }

            Verdict.Allow -> act(call.name, a.toStringMap(), secretOk, edge = edge)
        }
    }

    /** "x,y;x,y" in last-screenshot pixels, or null when malformed. */
    private fun parsePoints(raw: String): List<Pt>? = raw.split(';').mapNotNull { part ->
        val xy = part.split(',').map { it.trim().toIntOrNull() }
        if (xy.size == 2 && xy.all { it != null }) Pt(xy[0]!!.toFloat(), xy[1]!!.toFloat()) else null
    }.takeIf { it.size > 1 && it.size == raw.split(';').size }

    /** A stroke counts as touching both of its ends. */
    private suspend fun strokeInfo(from: String, to: String): TargetInfo? {
        val a = phone.inspect(from) ?: return null
        val b = phone.inspect(to) ?: return a
        return a.copy(label = "${a.label} ${b.label}".trim(), secureScreen = a.secureScreen || b.secureScreen)
    }

    private fun formFields(a: JsonObject): List<Pair<String, String>> = (a["fields"] as? JsonArray).orEmpty().mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        (o.str("field") ?: return@mapNotNull null) to ((o["value"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null)
    }

    /** Fills field by field, each through the guard. Submitting is a separate, held press of the button. */
    private suspend fun fillForm(a: JsonObject): ToolResult {
        val fields = formFields(a).ifEmpty { return missing("fields") }
        val started = clock()
        val reasons = LinkedHashMap<String, String?>()
        val words = broker.recentWords()
        // A date picker stays open for the user, so it goes last.
        val (pickers, others) = fields.map { it to (phone.inspectField(it.first, words, anyControl = true)?.kind == FieldKind.PICKER) }.partition { it.second }
        for ((name, value) in (others + pickers).map { it.first }) {
            reasons[name] = if (clock() - started > FORM_MS) "Not reached yet; call fill_form again with the rest." else fillOne(name, value)
        }
        val failed = reasons.filterValues { it != null }
        val data = buildJsonObject {
            putJsonArray("fields") {
                reasons.forEach { (name, why) ->
                    addJsonObject {
                        put("field", name)
                        put("ok", why == null)
                        why?.let { put("reason", it) }
                    }
                }
            }
        }
        if (failed.isNotEmpty()) {
            return ToolResult(
                ToolStatus.FAILED,
                "Filled ${reasons.size - failed.size} of ${reasons.size} fields. Not filled: " + failed.entries.joinToString("; ") { (n, why) -> "\"$n\": $why" } + " Nothing was submitted.",
                data,
                screen()
            )
        }
        if (a.bool("submit") != true) return ToolResult.done("Filled ${reasons.size} of ${reasons.size} fields. Not submitted.", data, screen())
        return submitForm(data)
    }

    private suspend fun screen() = phone.readScreen(false).takeUnless { it.secure }?.text

    /** Null when filled, otherwise why not. */
    private suspend fun fillOne(name: String, value: String): String? {
        var info = phone.inspectField(name, "", anyControl = true)
        formVerdict(name, value, info).let { if (it is Verdict.Block) return it.message }
        if (info?.id == null) {
            if (!phone.scrollUntil(name, "down", 2).ok) return "Not on the screen."
            info = phone.inspectField(name, "", anyControl = true)
        }
        return when (val v = formVerdict(name, value, info)) {
            is Verdict.Block -> v.message
            is Verdict.Hold -> "The user has to agree first. Do this one on its own with ${if (info?.kind == FieldKind.TEXT) "type_text" else "tap"}."
            else -> phone.fillField(info?.id ?: name, value, info.secret(name)).let { o -> if (o.ok) null else o.summary }
        }
    }

    private fun TargetInfo?.secret(name: String) = this?.password == true || SensitiveFields.matches(name)

    private fun formVerdict(name: String, value: String, info: TargetInfo?): Verdict {
        val typing = info?.kind == null || info.kind == FieldKind.TEXT
        return guard.check(
            ActionContext(
                tool = if (typing) "type_text" else "tap",
                packageName = info?.packageName,
                label = if (typing) name else "$name ${info.label.orEmpty()} $value",
                targetPassword = info.secret(name),
                secureScreen = info?.secureScreen ?: false,
                textFromUser = broker.userSaid(value)
            )
        )
    }

    private suspend fun submitForm(data: JsonObject): ToolResult {
        val b = phone.findSubmit() ?: return ToolResult(ToolStatus.FAILED, "All fields are filled, but no submit button is visible. Scroll to it and tap it.", data, screen())
        val id = b.id ?: b.label
        // The rules for pressing a button, then the one for sending a form.
        val verdicts = listOf("tap", "fill_form").map { guard.check(ActionContext(it, b.packageName, b.label, submit = true, secureScreen = b.secureScreen)) }
        verdicts.firstNotNullOfOrNull { it as? Verdict.Block }?.let { return ToolResult(ToolStatus.BLOCKED, it.message, data) }
        val hold = verdicts.firstNotNullOfOrNull { it as? Verdict.Hold }
        if (hold != null) {
            val r = hold(HeldAction("tap", mapOf("target" to id), "Everything is filled in. Press \"${b.label}\"? ${hold.message}", hold.approveTap, b.label, b.packageName, ScreenContext(phone.peekScreen())))
            return r.copy(data = JsonObject(r.data.orEmpty() + data))
        }
        return act("tap", mapOf("target" to id)).let { if (it.status == ToolStatus.DONE) it.copy(summary = "Filled the form and pressed \"${b.label}\".", data = data) else it }
    }

    /** Same rules as [checkThenAct], for work that doesn't go through the screen. */
    private suspend fun runSkill(skill: Skill, call: ToolCall): ToolResult = try {
        if (broker.hasPending()) {
            waiting()
        } else {
            when (val step = skill.prepare(call.name, call.args, broker::userSaid)) {
                is Step.Result -> step.result

                is Step.Run, is Step.Ask -> actuation.withLock {
                    currentCoroutineContext().ensureActive()
                    when {
                        !permitted(call.name) -> modeBlocked()
                        call.name != "set_alarm" && !canConfirm() -> ToolResult.blocked("Unlock the phone and return control first.")
                        broker.hasPending() -> waiting()
                        step is Step.Ask -> hold(HeldAction(call.name, emptyMap(), step.question, step.approveTap), step.run)
                        step is Step.Run && call.name == "calendar" && call.args.str("action") == "add" && effects != null -> effects.run(step.run)
                        else -> (step as Step.Run).run()
                    }
                }
            }
        }
    } catch (e: NeedsAccess) {
        ToolResult.failed("${e.what} is off. Ask the user to open Max OS, tap the gear, and turn on ${e.what} under Connections.")
    }

    private fun waiting() = ToolResult.blocked("Waiting for the user to confirm the last question.")

    private fun hold(action: HeldAction, skillRun: (suspend () -> ToolResult)? = null): ToolResult {
        if (effects?.needsReview?.value == true && action.tool in TRACKED) return effects.reviewRequired()
        val id = broker.hold(action)
        skillRun?.let { heldSkills[id] = it }
        waiters[id] = CompletableDeferred()
        activity.pending(listOf(PendingNote(id, action.question, clock())))
        onHold(id, action.question)
        scope.launch {
            delay(CONFIRM_WAIT_MS)
            if (waiters.containsKey(id)) {
                broker.cancel(id)
                resolve(id, ToolResult(ToolStatus.CANCELLED, "The user did not confirm in time."))
            }
        }
        return ToolResult(
            ToolStatus.NEEDS_CONFIRMATION,
            action.question,
            buildJsonObject {
                put("confirmation_id", id)
                put("question", action.question)
                if (action.requiresApproveTap) put("approve_tap_required", true)
            }
        )
    }

    private suspend fun confirm(a: JsonObject): ToolResult {
        val id = a.str("confirmation_id") ?: return missing("confirmation_id")
        return actuation.withLock {
            currentCoroutineContext().ensureActive()
            when (val r = broker.confirm(id, a.str("user_words").orEmpty())) {
                is ConfirmResult.Denied -> {
                    if (!broker.isPending(id)) resolve(id, ToolResult(ToolStatus.CANCELLED, r.reason))
                    ToolResult.blocked(r.reason)
                }

                is ConfirmResult.Approved -> {
                    val skillRun = heldSkills.remove(id)
                    var result = ToolResult.cancelled()
                    try {
                        val action = r.action
                        val dispatch: suspend () -> ToolResult = {
                            when {
                                !permitted(action.tool) -> modeBlocked()

                                !canConfirm() || !waiters.containsKey(id) -> ToolResult.blocked("Approval is no longer active.")

                                skillRun != null -> skillRun()

                                !canAct() || !unchanged(action) -> ToolResult.blocked("The screen changed. Review it and ask again.")

                                !canAct() || !waiters.containsKey(id) -> ToolResult.blocked("Phone control is paused.")

                                else -> {
                                    generation++
                                    act(action.tool, action.args, secretOk = true, approved = true)
                                }
                            }
                        }
                        result = if (effects != null && action.tool in TRACKED) effects.run(dispatch) else dispatch()
                        if (skillRun == null && result.status == ToolStatus.DONE && canAct()) {
                            val read = phone.peekScreen()
                            if (read.text == result.screenAfter || read.withHints() == result.screenAfter) lastDirect = Binding(read, generation)
                        }
                        result
                    } finally {
                        resolve(id, result)
                    }
                }
            }
        }
    }

    private suspend fun unchanged(h: HeldAction): Boolean {
        val screen = h.screen ?: return false
        if (!screen.matches(phone.peekScreen())) return false
        val info = when (h.tool) {
            "tap_xy" -> phone.inspectAt(h.args["x"]?.toIntOrNull() ?: 0, h.args["y"]?.toIntOrNull() ?: 0)
            "swipe", "drag" -> strokeInfo(h.args["from"].orEmpty(), h.args["to"].orEmpty())
            "type_text" -> phone.inspectField(h.args["target"], broker.recentWords())
            else -> phone.inspect(h.args["target"])
        }
        return info != null && !info.secureScreen && info.label == h.label && info.packageName == h.packageName &&
            (!info.password || (h.tool == "type_text" && broker.userSaid(h.args["text"].orEmpty()))) &&
            screen.matches(phone.peekScreen())
    }

    /** Runs an already-approved action, then checks that it actually did something (A6). */
    private suspend fun act(tool: String, a: Map<String, String>, secretOk: Boolean = false, approved: Boolean = false, edge: MapPath? = null): ToolResult {
        val before = if (tool in MUST_CHANGE) phone.peekScreen() else null
        currentCoroutineContext().ensureActive()
        if (!permitted(tool)) return modeBlocked()
        if (!canAct()) return ToolResult.blocked("Phone control is paused.")
        markActionStart()
        val o = when (tool) {
            "tap" -> phone.tap(a["target"] ?: return missing("target"), a["long"].toBoolean())

            "tap_xy" -> phone.tapXy(a["x"]?.toIntOrNull() ?: return missing("x"), a["y"]?.toIntOrNull() ?: return missing("y"))

            "type_text" -> phone.typeText(
                TypeRequest(
                    text = a["text"] ?: return missing("text"),
                    target = a["target"]?.takeIf { it.isNotBlank() },
                    clearFirst = a["clear_first"].toBoolean(),
                    submit = a["submit"].toBoolean(),
                    secretOk = secretOk,
                    userWords = broker.recentWords(),
                    mayPress = { label, pkg -> mayPress(label, pkg, approved) }
                )
            )

            "press_key" -> phone.pressKey(a["key"] ?: return missing("key"))

            "scroll" -> phone.scroll(a["direction"] ?: return missing("direction"), a["target"]?.takeIf { it.isNotBlank() }, a["amount"] ?: "page")

            "scroll_until" -> phone.scrollUntil(a["text"] ?: return missing("text"), a["direction"] ?: "down", (a["max"]?.toIntOrNull() ?: 10).coerceIn(1, 10))

            "swipe" -> phone.swipe(a["from"] ?: return missing("from"), a["to"] ?: return missing("to"), (a["duration_ms"]?.toLongOrNull() ?: 400).coerceIn(250, 2_000))

            "drag" -> phone.drag(a["from"] ?: return missing("from"), a["to"] ?: return missing("to"), (a["hold_ms"]?.toLongOrNull() ?: 500).coerceIn(300, 2_000))

            "double_tap" -> phone.doubleTap(a["target"] ?: return missing("target"))

            "long_press" -> phone.longPress(a["target"] ?: return missing("target"), (a["ms"]?.toLongOrNull() ?: 700).coerceIn(500, 5_000))

            "pinch" -> phone.pinch(a["target"]?.takeIf { it.isNotBlank() }, a["direction"] ?: return missing("direction"))

            "draw_path" -> {
                val pts = parsePoints(a["points"] ?: return missing("points"))
                    ?: return ToolResult.failed("Points must look like x,y;x,y in last-screenshot pixels.")
                phone.draw(pts, (a["duration_ms"]?.toLongOrNull() ?: 1_000).coerceIn(50, 8_000))
            }

            "go" -> phone.go(a["action"] ?: return missing("action"))

            "open_app" -> phone.openApp(a["name"] ?: return missing("name"), a["screen"], a["query"])

            "navigate_app" -> return navigateApp(a["target"] ?: return missing("target"))

            else -> return ToolResult.failed("Unknown action $tool.")
        }
        if (!o.ok) {
            val data = if (o.candidates.isEmpty()) null else buildJsonObject { put("candidates", o.candidates.joinToString("; ")) }
            return ToolResult(ToolStatus.FAILED, o.summary, data, o.screenAfter)
        }
        val expected = a["expect"]?.takeIf { it.isNotBlank() }
        var after = if (expected != null) phone.waitFor(expected, EXPECT_MS) else phone.readScreen(false)
        // A cold activity may not emit its first window event until after the quiet period.
        // Observe again without dispatching the action twice.
        if (expected == null && before != null && !secretOk) {
            for (pause in listOf(120L, 240L, 400L)) {
                if (!unchangedAfter(before, after)) break
                delay(pause)
                if (!canAct()) return ToolResult.cancelled()
                after = phone.readScreen(false)
            }
        }
        noteLocation(after)
        if (tool == "tap" && !approved && !a["long"].toBoolean() && before?.mapId != null && before.packageName != null) {
            val node = (ScreenFormatter.resolve(a["target"].orEmpty(), before.index) as? Resolution.Found)?.node
            val destination = after.mapId?.takeIf {
                !after.secure && after.packageName == before.packageName && (expected == null || after.has(expected))
            }
            if (node != null) phone.maps?.recordTap(before.packageName, before.mapId, node, destination, edge?.to)
        }
        if (expected != null && !after.has(expected)) {
            return ToolResult(ToolStatus.FAILED, "${o.summary.trimEnd('.')}, but \"$expected\" didn't appear.", screenAfter = after.text.takeUnless { after.secure })
        }
        if (before != null && unchangedAfter(before, after) && !(secretOk && tool == "type_text")) {
            return ToolResult(ToolStatus.FAILED, "${o.summary.trimEnd('.')}, but nothing changed on screen.", screenAfter = after.text)
        }
        return ToolResult.done(o.summary, screenAfter = after.withHints().takeUnless { after.secure })
    }

    private fun unchangedAfter(before: ScreenRead, after: ScreenRead) = !after.secure &&
        after.packageName == before.packageName && after.hash == before.hash && before.window == after.window

    /** Re-resolve each known control under the existing actuation lock. A mismatch ends replay. */
    private suspend fun navigateApp(target: String): ToolResult {
        val maps = phone.maps ?: return ToolResult.failed("No app maps available.")
        var read = phone.readScreen(false)
        val pkg = read.packageName ?: return ToolResult.failed("No app in front.")
        val start = read.mapId ?: return ToolResult.failed("No known controls here. Read the screen.")
        val route = maps.route(pkg, start, target) ?: return ToolResult.failed("No verified path. Navigate using read_screen.")
        for (edge in route) {
            if (read.secure || read.packageName != pkg || read.mapId != edge.from) return ToolResult.failed("The app changed. Read the screen.")
            val id = read.index.entries.singleOrNull { (_, node) ->
                node.clickable && !node.editable && AppMapStore.control(node) == edge.control
            }?.key ?: return ToolResult.failed("The saved control is missing or ambiguous.")
            val step = checkThenAct(ToolCall("map", "tap", buildJsonObject { put("target", id) }), edge, ScreenContext(read))
            if (step.status != ToolStatus.DONE) return step
            read = phone.readScreen(false)
            if (read.packageName != pkg || read.mapId != edge.to || read.secure) return ToolResult.failed("The saved route changed. Read the screen.")
        }
        return ToolResult.done("The control is visible.", screenAfter = read.withHints())
    }

    private fun ScreenRead.has(expected: String) = !secure && (text.contains(expected, true) || packageName.equals(expected, true))

    private fun noteLocation(read: ScreenRead) {
        if (read.secure || SensitiveApps.isSensitive(read.packageName) || read.index.values.any { it.password }) {
            activity.privateScreen(true)
        } else {
            activity.location(read.packageName)
        }
    }

    /**
     * A1: up to 8 actions in one call, under one actuation lock. Every step goes through the guard
     * on its own; a hold stops the batch and reports what is left. Ids from the first read are
     * re-resolved by label when the screen changed under them.
     */
    private suspend fun doSteps(callId: String, a: JsonObject): ToolResult {
        val raw = (a["steps"] as? JsonArray) ?: return missing("steps")
        if (raw.size > MAX_STEPS) return ToolResult.failed("At most $MAX_STEPS steps in one call.")
        val steps = raw.map { e ->
            val o = e as? JsonObject ?: return missing("step")
            val tool = o.str("tool") ?: return missing("tool")
            if (tool !in STEP_TOOLS) return ToolResult.failed("Unsupported batch step.")
            val args = o["args"] as? JsonObject ?: return missing("args")
            tool to args
        }
        if (steps.isEmpty()) return missing("steps")
        val stopOnFail = a.bool("stop_on_fail") ?: true
        val origin = phone.readScreen(false)
        var latest = origin
        var failedCount = 0
        val results = ArrayList<JsonObject>()

        fun stepJson(tool: String, ok: Boolean, summary: String) = buildJsonObject {
            put("tool", tool)
            put("ok", ok)
            put("summary", summary.take(160))
        }

        fun stepsData(from: Int) = buildJsonObject {
            putJsonArray("steps") { results.forEach { add(it) } }
            putJsonArray("remaining") {
                for (j in from until steps.size) {
                    addJsonObject {
                        put("tool", steps[j].first)
                        put("args", steps[j].second)
                    }
                }
            }
        }

        try {
            for ((i, step) in steps.withIndex()) {
                val (tool, args) = step
                currentCoroutineContext().ensureActive()
                val fixed = retarget(args, origin, latest)
                val r = if (tool == "wait_for") {
                    val read = phone.waitFor(fixed.str("text"), (fixed.long("timeout_ms") ?: 3_000).coerceIn(0, 8_000))
                    latest = read
                    val expected = fixed.str("text")
                    if (expected != null && !read.has(expected)) ToolResult.failed("Expected text did not appear.") else screenResult(read)
                } else {
                    checkThenAct(ToolCall("$callId.$i", tool, fixed), expected = ScreenContext(latest)).also {
                        latest = phone.readScreen(false)
                    }
                }
                results += stepJson(tool, r.status == ToolStatus.DONE, r.summary)
                if (r.data?.str("reason") == "stale_screen") return r
                if (r.status == ToolStatus.NEEDS_CONFIRMATION) {
                    val data = buildJsonObject {
                        r.data?.forEach { (k, v) -> put(k, v) }
                        put("held_step", tool)
                        stepsData(i + 1).forEach { (k, v) -> put(k, v) }
                    }
                    val left = steps.size - i - 1
                    return ToolResult(
                        ToolStatus.NEEDS_CONFIRMATION,
                        "${r.summary} Stopped after $i of ${steps.size} steps; $left remain after this one.",
                        data,
                        latest.text.takeUnless { latest.secure }
                    )
                }
                if (r.status != ToolStatus.DONE) {
                    failedCount++
                    if (stopOnFail || r.status != ToolStatus.FAILED) {
                        return ToolResult(r.status, "Stopped at step ${i + 1}: ${r.summary}", stepsData(i + 1), latest.text.takeUnless { latest.secure })
                    }
                }
                if (i < steps.lastIndex) {
                    phone.settle(1_500)
                    latest = phone.readScreen(false)
                }
            }
        } catch (e: CancellationException) {
            // A4: a barge-in stops the rest, and the model is told what the field holds now.
            val field = withContext(NonCancellable) {
                val read = runCatching { phone.peekScreen() }.getOrNull() ?: return@withContext null
                if (read.secure || SensitiveApps.isSensitive(read.packageName)) return@withContext null
                read.index.values.firstOrNull { it.focused && it.editable }?.takeUnless {
                    SensitiveFields.matches(it.hint, it.viewId, FieldFinder.labelFor(it, read.index.values)) || MemoryStore.isSecret(it.label)
                }
            }
            interrupts[callId] = when {
                field == null -> "Stopped."
                field.password -> "Stopped. The password field was not read."
                else -> "Stopped while typing. The field now says \"${field.label.take(60)}\"."
            }
            throw e
        }
        val data = buildJsonObject { putJsonArray("steps") { results.forEach { add(it) } } }
        return if (failedCount == 0) {
            ToolResult.done("Did ${steps.size} steps.", data, latest.text)
        } else {
            ToolResult(ToolStatus.FAILED, "Did ${steps.size - failedCount} of ${steps.size} steps; $failedCount failed.", data, latest.text)
        }
    }

    /** Reworks an id that no longer means the same element after navigating: resolve it by its old label. */
    private fun retarget(args: JsonObject, origin: ScreenRead, now: ScreenRead): JsonObject {
        val target = args.str("target") ?: return args
        if (!ID_NODE.matches(target)) return args
        val label = origin.index[target]?.label?.takeIf { it.isNotBlank() } ?: return args
        if (now.index[target]?.label == label) return args
        return JsonObject(args + ("target" to JsonPrimitive(label)))
    }

    /** Pressing Send after typing follows the rules for tapping Send. [approved]: the user has agreed to this very submit. */
    private fun mayPress(label: String, pkg: String?, approved: Boolean): Boolean = when (guard.check(ActionContext("tap", pkg, label))) {
        Verdict.Allow -> true
        is Verdict.Hold -> approved
        is Verdict.Block -> false
    }

    private fun question(call: ToolCall, ctx: ActionContext, v: Verdict.Hold): String = when (call.name) {
        "type_text" -> if (ctx.targetPassword) v.message else "Send \"${call.args.str("text").orEmpty().take(120)}\"?"
        "press_key" -> v.message + " Press enter?"
        "swipe", "drag" -> "Move across \"${ctx.label.take(60)}\"? ${v.message}"
        "draw_path" -> "Draw a stroke here? ${v.message}"
        else -> "Tap \"${ctx.label.ifBlank { call.args.str("target").orEmpty() }.take(60)}\"? ${v.message}"
    }

    private fun screenResult(r: ScreenRead): ToolResult {
        noteLocation(r)
        return if (r.secure) {
            ToolResult.done("This screen is protected or asks for a permission, so it can't be read. The user has to do this part.", buildJsonObject { put("secure", true) })
        } else {
            ToolResult.done("Screen read.", screenAfter = r.withHints())
        }
    }

    private fun noTasks() = ToolResult.failed("Background tasks aren't available yet.")
    private fun missing(arg: String) = ToolResult.failed("Missing argument $arg.")

    companion object {
        private const val CONFIRM_WAIT_MS = 31_000L

        /** A form stops taking new fields after this, inside the 15 s every tool gets. */
        private const val FORM_MS = 9_000L
        private const val BATCH_MS = 60_000L
        private const val EXPECT_MS = 2_000L
        const val MAX_STEPS = 8
        private val ID_NODE = Regex("n\\d+", RegexOption.IGNORE_CASE)
        private val PRESSES = setOf("tap", "double_tap", "long_press")
        val ACTUATING = setOf(
            "tap",
            "tap_xy",
            "type_text",
            "press_key",
            "fill_form",
            "scroll",
            "scroll_until",
            "swipe",
            "drag",
            "double_tap",
            "long_press",
            "pinch",
            "draw_path",
            "go",
            "open_app",
            "navigate_app",
            "do_steps"
        )

        /** What a batch may run, one guarded step at a time. */
        private val TRACKED = ACTUATING + setOf("email_send", "send_sms", "phone_call", "notifications", "web_click", "web_fill", "web_type", "vault_delete")
        private val GUIDANCE = setOf("read_screen", "wait_for", "annotate", "whats_happening", "stop_task", "task_status", "end_session")
        private val MULTI_STEP = setOf("run_task", "do_steps", "navigate_app", "play_game", "code_task", "routine", "reminder")

        val STEP_TOOLS = setOf("tap", "tap_xy", "type_text", "press_key", "scroll", "scroll_until", "swipe", "long_press", "double_tap", "go", "open_app", "wait_for")

        /** Actuating tools whose result must visibly change the screen (A6). */
        val MUST_CHANGE = ACTUATING - setOf("fill_form", "do_steps", "navigate_app")

        /** Handled by [Skill]s. */
        val SKILLS = setOf(
            "list_apps",
            "web_open", "web_read", "web_click", "web_type", "web_fill", "web_scroll", "web_back",
            "web_tabs", "web_look", "web_tap", "web_drag", "web_keys", "stop_game",
            "play_game",
            "vault_save", "vault_fill", "vault_list", "vault_show", "vault_delete",
            "email_search", "email_read", "email_draft", "email_send", "email_save_attachment",
            "studio_draw", "studio_edit", "studio_look", "studio_clear", "studio_undo", "studio_scene3d",
            "studio_image", "studio_save", "studio_share", "doc_create", "doc_edit", "doc_export", "doc_open",
            "code_task", "code_run", "code_test", "code_status", "code_stop", "code_show", "code_export",
            "calendar",
            "find_contact",
            "phone_call",
            "draft_sms",
            "send_sms",
            "set_alarm",
            "navigate",
            "routine",
            "notifications",
            "reminder",
            "watch"
        )

        val ALL = ACTUATING + SKILLS + setOf(
            "read_screen",
            "wait_for",
            "task_status",
            "stop_task",
            "run_task",
            "look_at_screen",
            "annotate",
            "end_session",
            "confirm_action",
            "remember_note",
            "forget",
            "whats_happening",
            "forget_conversation"
        )

        /** Tools that read or touch the screen; their summaries quote any screen or typed text. */
        val PHONE = ACTUATING + setOf("read_screen", "wait_for", "look_at_screen", "annotate")

        /** Work without access to the screen. */
        val OFF_SCREEN = setOf("end_session", "confirm_action", "remember_note", "forget", "whats_happening", "forget_conversation") +
            SKILLS - setOf("play_game") - setOf("web_tap", "web_drag", "web_click")
    }
}

internal fun JsonObject.str(k: String): String? = (this[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
internal fun JsonObject.bool(k: String): Boolean? = runCatching { this[k]?.jsonPrimitive?.booleanOrNull }.getOrNull()
internal fun JsonObject.int(k: String): Int? = runCatching { this[k]?.jsonPrimitive?.intOrNull }.getOrNull()
internal fun JsonObject.long(k: String): Long? = runCatching { this[k]?.jsonPrimitive?.longOrNull }.getOrNull()
internal fun JsonObject.toStringMap(): Map<String, String> = entries.mapNotNull { (k, v) -> (v as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap()
