package com.maxos.app.browser

import com.maxos.app.agent.ToolResult
import com.maxos.app.agent.ToolStatus
import com.maxos.app.coworkers.ScreenRead

/** The browser screen registers its engine here so the same web_* tools work on both engines. */
object BrowserHolder {
    @Volatile private var engine: BrowserEngine? = null

    @Volatile private var opener: ((String, Boolean) -> Unit)? = null

    fun register(engine: BrowserEngine?, opener: (String, Boolean) -> Unit) {
        this.engine = engine
        this.opener = opener
    }

    fun current(): BrowserEngine? = engine
    fun open(url: String, google: Boolean) = opener?.invoke(url, google)
    fun clear() {
        engine = null
        opener = null
    }
}

/** Chrome Custom Tab engine: Max reads and acts through Chrome's accessibility tree. */
class PhoneBrowserEngine(
    private val read: suspend () -> ScreenRead,
    private val clicker: suspend (String) -> ToolResult,
    private val typer: suspend (String, String, Boolean) -> ToolResult,
    private val scroller: suspend (String) -> ToolResult,
    private val goBack: () -> Unit
) : BrowserEngine {
    override val engine = "chrome"

    @Volatile override var url = ""
        private set

    fun setUrl(value: String) {
        url = value
    }

    override suspend fun open(target: String): ToolResult {
        url = target
        return ToolResult.done("Opened in the Chrome engine. Read the page with web_read.")
    }

    override suspend fun digest(): PageDigest? {
        val s = read()
        if (s.secure) return null
        val elements = s.index.keys.mapIndexed { i, id ->
            WebElement("w${i + 1}", "button", id.take(40), "button", "")
        }
        return PageDigest(url, s.text.lineSequence().firstOrNull().orEmpty(), s.text, elements)
    }

    override suspend fun click(id: String) = clicker(id).status == ToolStatus.DONE
    override suspend fun type(id: String, text: String, submit: Boolean) = typer(id, text, submit).status == ToolStatus.DONE
    override suspend fun fill(fields: List<Pair<String, String>>, submit: Boolean): Boolean {
        var ok = true
        fields.forEach { (field, value) -> ok = typer(field, value, false).status == ToolStatus.DONE && ok }
        return ok
    }
    override suspend fun scroll(direction: String) = scroller(direction).status == ToolStatus.DONE
    override suspend fun back(): Boolean {
        goBack()
        return true
    }
    override suspend fun tabs(action: String, index: Int?) = "Chrome Custom Tab: one tab."
    override suspend fun tap(x: Int, y: Int) = false
    override suspend fun drag(fromX: Int, fromY: Int, toX: Int, toY: Int) = false
    override suspend fun keys(keys: List<String>, holdMs: Long) = false
    override suspend fun screenshot(): ByteArray? = null
    override suspend fun closeTab(index: Int?) = false
}
