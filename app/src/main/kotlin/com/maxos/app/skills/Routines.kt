package com.maxos.app.skills

import com.maxos.app.agent.ToolResult
import com.maxos.app.agent.str
import com.maxos.app.storage.MemoryStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.putJsonArray

@Serializable
data class Routine(val name: String, val steps: List<String>, val apps: Map<String, String> = emptyMap())

class RoutineStore(private val load: (String) -> String?, private val save: (String, String?) -> Unit) {
    val all: List<Routine> get() = load(KEY)?.let { runCatching { Json.decodeFromString<List<Routine>>(it) }.getOrNull() }.orEmpty()

    fun find(name: String) = all.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

    fun put(r: Routine) = write(all.filterNot { it.name.equals(r.name, ignoreCase = true) } + r)

    fun remove(name: String): Boolean {
        val left = all.filterNot { it.name.equals(name.trim(), ignoreCase = true) }
        return (left.size < all.size).also { write(left) }
    }

    private fun write(list: List<Routine>) = save(KEY, Json.encodeToString(list.takeLast(50)))

    private companion object {
        const val KEY = "routines"
    }
}

/** Something the user did while showing Max a task. */
data class Gesture(val app: String, val kind: Kind, val text: String = "") {
    enum class Kind { TAP, TYPE, PASSWORD, PRIVATE }
}

/** Turns what the user does on screen into steps in plain words. */
class TeachRecorder {
    private val gestures = ArrayList<Gesture>()

    @Synchronized
    fun add(g: Gesture) {
        val last = gestures.lastOrNull()
        if (last == g) return
        // Every keystroke reports the whole field, so only the latest text counts.
        if (g.kind == Gesture.Kind.TYPE && last?.kind == Gesture.Kind.TYPE && last.app == g.app) gestures.removeAt(gestures.lastIndex)
        if (gestures.size < MAX) gestures += g
    }

    @Synchronized
    fun steps(): List<String> {
        val out = ArrayList<String>()
        var app = ""
        for (g in gestures) {
            if (g.kind == Gesture.Kind.PRIVATE) {
                out += "Ask the user to do their part in ${g.app} (private app, not recorded)"
                app = ""
                continue
            }
            if (g.app != app) out += "Open ${g.app}"
            app = g.app
            when (g.kind) {
                Gesture.Kind.TAP -> if (g.text.isNotBlank()) out += "Tap \"${g.text.take(60)}\""
                Gesture.Kind.TYPE -> out += if (MemoryStore.isSecret(g.text)) "Ask the user what to type" else "Type \"${g.text.take(200)}\""
                else -> out += "Ask the user to enter their password"
            }
        }
        return out.distinctConsecutive()
    }

    private fun List<String>.distinctConsecutive() = filterIndexed { i, s -> i == 0 || this[i - 1] != s }

    companion object {
        private const val MAX = 60

        /** Non-null while the user is teaching; the accessibility service reports to it. */
        @Volatile
        var active: TeachRecorder? = null
    }
}

/** Named lists of steps, told or shown once and run by name. */
class RoutineSkill(
    private val store: RoutineStore,
    private val catalog: suspend () -> AppCatalog? = { null },
    private val canWatch: () -> Boolean
) : Skill {
    override val tools = setOf("routine")

    override suspend fun prepare(tool: String, args: JsonObject, userSaid: (String) -> Boolean): Step {
        val action = args.str("action")
        if (action == "teach_start") return teach()
        if (action == "list") return Step.Result(listed("These are saved.", store.all.map { it.name }))
        val name = args.str("name")?.trim()?.take(60) ?: return failed("What is the routine called?")
        return when (action) {
            "save" -> save(name, (args["steps"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.take(300) }.filter { it.isNotEmpty() })

            "teach_stop" -> {
                val steps = TeachRecorder.active?.steps() ?: return failed("Nobody was teaching. Use teach_start first.")
                TeachRecorder.active = null
                save(name, steps)
            }

            "delete" -> if (store.remove(name)) Step.Result(ToolResult.done("Deleted $name.")) else unknown(name)

            "run" -> {
                val r = store.find(name) ?: return unknown(name)
                val installed = catalog()
                if (installed != null) {
                    val missing = r.apps.entries.firstOrNull { !installed.isInstalled(it.value) }
                    if (missing != null) return failed("${missing.key} is missing. Ask the user to reinstall it or update this routine.")
                    val absent = openNames(r.steps).firstOrNull { it !in r.apps && installed.find(it).isEmpty() }
                    if (absent != null) return failed("$absent is missing. Check the app before running this routine.")
                }
                Step.Result(listed("Now do these steps in order with your tools, then tell the user how it went. Normal safety rules apply.", r.steps))
            }

            else -> failed("Unknown action.")
        }
    }

    private fun teach(): Step {
        if (!canWatch()) return failed("Phone control is off, so I can't see what the user does. They can describe the steps instead.")
        TeachRecorder.active = TeachRecorder()
        return Step.Result(ToolResult.done("Recording taps and typing. Ask the user to do the task and say when they're finished. Don't touch the phone meanwhile."))
    }

    private fun openNames(steps: List<String>) = steps.filter { it.startsWith("Open ", true) }.map { it.drop(5).trim().trimEnd('.') }

    private suspend fun save(name: String, steps: List<String>): Step {
        if (steps.isEmpty()) return failed("There are no steps to save.")
        if (steps.any(MemoryStore::isSecret)) return Step.Result(ToolResult.blocked("Steps can't contain passwords, codes or card numbers. Use \"ask the user\" for that step."))
        val installed = catalog()
        val packages = openNames(steps.take(30)).mapNotNull { label ->
            installed?.find(label)?.singleOrNull()?.let { label to it.packageName }
        }.toMap()
        store.put(Routine(name, steps.take(30), packages))
        return Step.Result(listed("Saved as $name. Read the steps back briefly so the user can correct them.", steps.take(30)))
    }

    private fun unknown(name: String) = Step.Result(listed("No routine called $name. Saved ones are listed.", store.all.map { it.name }, ok = false))

    private fun listed(summary: String, items: List<String>, ok: Boolean = true): ToolResult {
        val data = buildJsonObject { putJsonArray("items") { items.forEach { add(it) } } }
        return if (ok) ToolResult.done(summary, data) else ToolResult.failed(summary, data)
    }
}
