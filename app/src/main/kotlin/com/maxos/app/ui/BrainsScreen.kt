package com.maxos.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.maxos.app.brains.BrainRole
import com.maxos.app.brains.GatewayStatus
import com.maxos.app.brains.ModelInfo
import com.maxos.app.brains.Termux
import com.maxos.app.brains.gatewayRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/** Provider settings live in OpenCode in Termux. Max only stores its server password (encrypted). */
@Composable
fun BrainsScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val runtime = remember { gatewayRuntime(context.applicationContext, OkHttpClient()) }
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<GatewayStatus?>(null) }
    var models by remember { mutableStateOf(runtime.catalog.cached()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableIntStateOf(0) }
    var termux by remember { mutableStateOf(Termux.isInstalled(context)) }

    LaunchedEffect(Unit) {
        status = runtime.server.probe()
        models = runCatching { runtime.router.models(false) }.getOrDefault(runtime.catalog.cached())
    }

    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val bytes = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > 250 * 1024 * 1024) return@runCatching null
                            out.write(buf, 0, n)
                        }
                        out.toByteArray()
                    }
                }.getOrNull()
            }
            message = when {
                bytes == null -> "Couldn't read that APK."
                !Termux.installApk(context, bytes) -> "That APK doesn't match the pinned Termux checksum."
                else -> "Confirm the install prompt. Come back here when it finishes."
            }
            busy = false
            termux = Termux.isInstalled(context)
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        ScreenHeader("Brains") { onBack() }
        Note("Operator, Vision, Studio and Coding models come from OpenCode running in Termux. Provider keys stay in OpenCode. Only free models are approved by default; a paid model is used only after you tick it here.")
        Note("Voice always uses the built-in live model and this app's own service key.")

        Section("Local gateway") {
            val current = status
            Text(
                when (current) {
                    GatewayStatus.RUNNING -> "Gateway: ready"
                    GatewayStatus.STARTING -> "Gateway: starting"
                    GatewayStatus.STOPPED -> "Gateway: not running"
                    GatewayStatus.NOT_INSTALLED -> "Gateway: Termux isn't installed"
                    GatewayStatus.AUTH_REQUIRED -> "Gateway: password was refused"
                    GatewayStatus.ERROR -> "Gateway: error"
                    null -> "Gateway: checking…"
                },
                style = MaterialTheme.typography.bodyMedium
            )
            Note(
                if (termux) {
                    "Termux is installed. OpenCode's server is started from here and holds a wake lock only while starting. The server password is stored encrypted on this phone and is never shown or logged."
                } else {
                    "Install Termux from F-Droid (or the build's pinned APK), run \"pkg install opencode\" / the OpenCode install steps in Termux, then start the gateway here."
                }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (termux) {
                    Button(
                        enabled = !busy,
                        onClick = {
                            scope.launch {
                                busy = true
                                val next = runtime.server.ensureRunning()
                                status = next
                                if (next == GatewayStatus.RUNNING) {
                                    models = runCatching { runtime.router.models(true) }.getOrDefault(runtime.catalog.cached())
                                    version++
                                } else {
                                    message = next.message
                                }
                                busy = false
                            }
                        }
                    ) { Text("Start gateway") }
                } else {
                    Button(
                        enabled = !busy,
                        onClick = {
                            Termux.openTermux(context)
                            message = "After installing Termux, come back and refresh."
                        }
                    ) { Text("Get Termux") }
                    Button(
                        enabled = !busy,
                        onClick = {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            clipboard?.setPrimaryClip(ClipData.newPlainText("Termux install command", INSTALL_COMMAND))
                            message = "Install command copied. Paste it in Termux."
                        }
                    ) { Text("Copy install command") }
                }
                TextButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            val next = runtime.server.probe()
                            status = next
                            if (next == GatewayStatus.RUNNING) {
                                models = runCatching { runtime.router.models(true) }.getOrDefault(runtime.catalog.cached())
                                version++
                            }
                            busy = false
                        }
                    }
                ) { Text("Check") }
            }
            if (!termux && Termux.pinnedApkSha256().isNotBlank()) {
                TextButton(enabled = !busy, onClick = { apkPicker.launch(arrayOf("application/vnd.android.package-archive")) }) {
                    Text("Install pinned Termux APK")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (runtime.tokens.openCode() == null) "Server password: will be created on first start" else "Server password: saved encrypted",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    enabled = !busy && termux,
                    onClick = {
                        scope.launch {
                            busy = true
                            runtime.tokens.clearOpenCode()
                            val next = runtime.server.rotatePassword()
                            status = next
                            message = if (next == GatewayStatus.RUNNING) "New password is active." else next.message
                            busy = false
                        }
                    }
                ) { Text("New password") }
            }
            message?.let { Note(it) }
        }

        Section("Models and approval") {
            val approvedCount = models.count { runtime.checklist.isApproved(it) }
            Text(
                "Approved $approvedCount of ${models.size} · unknown prices count as paid",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Auto-approve free models", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                Switch(
                    checked = runtime.checklist.autoFree(),
                    onCheckedChange = {
                        runtime.checklist.setAutoFree(it)
                        version++
                    }
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            val loaded = runCatching { runtime.router.models(true) }.getOrDefault(runtime.catalog.cached())
                            models = loaded
                            message = if (loaded.isEmpty()) "No models loaded. Check the gateway is running." else null
                            version++
                            busy = false
                        }
                    }
                ) { Text("Refresh models") }
                TextButton(
                    enabled = !busy,
                    onClick = {
                        scope.launch {
                            busy = true
                            val next = runtime.server.probe()
                            status = next
                            busy = false
                        }
                    }
                ) { Text("Gateway status") }
            }
            if (models.isEmpty()) {
                Note("No models yet. Start the gateway, then refresh.")
            }
            models.forEach { m ->
                ModelRow(
                    model = m,
                    checked = runtime.checklist.isApproved(m),
                    onToggle = { on ->
                        if (on) runtime.checklist.approve(m.id) else runtime.checklist.revoke(m.id)
                        version++
                    }
                )
            }
        }

        Section("Roles") {
            Note("Each role uses an approved model. Auto picks the cheapest approved capable model; paid models are never auto-approved.")
            BrainRole.entries.forEach { role ->
                RolePicker(
                    role = role,
                    models = models,
                    selected = runtime.roles.selected(role),
                    approved = { model -> runtime.checklist.isApproved(model) },
                    onSelect = { id ->
                        runtime.roles.set(role, id)
                        version++
                    }
                )
            }
        }
        Note("Models switch automatically when a quota limit is hit, at most 5 switches per request, and the switch is recorded in the ledger. The app's own service key is only used for voice and the built-in fallback.")
    }
}

