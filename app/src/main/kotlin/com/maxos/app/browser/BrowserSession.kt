package com.maxos.app.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.maxos.app.core.ActivityBridge
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class BrowserTabInfo(val url: String, val title: String = "")

data class BrowserUiState(
    val url: String = "",
    val title: String = "",
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val tabs: List<BrowserTabInfo> = emptyList(),
    val active: Int = 0
)

/**
 * Owns Max Browser's WebViews, up to five tabs, cookie jar and page hooks.
 * All mutating calls run on the main thread. Only fixed assets/browser/agent.js runs.
 */
@SuppressLint("SetJavaScriptEnabled")
class BrowserSession(
    context: Context,
    private val history: BrowserHistoryStore? = null
) {
    private val app = context.applicationContext
    private val script = runCatching {
        app.assets.open("browser/agent.js").bufferedReader().use { it.readText() }
    }.getOrDefault("")
    val container: FrameLayout = FrameLayout(app)
    private val tabs = ArrayList<Tab>()
    private var activeIndex = -1
    private val _state = MutableStateFlow(BrowserUiState())
    val state: StateFlow<BrowserUiState> = _state

    private class Tab(var url: String, var title: String, var web: WebView)

    fun openUrl(url: String, newTab: Boolean = false) {
        if (!BrowserRouter.isAllowedUrl(url)) return
        if (tabs.isEmpty()) {
            addTab(url)
        } else if (newTab) {
            if (tabs.size < MAX_TABS) addTab(url) else loadActive(url)
        } else {
            loadActive(url)
        }
    }

    /** Opens a fresh blank tab and makes it active. */
    fun newTab(): Boolean {
        if (tabs.size >= MAX_TABS) return false
        addTab("about:blank")
        return true
    }

    private fun addTab(url: String) {
        val web = createWeb()
        val tab = Tab(url, "", web)
        tabs += tab
        activeIndex = tabs.lastIndex
        showActive()
        if (url != "about:blank") web.loadUrl(url) else web.loadUrl("about:blank")
        publish()
    }

    private fun loadActive(url: String) {
        val tab = tabs.getOrNull(activeIndex) ?: return run { addTab(url) }
        tab.url = url
        tab.title = ""
        tab.web.loadUrl(url)
        publish()
    }

    private fun createWeb(): WebView {
        val web = WebView(app).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.safeBrowsingEnabled = true
            settings.setGeolocationEnabled(false)
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.allowFileAccessFromFileURLs = false
            settings.allowUniversalAccessFromFileURLs = false
            settings.javaScriptCanOpenWindowsAutomatically = false
            settings.setSupportMultipleWindows(false)
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.loadsImagesAutomatically = true
            settings.userAgentString = settings.userAgentString + " MaxOSBrowser"
            webViewClient = Client()
            webChromeClient = Chrome()
        }
        runCatching {
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)
        }
        return web
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            val target = request?.url?.toString() ?: return true
            return !BrowserRouter.isAllowedUrl(target)
        }

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            val tab = tabOf(view) ?: return
            url?.let { tab.url = it }
            publish()
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            val tab = tabOf(view) ?: return
            url?.let { tab.url = it }
            if (!url.isNullOrBlank() && url != "about:blank" && BrowserRouter.isAllowedUrl(url)) {
                runCatching { view?.evaluateJavascript(script, null) }
                history?.record(url, tab.title)
                ActivityBridge.tracker?.browser(tab.title.ifBlank { BrowserRouter.hostOf(url).orEmpty() })
            }
            publish()
        }

        override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
            if (request?.isForMainFrame == true) publish()
        }

        override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: android.net.http.SslError?) {
            handler?.cancel()
        }

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            val tab = tabs.firstOrNull { it.web === view } ?: return true
            val index = tabs.indexOf(tab)
            tabs.removeAt(index)
            runCatching { view?.destroy() }
            if (tabs.isEmpty()) {
                addTab("about:blank")
            } else {
                activeIndex = activeIndex.coerceIn(0, tabs.lastIndex)
                showActive()
                publish()
            }
            return true
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            if (tabOf(view) != null) publish(progress = newProgress)
        }

        override fun onReceivedTitle(view: WebView?, title: String?) {
            val tab = tabOf(view) ?: return
            tab.title = title?.trim()?.take(160).orEmpty()
            tab.url = view?.url ?: tab.url
            publish()
        }
    }

    private fun tabOf(view: WebView?): Tab? = tabs.firstOrNull { it.web === view }

    private fun showActive() {
        container.removeAllViews()
        tabs.getOrNull(activeIndex)?.let { container.addView(it.web) }
    }

    private var lastProgress = 0

    private fun publish(progress: Int? = null) {
        if (progress != null) lastProgress = progress
        val active = tabs.getOrNull(activeIndex)
        _state.value = BrowserUiState(
            url = active?.url.orEmpty(),
            title = active?.title.orEmpty(),
            progress = lastProgress,
            canGoBack = active?.web?.canGoBack() == true,
            tabs = tabs.map { BrowserTabInfo(it.url, it.title) },
            active = activeIndex.coerceAtLeast(0)
        )
    }

    fun activeWeb(): WebView? = tabs.getOrNull(activeIndex)?.web
    fun activeUrl(): String = tabs.getOrNull(activeIndex)?.url.orEmpty()
    fun title(): String = tabs.getOrNull(activeIndex)?.title.orEmpty()

    fun back(): Boolean {
        val web = activeWeb() ?: return false
        if (!web.canGoBack()) return false
        web.goBack()
        return true
    }

    fun reload() {
        activeWeb()?.reload()
    }

    fun switchTo(index: Int): Boolean {
        if (index !in tabs.indices) return false
        activeIndex = index
        lastProgress = 0
        showActive()
        publish()
        return true
    }

    fun closeTab(index: Int): Boolean {
        if (tabs.size <= 1 || index !in tabs.indices) return false
        val removed = tabs.removeAt(index)
        runCatching { removed.web.destroy() }
        if (activeIndex >= tabs.size) activeIndex = tabs.lastIndex
        if (index < activeIndex) activeIndex--
        showActive()
        publish()
        return true
    }

    /** Registers a new page's stable ids. Safe to call repeatedly (agent.js guards its own version). */
    fun injectAgent() {
        activeWeb()?.let { runCatching { it.evaluateJavascript(script, null) } }
    }

    /** Screenshot of the active page, scaled to at most 1280 px. */
    fun screenshot(): ByteArray? = runCatching {
        val web = activeWeb() ?: return null
        val w = web.width.takeIf { it > 0 } ?: web.measuredWidth
        val h = web.height.takeIf { it > 0 } ?: web.measuredHeight
        if (w <= 0 || h <= 0) return null
        val scale = minOf(1f, 1280f / maxOf(w, h))
        val bitmap = Bitmap.createBitmap(
            (w * scale).toInt().coerceAtLeast(1),
            (h * scale).toInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888
        )
        val canvas = android.graphics.Canvas(bitmap)
        canvas.scale((w * scale) / w, (h * scale) / h)
        web.draw(canvas)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
        bitmap.recycle()
        out.toByteArray()
    }.getOrNull()

    fun destroy() {
        runCatching { CookieManager.getInstance().flush() }
        container.removeAllViews()
        tabs.forEach { runCatching { it.web.destroy() } }
        tabs.clear()
        activeIndex = -1
    }

    fun describeTabs(): String {
        if (tabs.isEmpty()) return "0 tabs."
        return buildString {
            append(tabs.size).append(" tab(s): ")
            tabs.forEachIndexed { i, t ->
                if (i > 0) append(" | ")
                if (i == activeIndex) append("*")
                append(i + 1).append(". ").append(t.title.ifBlank { t.url }.take(60))
            }
        }
    }

    companion object {
        const val MAX_TABS = 5
    }
}
