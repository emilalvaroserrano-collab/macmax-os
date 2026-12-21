package com.maxos.app.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.drawToBitmap
import com.maxos.app.agent.ToolStatus
import com.maxos.app.skills.Step
import com.maxos.app.studio.AndroidStudioPlatform
import com.maxos.app.studio.StudioExport
import com.maxos.app.studio.StudioFiles
import com.maxos.app.studio.StudioHost
import com.maxos.app.studio.StudioKinds
import com.maxos.app.studio.StudioRender
import com.maxos.app.studio.StudioSkill
import com.maxos.app.studio.StudioView
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The only methods page script can call. The page is bundled and offline; model text never reaches
 * it as code, so these only report back renders, errors and the bytes Kotlin asked for.
 */
private class StudioBridge {
    val waiting = ConcurrentHashMap<String, CompletableDeferred<String>>()

    @Volatile var onRendered: (String) -> Unit = {}

    @Volatile var onError: (String) -> Unit = {}

    @JavascriptInterface
    fun onRendered(kind: String) = onRendered.invoke(kind.take(20))

    @JavascriptInterface
    fun onError(message: String) = onError.invoke(message.take(200))

    @JavascriptInterface
    fun onSnapshot(id: String, base64: String) {
        waiting.remove(id)?.complete(base64)
    }

    @JavascriptInterface
    fun onExport(id: String, base64: String) {
        waiting.remove(id)?.complete(base64)
    }
}

/** Drives the Studio page: queues renders until it has loaded, and asks it for pictures and GLB files. */
private class WebStudioView(private val web: WebView, private val bridge: StudioBridge, private val reduced: Boolean, private val onKind: (String) -> Unit) : StudioView {
    private val main = Handler(Looper.getMainLooper())

    @Volatile var loaded = false
    private var queued: StudioRender? = null

    override fun show(render: StudioRender) {
        main.post {
            onKind(render.kind)
            if (!loaded) {
                queued = render
            } else {
                call("render", JsonPrimitive(render.kind).toString(), JsonPrimitive(render.spec.toString()).toString(), JsonPrimitive(render.options(reduced)).toString())
            }
        }
    }

    fun pageLoaded() {
        loaded = true
        queued?.let { q ->
            queued = null
            show(q)
        }
    }

    override suspend fun snapshot(size: Int, jpeg: Boolean): ByteArray? {
        val mime = if (jpeg) "image/jpeg" else "image/png"
        val fromPage = ask { id -> call("snapshot", JsonPrimitive(id).toString(), size.toString(), JsonPrimitive(mime).toString()) }
        if (fromPage != null) return fromPage
        // Documents are HTML, not a canvas: draw the view itself.
        return withContext(Dispatchers.Main) {
            runCatching {
                val bmp = web.drawToBitmap()
                val k = minOf(1f, size.toFloat() / maxOf(bmp.width, bmp.height))
                val scaled = if (k < 1f) Bitmap.createScaledBitmap(bmp, (bmp.width * k).toInt().coerceAtLeast(1), (bmp.height * k).toInt().coerceAtLeast(1), true) else bmp
                ByteArrayOutputStream().use { out ->
                    scaled.compress(if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, 90, out)
                    out.toByteArray()
                }
            }.getOrNull()
        }
    }

    override suspend fun exportGlb(): ByteArray? = ask { id -> call("exportGlb", JsonPrimitive(id).toString()) }

    private suspend fun ask(send: (String) -> Unit): ByteArray? {
        val id = UUID.randomUUID().toString()
        val answer = CompletableDeferred<String>()
        bridge.waiting[id] = answer
        main.post { send(id) }
        val b64 = withTimeoutOrNull(8_000) { answer.await() }
        bridge.waiting.remove(id)
        if (b64.isNullOrEmpty()) return null
        return runCatching { Base64.getDecoder().decode(b64) }.getOrNull()
    }

    /** Arguments are JSON literals built here, never text from the page or the model spliced in raw. */
    private fun call(name: String, vararg jsonArgs: String) {
        web.evaluateJavascript("window.maxos && window.maxos.$name(${jsonArgs.joinToString(",")})", null)
    }
}

