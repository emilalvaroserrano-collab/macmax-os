package com.maxos.app.ui

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.maxos.app.R
import com.maxos.app.browser.AndroidWebEngine
import com.maxos.app.browser.BrowserHolder
import com.maxos.app.browser.BrowserRouter
import com.maxos.app.browser.BrowserSession
import com.maxos.app.browser.browserStores
import com.maxos.app.browser.openSecureTab
import com.maxos.app.core.ActivityBridge
import com.maxos.app.core.ActivityState
import com.maxos.app.core.AgentStateHolder
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json

/** Full-screen Max Browser. The WebView is internet-facing and never runs model-written JavaScript. */
@Composable
fun BrowserScreen(startUrl: String, onExit: () -> Unit) {
    val context = LocalContext.current
    val stores = remember { browserStores(context) }
    val session = remember { BrowserSession(context, stores.history) }
    val state by session.state.collectAsState()
    val agentState by AgentStateHolder.state.collectAsState()
    val tracker = ActivityBridge.tracker
    var activity by remember { mutableStateOf<ActivityState?>(null) }
    LaunchedEffect(tracker) { tracker?.state?.collect { activity = it } }
    val domains = remember {
        runCatching {
            context.resources.openRawResource(R.raw.sensitive_domains).bufferedReader().use {
                Json.decodeFromString<List<String>>(it.readText())
            }
        }.getOrDefault(emptyList())
    }
    val main = remember { Handler(Looper.getMainLooper()) }
    var address by remember { mutableStateOf(startUrl) }
    var addressFocused by remember { mutableStateOf(false) }
    var chromeVisible by remember { mutableStateOf(true) }
    var showHistory by remember { mutableStateOf(false) }
    var historyItems by remember { mutableStateOf(emptyList<com.maxos.app.browser.HistoryEntry>()) }
    var historyVersion by remember { mutableStateOf(0) }

    LaunchedEffect(startUrl) { session.openUrl(startUrl) }
    LaunchedEffect(state.url) {
        address = state.url.ifBlank { address }
        chromeVisible = true
    }
    LaunchedEffect(chromeVisible, state.url, state.progress, addressFocused, showHistory, historyVersion) {
        if (chromeVisible && !addressFocused && !showHistory) {
            delay(4_000)
            if (state.progress !in 1..99) chromeVisible = false
        }
    }
    LaunchedEffect(showHistory) { if (showHistory) historyItems = stores.history.recent(30) }

    DisposableEffect(session) {
        val engine = AndroidWebEngine(session)
        BrowserHolder.register(engine) { url, google ->
            if (google) openSecureTab(context, url) else main.post { session.openUrl(url) }
        }
        onDispose {
            BrowserHolder.clear()
            session.destroy()
        }
    }

    BackHandler {
        if (!session.back()) onExit()
    }

    fun submitAddress() {
        val target = BrowserRouter.normalizeAddress(address)
        address = target
        session.openUrl(target)
        chromeVisible = true
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxSize()) {
            if (state.progress in 1..99) {
                LinearProgressIndicator(
                    progress = { state.progress / 100f },
                    modifier = Modifier.fillMaxWidth().height(2.dp)
                )
            }
            if (chromeVisible) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    state.tabs.forEachIndexed { i, tab ->
                        val selected = i == state.active
                        Row(
                            Modifier
                                .padding(end = 4.dp)
                                .background(
                                    if (selected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
                                    MaterialTheme.shapes.small
                                )
                                .clickable { session.switchTo(i) }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                (tab.title.ifBlank { tab.url.ifBlank { "New tab" } }).take(22),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (state.tabs.size > 1) {
                                Text(
                                    "x",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(start = 6.dp).clickable { session.closeTab(i) }
                                )
                            }
                        }
                    }
                    TextButton(onClick = { session.newTab() }) { Text("+") }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextField(
                        value = address,
                        onValueChange = { address = it },
                        singleLine = true,
                        modifier = Modifier.weight(1f).onFocusChanged { addressFocused = it.isFocused },
                        label = { Text("Address or search") }
                    )
                    TextButton(onClick = { submitAddress() }) { Text("Go") }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (state.canGoBack) TextButton(onClick = { session.back() }) { Text("Back") }
                    TextButton(onClick = { session.reload() }) { Text("Reload") }
                    TextButton(onClick = { showHistory = !showHistory }) { Text("History") }
                    TextButton(onClick = onExit) { Text("Close") }
                }
            }
            if (BrowserRouter.isSensitive(state.url, domains)) {
                Text(
                    "Private site — Max won't read or act on this page.",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer).padding(8.dp)
                )
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                AndroidView(factory = { session.container }, modifier = Modifier.fillMaxSize())
                if (showHistory) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surface)
                            .verticalScroll(rememberScrollState())
                            .padding(12.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Browser history", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            TextButton(onClick = {
                                stores.history.clear()
                                historyItems = emptyList()
                            }) { Text("Clear") }
                            TextButton(onClick = { showHistory = false }) { Text("Done") }
                        }
                        if (historyItems.isEmpty()) {
                            Text("No history yet.", style = MaterialTheme.typography.bodySmall)
                        }
                        historyItems.forEach { entry ->
                            Column(
                                Modifier.fillMaxWidth().clickable {
                                    showHistory = false
                                    session.openUrl(entry.url)
                                }.padding(vertical = 8.dp)
                            ) {
                                Text(entry.title.ifBlank { BrowserRouter.hostOf(entry.url).orEmpty() }, style = MaterialTheme.typography.bodyMedium)
                                Text(entry.url.take(100), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                if (!chromeVisible) {
                    TextButton(
                        onClick = { chromeVisible = true },
                        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp)
                    ) { Text("Address") }
                }
                val chip = agentState.captions.lastOrNull()?.takeIf { agentState.active && it.isNotBlank() }
                    ?: activity?.browser?.what?.let { "Max is browsing: $it" }
                if (!chip.isNullOrBlank() && state.progress !in 1..99) {
                    Text(
                        chip.take(120),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(10.dp)
                            .background(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.shapes.small)
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
internal fun browserScript(context: android.content.Context): String = context.assets.open("browser/agent.js").bufferedReader().use { it.readText() }
