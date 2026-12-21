package com.maxos.app.skills

import com.maxos.app.access.AppMatcher
import com.maxos.app.access.LaunchableApp
import kotlinx.serialization.Serializable

/** One installed, launchable app (B1). */
data class AppEntry(
    val label: String,
    val packageName: String,
    val versionCode: Long = 0,
    /** `ApplicationInfo.category`, -1 when undefined. */
    val category: Int = -1,
    val sensitive: Boolean = false,
    val launchable: Boolean = true
)

/** A curated way into an app's own screen. [template] may hold `{query}` or `{text}`. */
@Serializable
data class DeepLink(
    val packageName: String,
    val template: String,
    /** What it opens, e.g. "YouTube search results". */
    val opens: String,
    /** The destination can message someone: the normal send hold still applies there. */
    val reachesOthers: Boolean = false
) {
    fun expand(query: String?, text: String? = null): String = template
        .replace("{query}", uriEncode(query.orEmpty()))
        .replace("{text}", uriEncode(text.orEmpty()))
}

/** Percent-encodes everything but URI unreserved characters (spaces become %20, not +). */
fun uriEncode(s: String): String = buildString {
    s.toByteArray(Charsets.UTF_8).forEach { b ->
        val c = b.toInt() and 0xFF
        if ((c.toChar().isLetterOrDigit() && c < 128) || c.toChar() in "-._~") {
            append(c.toChar())
        } else {
            append('%').append(HEX[c shr 4]).append(HEX[c and 15])
        }
    }
}

private const val HEX = "0123456789ABCDEF"

/** What the system says changed since a package sequence: the new sequence and the packages. */
data class PackageChanges(val sequence: Long, val packages: List<String>)

/**
 * Every app on the phone, always as it is right now (B1). [installedNow] is a live package query:
 * the catalog is never trusted past a refresh. Deep links exist only for installed apps, and an
 * uninstalled app is dropped from the catalog (and, through [onRemoved], from its app map).
 */
class AppCatalog(
    private val installedNow: () -> List<AppEntry>,
    private val deepLinks: List<DeepLink> = emptyList(),
    private val readSequence: () -> Long? = { null },
    private val changedSince: (Long) -> PackageChanges? = { null },
    private val saveSequence: (Long) -> Unit = {},
    private val onAdded: (AppEntry) -> Unit = {},
    private val onRemoved: (AppEntry) -> Unit = {},
    private val onUpdated: (AppEntry) -> Unit = {},
    private val onChangedPackages: (List<String>) -> Unit = {}
) {
    data class Change(
        val added: List<AppEntry> = emptyList(),
        val removed: List<AppEntry> = emptyList(),
        val updated: List<AppEntry> = emptyList(),
        val changedPackages: List<String> = emptyList()
    ) {
        val isNews get() = added.isNotEmpty() || removed.isNotEmpty() || updated.isNotEmpty()

        /** One short line for a silent update, or null. */
        fun message(): String? = when {
            removed.isNotEmpty() -> "${removed.first().label} was uninstalled."
            added.isNotEmpty() -> "${added.first().label} was installed."
            updated.isNotEmpty() -> "${updated.first().label} was updated."
            else -> null
        }
    }

    @Volatile private var apps: List<AppEntry> = emptyList()

    /** Re-reads the phone and reports what changed. Always does a full, live check. */
    @Synchronized
    fun refresh(changed: Collection<String>? = null): Change {
        val fresh = installedNow().filter { it.launchable && it.packageName.isNotBlank() }.distinctBy { it.packageName }.sortedBy { it.label.lowercase() }
        val old = apps.associateBy { it.packageName }
        val now = fresh.associateBy { it.packageName }
        val added = fresh.filter { it.packageName !in old }
        val removed = apps.filter { it.packageName !in now }
        val updated = fresh.filter { e -> old[e.packageName]?.let { it.versionCode != e.versionCode || it.label != e.label || it.category != e.category } == true }
        apps = fresh
        added.forEach(onAdded)
        removed.forEach(onRemoved)
        updated.forEach(onUpdated)
        val list = changed?.toList().orEmpty()
        if (list.isNotEmpty()) onChangedPackages(list)
        return Change(added, removed, updated, list)
    }

    /** At app/session start: asks the system what changed while Max was not running, then refreshes. */
    @Synchronized
    fun catchUp(): Change {
        val changed = changedSince(readSequence() ?: 0)
        val change = refresh(changed?.packages)
        changed?.let { saveSequence(it.sequence) }
        return change
    }

    fun all(): List<AppEntry> = apps
    fun byPackage(pkg: String): AppEntry? = apps.firstOrNull { it.packageName == pkg }
    fun isInstalled(pkg: String): Boolean = apps.any { it.packageName == pkg }

    /** Fuzzy match by name, best tier first (the same rules as open_app always used). */
    fun find(name: String): List<AppEntry> {
        byPackage(name)?.let { return listOf(it) }
        val matched = AppMatcher.match(name, apps.filter { it.launchable }.map { LaunchableApp(it.label, it.packageName) })
        return matched.mapNotNull { m -> apps.firstOrNull { it.packageName == m.packageName } }
    }

    /** Apps whose label or category matches a question like "video editing". */
    fun search(query: String?, category: String?): List<AppEntry> {
        var out = apps.filter { it.launchable }
        if (category != null) {
            val wanted = CATEGORIES.filterValues { it.contains(category, true) }.keys
            out = out.filter { it.category in wanted }
        }
        if (!query.isNullOrBlank()) {
            out = out.filter { it.label.contains(query, true) || categoryName(it.category).contains(query, true) }
        }
        return out
    }

    /** The best curated link for an app and what the user asked for, only while it is installed. */
    fun deepLink(pkg: String, screen: String? = null, query: String? = null): DeepLink? {
        if (query.isNullOrBlank() && screen.isNullOrBlank()) return null
        return linksFor(pkg).firstOrNull {
            !it.reachesOthers && "{text}" !in it.template &&
                ("{query}" in it.template) == !query.isNullOrBlank() &&
                (screen.isNullOrBlank() || it.opens.contains(screen, true))
        }
    }

    fun linksFor(pkg: String): List<DeepLink> = if (byPackage(pkg)?.sensitive == false) deepLinks.filter { it.packageName == pkg } else emptyList()

    companion object {
        /** Android's ApplicationInfo.CATEGORY_* values, by number (this file stays Android-free). */
        val CATEGORIES = mapOf(
            -1 to "Other",
            0 to "Game",
            1 to "Audio",
            2 to "Video",
            3 to "Image",
            4 to "Social",
            5 to "News",
            6 to "Maps",
            7 to "Productivity",
            8 to "Accessibility"
        )

        fun categoryName(category: Int): String = CATEGORIES[category] ?: "Other"
    }
}