/** Max Studio: drawing, 3D, AI images, documents, sheets and slides, made by its own offline renderer. */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
@Composable
fun StudioScreen(onExit: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val (session, assets, library) = remember { StudioHost.start(context.applicationContext.filesDir) }
    var kind by remember { mutableStateOf(session.current?.kind ?: StudioKinds.DRAWING) }
    var saveMenu by remember { mutableStateOf(false) }
    var shareMenu by remember { mutableStateOf(false) }
    val export = remember { StudioExport(assets::get, StudioFiles::toJpeg) }
    val actions = remember {
        StudioSkill(session, library, assets, export, AndroidStudioPlatform(context.applicationContext), note = {})
    }
    val bridge = remember { StudioBridge() }
    val web = remember {
        WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundColor(android.graphics.Color.parseColor("#0B0C0E"))
            settings.javaScriptEnabled = true
            settings.blockNetworkLoads = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.domStorageEnabled = false
            settings.setGeolocationEnabled(false)
            settings.setSupportMultipleWindows(false)
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
            addJavascriptInterface(bridge, "StudioBridge")
        }
    }
    val view = remember { WebStudioView(web, bridge, StudioFiles.reducedMotion(context)) { kind = it } }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val picked = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val out = ByteArrayOutputStream()
                        val buf = ByteArray(64 * 1024)
                        while (out.size() <= MAX_PHOTO) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                        }
                        if (out.size() > MAX_PHOTO) null else StudioFiles.normalizePhoto(out.toByteArray())
                    }
                }.getOrNull()
            }
            if (picked == null) {
                Toast.makeText(context, "That photo couldn't be opened.", Toast.LENGTH_SHORT).show()
            } else {
                session.image(assets.put(picked.first, picked.second), "Photo", null, ai = false)
            }
        }
    }

    DisposableEffect(web) {
        bridge.onError = { msg -> Handler(Looper.getMainLooper()).post { Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() } }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val url = request.url.toString()
                if (url.startsWith(ASSET_ROOT) || url.startsWith("data:")) return null
                return WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), ByteArray(0).inputStream())
            }

            override fun onPageFinished(webView: WebView, url: String) {
                view.pageLoaded()
            }
        }
        web.loadUrl(ASSET_ROOT + "index.html")
        StudioHost.attach(view)
        onDispose {
            StudioHost.detach(view)
            bridge.waiting.values.forEach { it.complete("") }
            web.destroy()
        }
    }

    fun run(tool: String, format: String?) {
        scope.launch {
            val args = buildJsonObject { format?.let { put("format", it) } }
            val step = actions.prepare(tool, args) { false }
            val result = when (step) {
                is Step.Result -> step.result
                is Step.Run -> step.run()
                is Step.Ask -> step.run()
            }
            if (result.status != ToolStatus.DONE || tool == "studio_save") Toast.makeText(context, result.summary, Toast.LENGTH_SHORT).show()
        }
    }

    val formats = export.formats(kind)
    Column(Modifier.fillMaxSize().background(MaxColors.ink)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.background(MaxColors.surface, RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 6.dp)) {
                Text(modeLabel(kind), color = MaxColors.ember, style = MaterialTheme.typography.labelLarge)
            }
            Text("Max Studio", color = MaxColors.text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
            TextButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) { Text("Use a photo") }
        }
        AndroidView(factory = { web }, modifier = Modifier.fillMaxWidth().weight(1f))
        Row(Modifier.fillMaxWidth().height(56.dp).background(MaxColors.surface).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { session.undo() }, modifier = Modifier.weight(1f)) { Text("Undo") }
            TextButton(onClick = { session.redo() }, modifier = Modifier.weight(1f)) { Text("Redo") }
            TextButton(onClick = { session.clear() }, modifier = Modifier.weight(1f)) { Text("Clear") }
            Box(Modifier.weight(1f)) {
                TextButton(onClick = { saveMenu = true }, enabled = session.current != null) { Text("Save") }
                DropdownMenu(expanded = saveMenu, onDismissRequest = { saveMenu = false }) {
                    formats.forEach { f ->
                        DropdownMenuItem(text = { Text(formatLabel(f)) }, onClick = {
                            saveMenu = false
                            run(if (kind in StudioKinds.DOCS) "doc_export" else "studio_save", f)
                        })
                    }
                }
            }
            Box(Modifier.weight(1f)) {
                TextButton(onClick = { shareMenu = true }, enabled = session.current != null) { Text("Share") }
                DropdownMenu(expanded = shareMenu, onDismissRequest = { shareMenu = false }) {
                    formats.forEach { f ->
                        DropdownMenuItem(text = { Text(formatLabel(f)) }, onClick = {
                            shareMenu = false
                            run("studio_share", f)
                        })
                    }
                }
            }
            TextButton(onClick = onExit, modifier = Modifier.weight(1f)) { Text("Close") }
        }
    }
}

private const val ASSET_ROOT = "file:///android_asset/studio/"
private const val MAX_PHOTO = 20 * 1024 * 1024

private fun modeLabel(kind: String) = when (kind) {
    StudioKinds.SCENE -> "3D"
    StudioKinds.IMAGE -> "Image"
    StudioKinds.DOC -> "Doc"
    StudioKinds.SHEET -> "Sheet"
    StudioKinds.SLIDES -> "Slides"
    else -> "Drawing"
}

private fun formatLabel(format: String) = when (format) {
    "png" -> "PNG picture"
    "jpeg" -> "JPEG picture"
    "svg" -> "SVG drawing"
    "glb" -> "3D model (GLB)"
    "docx" -> "Word (DOCX)"
    "xlsx" -> "Excel (XLSX)"
    "pptx" -> "PowerPoint (PPTX)"
    "pdf" -> "PDF"
    "csv" -> "CSV"
    else -> format.uppercase()
}