@Composable
private fun ModelRow(model: ModelInfo, checked: Boolean, onToggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onToggle)
        Column(Modifier.weight(1f)) {
            Text(model.id, style = MaterialTheme.typography.bodyMedium)
            val price = when {
                model.free -> "Free"
                model.unknownPrice -> "Price unknown — treated as paid"
                else -> "$${"%.2f".format(model.pricePerMillion)} / 1M tokens"
            }
            Text("${model.provider} · $price", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun RolePicker(
    role: BrainRole,
    models: List<ModelInfo>,
    selected: String?,
    approved: (ModelInfo) -> Boolean,
    onSelect: (String?) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    val usable = models.filter(approved)
    val label = selected ?: "Auto"
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(role.label, style = MaterialTheme.typography.bodyMedium)
            Text(role.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box {
            TextButton(onClick = { open = true }) { Text(label, maxLines = 1) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(
                    text = { Text("Auto") },
                    onClick = {
                        onSelect(null)
                        open = false
                    }
                )
                usable.forEach { m ->
                    DropdownMenuItem(
                        text = { Text(m.id) },
                        onClick = {
                            onSelect(m.id)
                            open = false
                        }
                    )
                }
            }
        }
    }
}

/** What to paste into Termux to install OpenCode and serve it for Max. */
private const val INSTALL_COMMAND = "pkg install opencode\nopencode serve --hostname 127.0.0.1 --port 4096"
