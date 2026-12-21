package com.maxos.app.browser

import android.annotation.SuppressLint
import com.maxos.app.agent.ToolResult
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Fast engine: the app's own WebView tabs with the fixed, versioned agent.js. */
@SuppressLint("SetJavaScriptEnabled")
class AndroidWebEngine(private val session: BrowserSession) : BrowserEngine {
    override val engine = "webview"
    override val url get() = session.state.value.url

    override suspend fun open(target: String): ToolResult {
        if (!BrowserRouter.isAllowedUrl(target)) return ToolResult.blocked("Only http(s) pages can be opened.")
        withContext(Dispatchers.Main) { session.openUrl(target) }
        return ToolResult.done("Loaded ${target.take(200)}.")
    }

    override suspend fun digest(): PageDigest? {
        val script = "JSON.stringify(window.__maxos && window.__maxos.digest())"
        var raw = eval(script)
        if (raw == null) {
            withContext(Dispatchers.Main) { session.injectAgent() }
            delay(120)
            raw = eval(script)
        }
        return raw?.let(DigestParser::parse)
    }

    override suspend fun click(id: String) = js("click", id) == true
    override suspend fun type(id: String, text: String, submit: Boolean) = js("type", id, text, submit) == true
    override suspend fun fill(fields: List<Pair<String, String>>, submit: Boolean): Boolean {
        val arr = JSONArray()
        fields.forEach { (field, value) -> arr.put(JSONObject().put("field", field).put("value", value)) }
        return js("fill", arr, submit) == true
    }
    override suspend fun scroll(direction: String) = js("scroll", direction, "page") == true
    override suspend fun back(): Boolean = withContext(Dispatchers.Main) { session.back() }
    override suspend fun tabs(action: String, index: Int?): String = withContext(Dispatchers.Main) {
        when (action) {
            "list" -> session.describeTabs()

            "new" -> if (session.newTab()) session.describeTabs() else "At most ${BrowserSession.MAX_TABS} tabs."

            "switch" -> {
                val target = session.switchTo((index ?: 0) - 1)
                if (target) "Switched to tab $index: ${session.activeUrl().take(120)}" else "No tab $index."
            }

            "close" -> {
                val active = session.state.value.active + 1
                if (session.closeTab((index ?: active) - 1)) session.describeTabs() else "Can't close that tab."
            }

            else -> "Use list, new, switch or close."
        }
    }
    override suspend fun tap(x: Int, y: Int) = js("tap", x, y) == true
    override suspend fun drag(fromX: Int, fromY: Int, toX: Int, toY: Int) = js("drag", fromX, fromY, toX, toY) == true
    override suspend fun keys(keys: List<String>, holdMs: Long): Boolean {
        val arr = JSONArray()
        keys.forEach(arr::put)
        return js("keys", arr, holdMs) == true
    }

    override suspend fun screenshot(): ByteArray? = withContext(Dispatchers.Main) { session.screenshot() }

    override suspend fun closeTab(index: Int?): Boolean = withContext(Dispatchers.Main) {
        val active = session.state.value.active + 1
        session.closeTab((index ?: active) - 1)
    }

    /** Runs a fixed agent.js function and returns its decoded result. */
    private suspend fun js(name: String, vararg args: Any?): Any? {
        val encoded = JSONArray()
        args.forEach(encoded::put)
        val script = "(function(){try{return JSON.stringify(window.__maxos.$name.apply(null,$encoded));}catch(e){return JSON.stringify(null);}})()"
        val raw = eval(script) ?: return null
        if (raw.equals("true", true)) return true
        if (raw.equals("false", true)) return false
        return raw
    }

    /** evaluateJavascript is asynchronous: wait for its callback instead of reading the result synchronously. */
    private suspend fun eval(script: String): String? = withContext(Dispatchers.Main) {
        val web = session.activeWeb() ?: return@withContext null
        suspendCancellableCoroutine { cont ->
            runCatching {
                web.evaluateJavascript(script) { value ->
                    val decoded = decode(value)
                    if (cont.isActive) cont.resume(decoded)
                }
            }.onFailure { if (cont.isActive) cont.resume(null) }
        }
    }

    private fun decode(value: String?): String? {
        if (value == null || value == "null") return null
        return runCatching {
            when (val parsed = JSONTokener(value).nextValue()) {
                is String -> parsed
                else -> value
            }
        }.getOrNull()
    }
}
