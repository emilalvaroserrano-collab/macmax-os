package com.maxos.app.storage

import android.content.Context
import com.maxos.app.access.SensitiveApps
import com.maxos.app.agent.SensitiveFields
import com.maxos.app.coworkers.ScreenRead
import com.maxos.app.coworkers.UiNode
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class Landmark(val name: String, val viewId: String?)

@Serializable
data class MapPath(val from: String, val control: Landmark, val to: String, val successes: Int = 1, val failures: Int = 0)

@Serializable
data class AppMap(
    val packageName: String,
    val versionCode: Long,
    val screens: Map<String, List<Landmark>> = emptyMap(),
    val paths: List<MapPath> = emptyList()
)

/** A signature describes controls and activity only. Neither arbitrary labels nor action arguments
 * are representable in a learned edge. A route is advisory: the router must inspect every tap. */
class AppMapStore(
    private val load: (String) -> String?,
    private val save: (String, String?) -> Unit
) {
    private fun key(pkg: String) = "map:$pkg"

    fun map(pkg: String): AppMap? = load(key(pkg))?.let { runCatching { Json.decodeFromString<AppMap>(it) }.getOrNull() }

    @Synchronized
    fun recordScreen(pkg: String, versionCode: Long, read: ScreenRead, activity: String = ""): String? {
        if (pkg.isBlank() || read.packageName != pkg || SensitiveApps.isSensitive(pkg) || pkg.startsWith("com.maxos.app")) return null
        if (read.secure || read.index.values.any { it.password || (it.editable && SensitiveFields.matches(it.hint, it.viewId)) }) return null
        val controls = read.index.values.mapNotNull(::control)
        if (controls.isEmpty()) return null
        val marks = controls.distinct().sortedBy { it.name + it.viewId }.take(16)
        val key = hashOf(activity, marks)
        val m = map(pkg)?.takeIf { it.versionCode == versionCode } ?: AppMap(pkg, versionCode)
        if (m.screens[key] == marks) return key
        val screens = (m.screens + (key to marks)).entries.toList().takeLast(40).associate { it.toPair() }
        put(m.copy(screens = screens, paths = m.paths.filter { it.from in screens && it.to in screens }))
        return key
    }

    @Synchronized
    fun recordTap(pkg: String, from: String, node: UiNode, to: String?, expected: String? = null) {
        val m = map(pkg) ?: return
        val mark = control(node) ?: return
        if (!node.clickable || node.editable || mark !in m.screens[from].orEmpty()) return
        val old = m.paths.firstOrNull { it.from == from && it.control == mark }
        val edge = when {
            to == null || to == from || to !in m.screens || (expected != null && expected != to) ->
                old?.copy(failures = old.failures + 1) ?: return

            old?.to == to -> old.copy(successes = old.successes + 1)

            else -> MapPath(from, mark, to)
        }
        put(m.copy(paths = (m.paths - listOfNotNull(old).toSet() + edge).filter { it.failures < 3 }.takeLast(60)))
    }

    /** Shortest previously successful route to a screen containing this control. */
    fun route(pkg: String, from: String, target: String): List<MapPath>? {
        val m = map(pkg) ?: return null
        val queue = ArrayDeque<Pair<String, List<MapPath>>>()
        val seen = mutableSetOf(from)
        queue.add(from to emptyList())
        while (queue.isNotEmpty()) {
            val (here, steps) = queue.removeFirst()
            if (m.screens[here].orEmpty().any { it.name.equals(target.trim(), true) }) return steps
            if (steps.size >= 5) continue
            m.paths.filter { it.from == here }.sortedByDescending { it.successes - it.failures }.forEach {
                if (seen.add(it.to)) queue.add(it.to to (steps + it))
            }
        }
        return null
    }

    fun hint(pkg: String, hash: String): String? = map(pkg)?.paths?.filter { it.from == hash }?.takeIf { it.isNotEmpty() }
        ?.take(4)?.joinToString(", ", prefix = "Known navigation: ") { it.control.name }

    @Synchronized
    fun forget(pkg: String) {
        save(key(pkg), null)
        save(INDEX, Json.encodeToString(index() - pkg))
    }

    @Synchronized
    fun forgetAll() {
        index().forEach { save(key(it), null) }
        save(INDEX, null)
    }

    fun known(): List<AppMap> = index().asReversed().mapNotNull(::map)
    fun size(m: AppMap) = Json.encodeToString(m).toByteArray().size

    private fun index(): List<String> = load(INDEX)?.let { runCatching { Json.decodeFromString<List<String>>(it) }.getOrNull() }.orEmpty()

    private fun put(m: AppMap) {
        val packages = (index() - m.packageName) + m.packageName
        packages.dropLast(200).forEach { save(key(it), null) }
        save(key(m.packageName), Json.encodeToString(m))
        save(INDEX, Json.encodeToString(packages.takeLast(200)))
    }

    companion object {
        private const val INDEX = "map_index"
        private val names = setOf(
            "search", "home", "settings", "inbox", "compose", "library", "subscriptions", "profile", "menu",
            "more", "notifications", "explore", "account", "audio", "video", "playlists", "history", "chats",
            "favorites", "saved", "cart", "apps", "display", "storage", "network & internet", "battery", "privacy"
        )
        private val staticId = Regex("(?:action_|btn_|tab_|fab_)?(?:[a-z]+)(?:_button|_tab|_edit_text|_box|_icon)?")

        fun control(n: UiNode): Landmark? {
            if (!n.visible || !n.interactive || n.password || n.checkable) return null
            val name = (if (n.editable) n.hint else n.label)?.trim()?.lowercase() ?: return null
            if (name !in names) return null
            val id = n.viewId?.substringAfterLast('/')?.takeIf {
                staticId.matches(it) && it.split('_').all { part -> part in names || part in setOf("action", "btn", "tab", "fab", "button", "edit", "text", "box", "icon") }
            }
            return Landmark(name, id)
        }

        private fun hashOf(activity: String, controls: List<Landmark>): String {
            val bytes = "$activity|${controls.joinToString()}".toByteArray()
            return MessageDigest.getInstance("SHA-256").digest(bytes).take(12).joinToString("") { "%02x".format(it) }
        }

        private var instance: AppMapStore? = null

        @Synchronized
        fun open(context: Context): AppMapStore {
            instance?.let { return it }
            val prefs = securePrefs(context.applicationContext, "maxos_app_maps")
            return AppMapStore({ prefs.getString(it, null) }, { k, v -> prefs.edit().putString(k, v).apply() }).also { instance = it }
        }
    }
}
