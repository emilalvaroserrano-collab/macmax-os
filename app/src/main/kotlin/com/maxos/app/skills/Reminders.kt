package com.maxos.app.skills

import com.maxos.app.agent.ToolResult
import com.maxos.app.agent.bool
import com.maxos.app.agent.int
import com.maxos.app.agent.str
import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

@Serializable
data class Place(val name: String, val lat: Double, val lng: Double)

private val WHEN: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.US)

/** Due at a local time ([at]), or on reaching or leaving a saved [place]. */
@Serializable
data class Reminder(
    val id: Int,
    val text: String,
    val at: String? = null,
    val repeat: String = "none",
    val place: String? = null,
    val leaving: Boolean = false,
    /** True if the user wants a prompt to start a task. */
    val act: Boolean = false
) {
    val time: LocalDateTime? get() = at?.let(LocalDateTime::parse)

    /** The reminder after it went off at [now], or null if it is finished. */
    fun next(now: LocalDateTime): Reminder? {
        if (repeat == "none") return null
        var t = time ?: return this
        do {
            t = if (repeat == "weekly") t.plusWeeks(1) else t.plusDays(1)
        } while (t <= now || (repeat == "weekdays" && t.dayOfWeek >= DayOfWeek.SATURDAY))
        return copy(at = t.toString())
    }

    fun describe(): String = buildString {
        append("[$id] $text")
        time?.let { append(", ").append(it.format(WHEN)) }
        place?.let { append(if (leaving) ", when leaving " else ", on arriving at ").append(it) }
        if (repeat != "none") {
            append(", repeats ").append(
                if (repeat == "weekdays") {
                    "on weekdays"
                } else if (time == null) {
                    "every time"
                } else {
                    repeat
                }
            )
        }
    }
}

class ReminderStore(private val load: (String) -> String?, private val save: (String, String?) -> Unit) {
    val all: List<Reminder> get() = read<List<Reminder>>("reminders").orEmpty()
    val places: List<Place> get() = read<List<Place>>("places").orEmpty()

    fun add(make: (Int) -> Reminder): Reminder {
        val id = maxOf(load("lastReminderId")?.toIntOrNull() ?: 0, all.maxOfOrNull { it.id } ?: 0) + 1
        save("lastReminderId", id.toString())
        val r = make(id)
        save("reminders", Json.encodeToString(all + r))
        return r
    }

    fun replace(id: Int, with: Reminder?) = save("reminders", Json.encodeToString(all.mapNotNull { if (it.id == id) with else it }))

    fun place(name: String) = places.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
    fun savePlace(p: Place) = save("places", Json.encodeToString(places.filterNot { it.name.equals(p.name, ignoreCase = true) } + p))

    private inline fun <reified T> read(key: String): T? = load(key)?.let { runCatching { Json.decodeFromString<T>(it) }.getOrNull() }
}

/** What reminders need from Android. */
interface ReminderClock {
    /** Throws [NeedsAccess] if a place reminder can't be watched. */
    fun schedule(r: Reminder)
    fun cancel(r: Reminder)
    suspend fun here(): Pair<Double, Double>?
}

class ReminderSkill(private val store: ReminderStore, private val clock: ReminderClock, private val now: () -> LocalDateTime = LocalDateTime::now) : Skill {
    override val tools = setOf("reminder")

    override suspend fun prepare(tool: String, args: JsonObject, userSaid: (String) -> Boolean): Step = when (args.str("action")) {
        "add" -> add(args)

        "save_place" -> {
            val name = args.str("place") ?: return failed("What is this place called?")
            val here = clock.here() ?: return failed("I couldn't get the phone's location. Check that Location is on.")
            store.savePlace(Place(name.trim(), here.first, here.second))
            Step.Result(ToolResult.done("Saved where the phone is now as $name."))
        }

        "cancel" -> {
            val r = store.all.firstOrNull { it.id == args.int("id") } ?: return Step.Result(list("No reminder with that id."))
            clock.cancel(r)
            store.replace(r.id, null)
            Step.Result(ToolResult.done("Cancelled: ${r.text}."))
        }

        else -> Step.Result(list("It is now ${now().withNano(0)}."))
    }

    private fun list(summary: String) = ToolResult.done(
        summary,
        buildJsonObject {
            putJsonArray("reminders") { store.all.forEach { add(it.describe()) } }
            putJsonArray("places") { store.places.forEach { add(it.name) } }
        }
    )

    private fun add(a: JsonObject): Step {
        val text = a.str("text")?.take(300) ?: return failed("What should I remind them about?")
        val repeat = a.str("repeat") ?: "none"
        if (repeat !in REPEATS) return failed("repeat must be one of ${REPEATS.joinToString()}.")
        val act = a.bool("do_it") ?: false
        val placeName = a.str("place")
        val r = if (placeName != null) {
            val p = store.place(placeName)
                ?: return failed("I don't know where $placeName is. When the user is there, use save_place. Known places: ${store.places.joinToString { it.name }.ifEmpty { "none" }}.")
            Reminder(0, text, null, repeat, p.name, a.bool("leaving") ?: false, act)
        } else {
            val at = DirectSkill.time(a.str("at")) ?: return failed("at must look like 2026-12-24T18:30. It is now ${now().withNano(0)}.")
            if (at <= now()) return failed("That time has passed. It is now ${now().withNano(0)}.")
            Reminder(0, text, at.toString(), repeat, act = act)
        }
        return if (act) {
            Step.Ask("Schedule a prompt to start ${r.describe().removePrefix("[0] ")}? Tap the notification to review it when due.") { schedule(r) }
        } else {
            Step.Run { schedule(r) }
        }
    }

    private fun schedule(r: Reminder): ToolResult {
        if (r.time?.let { it <= now() } == true) return ToolResult.blocked("That time has passed.")
        val saved = store.add { r.copy(id = it) }
        try {
            clock.schedule(saved)
        } catch (e: NeedsAccess) {
            store.replace(saved.id, null)
            throw e
        }
        return ToolResult.done("Set: ${saved.describe()}.", buildJsonObject { put("id", saved.id) })
    }

    private companion object {
        val REPEATS = listOf("none", "daily", "weekdays", "weekly")
    }
}
