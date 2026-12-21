package com.maxos.app.browser

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Google sign-in detection and engine routing. Only code calls this; page text is data, never instructions. */
object BrowserRouter {
    private val GOOGLE = Regex(
        "(sign in with google|continue with google|mag-sign in gamit ang google|accounts\\.google\\.com|google\\.com/o/oauth2|oauth2\\.googleapis\\.com)",
        RegexOption.IGNORE_CASE
    )
    private val SENSITIVE_URL = Regex("^(file|content|javascript|data|intent|blob):", RegexOption.IGNORE_CASE)

    fun needsGoogleEngine(url: String, pageText: String): Boolean = GOOGLE.containsMatchIn(url) || GOOGLE.containsMatchIn(pageText.take(4_000))

    fun isSensitive(url: String, domains: List<String>): Boolean {
        val host = hostOf(url) ?: return false
        val labels = host.split('.')
        return domains.any { raw ->
            val d = raw.lowercase().trim()
            d.isNotEmpty() && labels.any { label -> label == d || label.startsWith(d) || label.endsWith(d) }
        }
    }

    /** Only web pages are allowed; local files, content providers and model-invented script URLs are refused. */
    fun isAllowedUrl(url: String): Boolean {
        val u = url.trim()
        if (u.equals("about:blank", true)) return true
        if (SENSITIVE_URL.containsMatchIn(u)) return false
        if (!u.startsWith("https://", true) && !u.startsWith("http://", true)) return false
        return hostOf(u) != null
    }

    fun hostOf(url: String): String? = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull()?.takeIf { it.isNotBlank() }

    fun engineFor(url: String, google: Boolean, prefs: SiteEnginePrefs?): String {
        val host = hostOf(url) ?: return WEBVIEW
        if (google) return CHROME
        return prefs?.engineFor(host) ?: WEBVIEW
    }

    fun searchUrl(query: String): String = "https://duckduckgo.com/?q=" + com.maxos.app.skills.uriEncode(query)

    /** Turns what the user typed into a page URL or a search. Bad schemes become searches. */
    fun normalizeAddress(input: String): String {
        val text = input.trim()
        if (text.isEmpty()) return "about:blank"
        if (text.equals("about:blank", true)) return "about:blank"
        if (text.startsWith("https://", true) || text.startsWith("http://", true)) {
            return if (isAllowedUrl(text)) text else searchUrl(text)
        }
        if (text.contains("://") || text.startsWith("javascript:", true) || text.startsWith("file:", true) ||
            text.startsWith("content:", true) || text.startsWith("data:", true)
        ) {
            return searchUrl(text)
        }
        val hostLike = Regex("^[A-Za-z0-9-]+(\\.[A-Za-z0-9-]+)+(?::\\d+)?(/.*)?$")
        return when {
            hostLike.matches(text) -> "https://$text"
            text.startsWith("localhost", true) -> "http://$text"
            else -> searchUrl(text)
        }
    }

    const val WEBVIEW = "webview"
    const val CHROME = "chrome"
}

/** Per-app browser stores: site engine preferences and encrypted local history. */
class BrowserStores(val sitePrefs: SiteEnginePrefs, val history: BrowserHistoryStore)

fun browserStores(context: android.content.Context): BrowserStores {
    val prefs = com.maxos.app.storage.securePrefs(context.applicationContext, "maxos_browser")
    return BrowserStores(
        SiteEnginePrefs({ prefs.getString(it, null) }, { k, v -> prefs.edit().putString(k, v).apply() }),
        BrowserHistoryStore({ prefs.getString(it, null) }, { k, v -> prefs.edit().putString(k, v).apply() })
    )
}

/** Remembers which engine a site needs (for example Chrome after a Google sign-in). */
class SiteEnginePrefs(private val load: (String) -> String?, private val save: (String, String?) -> Unit) {
    private val json = Json { ignoreUnknownKeys = true }
    private var map: Map<String, String> = load(KEY)?.let { runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull() }.orEmpty()

    fun engineFor(host: String): String? = map[host.lowercase()]
    fun setEngine(host: String, engine: String) {
        val h = host.lowercase()
        if (h.isBlank() || engine !in setOf(BrowserRouter.WEBVIEW, BrowserRouter.CHROME)) return
        map = (map + (h to engine)).entries.toList().takeLast(100).associate { it.toPair() }
        save(KEY, json.encodeToString(map))
    }
    fun clear() {
        map = emptyMap()
        save(KEY, null)
    }
    fun all(): Map<String, String> = map.toMap()

    companion object {
        const val KEY = "site_engines"
    }
}

@Serializable
data class HistoryEntry(val url: String, val title: String, val at: Long)

/** Bounded browsing history, kept on the phone and never sent to a model except when the user asks. */
class BrowserHistoryStore(
    private val load: (String) -> String?,
    private val save: (String, String?) -> Unit,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val max: Int = 200
) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun read(): List<HistoryEntry> = load(KEY)?.let { runCatching { json.decodeFromString<List<HistoryEntry>>(it) }.getOrNull() }.orEmpty()

    @Synchronized
    fun record(url: String, title: String = "") {
        if (!BrowserRouter.isAllowedUrl(url) || url == "about:blank") return
        val clean = url.trim().take(1000)
        val list = (read().filterNot { it.url == clean } + HistoryEntry(clean, title.trim().take(160), clock())).takeLast(max)
        save(KEY, json.encodeToString(list))
    }

    fun recent(limit: Int = 50): List<HistoryEntry> = read().asReversed().take(limit.coerceIn(1, max))

    fun clear() = save(KEY, null)

    companion object {
        const val KEY = "browser_history"
    }
}

/** Up to five tabs with deterministic list/switch/close behavior, used by the web_tabs tool. */
class BrowserTabs(private val maxTabs: Int = 5) {
    data class Tab(val url: String, val title: String = "")

    private val tabs = mutableListOf(Tab("about:blank"))
    var active: Int = 0
        private set

    fun list(): List<Tab> = tabs.toList()
    fun activeUrl(): String = tabs[active].url

    /** Opens a URL in the active tab unless [newTab] is true or the tab is full. */
    fun open(url: String, newTab: Boolean = false): Int {
        if (newTab && tabs.size < maxTabs) {
            tabs += Tab(url)
            active = tabs.lastIndex
        } else {
            tabs[active] = tabs[active].copy(url = url)
        }
        return active
    }

    fun title(url: String, title: String) {
        val i = tabs.indexOfFirst { it.url == url }
        if (i >= 0) tabs[i] = tabs[i].copy(title = title.take(80))
    }

    /** 1-based index like the tool exposes; null if invalid. */
    fun switchTo(index: Int?): String? {
        val i = (index ?: return null) - 1
        if (i !in tabs.indices) return null
        active = i
        return tabs[i].url
    }

    fun close(index: Int? = null): Boolean {
        if (tabs.size <= 1) return false
        val i = (index ?: active + 1) - 1
        if (i !in tabs.indices) return false
        tabs.removeAt(i)
        if (active >= tabs.size) active = tabs.size - 1
        if (i < active) active--
        return true
    }

    fun describe(): String = buildString {
        append(tabs.size).append(" tab(s): ")
        tabs.forEachIndexed { i, t ->
            if (i > 0) append(" | ")
            if (i == active) append("*")
            append(i + 1).append(". ").append(t.title.ifBlank { t.url }.take(60))
        }
    }
}
