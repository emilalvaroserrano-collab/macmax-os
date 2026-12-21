package com.maxos.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxos.app.observer.CapabilityLedger
import com.maxos.app.observer.CapabilityRecord
import com.maxos.app.observer.CapabilityReport
import com.maxos.app.observer.GapStatus
import com.maxos.app.observer.ObserverAccess
import com.maxos.app.observer.ObserverHub
import com.maxos.app.observer.ObserverLocked
import com.maxos.app.observer.ObserverSession
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The unlocked session lives in memory only: an app restart, Lock, or 15 minutes locks the page again. */
private object ObserverUi {
    @Volatile var session: ObserverSession? = null
}

/** Settings › MAX Capability Observer. Locked by default; every read goes through the session check. */
@Composable
fun ObserverScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val access = remember { ObserverHub.access(context) }
    var session by remember { mutableStateOf(ObserverUi.session?.takeIf(access::valid)) }
    val lock = {
        access.lock()
        ObserverUi.session = null
        session = null
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val current = session
        if (current == null) {
            LockedPanel(access, onCancel = onBack) { s ->
                ObserverUi.session = s
                session = s
            }
        } else {
            UnlockedPanel(current, onLocked = lock)
        }
    }
}

@Composable
private fun LockedPanel(access: ObserverAccess, onCancel: () -> Unit, onUnlocked: (ObserverSession) -> Unit) {
    var code by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Section("MAX Capability Observer") {
        Text("Developer Access Required", style = MaterialTheme.typography.titleMedium)
        Note("Enter access code to unlock this component.")
        OutlinedTextField(
            value = code,
            onValueChange = { v -> code = v.filter(Char::isDigit).take(12) },
            label = { Text("Access code") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth()
        )
        message?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(
                enabled = code.isNotEmpty() && !busy,
                onClick = {
                    busy = true
                    scope.launch {
                        // PBKDF2 is deliberately slow; keep it off the main thread.
                        val result = withContext(Dispatchers.Default) { access.unlock(code) }
                        busy = false
                        code = ""
                        when (result) {
                            is ObserverAccess.Result.Unlocked -> onUnlocked(result.session)
                            is ObserverAccess.Result.Wrong -> message = "Invalid access code. ${result.attemptsLeft} attempts left."
                            is ObserverAccess.Result.Locked -> message = "Too many attempts. Try again after ${CapabilityLedger.stamp(result.untilMs).substring(11, 16)}."
                        }
                    }
                }
            ) { Text("Unlock") }
            OutlinedButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}

@Composable
private fun UnlockedPanel(session: ObserverSession, onLocked: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val reports = remember { ObserverHub.reports(context) }
    val ledger = remember { ObserverHub.ledger(context) }
    val version by ledger.version.collectAsStateWithLifecycle()
    val status by ObserverHub.status.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf("") }
    var records by remember { mutableStateOf(emptyList<CapabilityRecord>()) }
    var useModel by remember { mutableStateOf(ObserverHub.modelAllowed(context)) }
    var editing by remember { mutableStateOf<CapabilityRecord?>(null) }
    var confirmClear by remember { mutableStateOf(false) }

    suspend fun refresh() {
        try {
            val (text, list) = withContext(Dispatchers.IO) { reports.report(session) to reports.records(session) }
            report = text
            records = list
        } catch (e: ObserverLocked) {
            onLocked()
        }
    }

    // Live: any write to the database bumps the version, and the open report follows it.
    LaunchedEffect(version, status) { refresh() }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("MAX Capability Observer", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        OutlinedButton(onClick = onLocked) { Text("Lock") }
    }
    Section("Observer") {
        val open = records.count { it.status.unresolved }
        val resolved = records.count { it.status == GapStatus.RESOLVED || it.status == GapStatus.VERIFIED }
        Text("Observer Status: ${status.label}", style = MaterialTheme.typography.bodyLarge)
        Text("Total Capability Gaps: ${records.size}", style = MaterialTheme.typography.bodyLarge)
        Text("Open: $open | Resolved: $resolved", style = MaterialTheme.typography.bodyLarge)
        Text("Last Observation: ${records.maxOfOrNull { it.lastDetectedAt }?.let(CapabilityLedger::stamp) ?: "none yet"}", style = MaterialTheme.typography.bodyLarge)
        SwitchRow("Classify with the text model", useModel) { on ->
            useModel = on
            ObserverHub.setModelAllowed(context, on)
        }
        Note("When on, only turns that look like a failure are sent, redacted, to the same text model Max already uses. When off, only local rules run.")
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = { scope.launch { refresh() } }) { Text("Refresh") }
        Button(onClick = {
            scope.launch {
                val text = runCatching { withContext(Dispatchers.IO) { reports.report(session) } }.getOrElse { return@launch onLocked() }
                Toast.makeText(context, copy(context, text), Toast.LENGTH_SHORT).show()
            }
        }) { Text("Copy to Clipboard") }
        OutlinedButton(onClick = {
            scope.launch {
                val text = runCatching { withContext(Dispatchers.IO) { reports.report(session) } }.getOrElse { return@launch onLocked() }
                val where = withContext(Dispatchers.IO) { download(context, text) }
                Toast.makeText(context, where?.let { "Saved ${CapabilityReport.FILE_NAME} to $it." } ?: "Couldn't save the file. Check storage space and try again.", Toast.LENGTH_LONG).show()
            }
        }) { Text("Download TXT") }
    }
    SelectionContainer {
        Text(
            report,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            modifier = Modifier.fillMaxWidth().heightIn(min = 200.dp, max = 480.dp)
                .background(MaxColors.surface, RoundedCornerShape(12.dp))
                .border(Hairline, RoundedCornerShape(12.dp))
                .verticalScroll(rememberScrollState())
                .horizontalScroll(rememberScrollState())
                .padding(12.dp)
        )
    }
    Section("Track records") {
        if (records.isEmpty()) Note("Nothing observed yet. Records appear here as Max runs into gaps.")
        records.forEach { r ->
            Row(
                Modifier.fillMaxWidth().clickable { editing = r }.heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("${r.id}  ${r.title}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(r.status.name, style = MaterialTheme.typography.labelSmall, color = MaxColors.textSecondary)
            }
        }
        if (records.isNotEmpty()) TextButton(onClick = { confirmClear = true }) { Text("Delete all records", color = MaterialTheme.colorScheme.error) }
    }

    editing?.let { r ->
        RecordDialog(r, onDismiss = { editing = null }) { status, note ->
            val error = try {
                when {
                    status != null -> reports.setStatus(session, r.rowId, status, note)
                    !note.isNullOrBlank() -> reports.addNote(session, r.rowId, note)
                    else -> null
                }
            } catch (e: ObserverLocked) {
                onLocked()
                null
            }
            if (error != null) Toast.makeText(context, error, Toast.LENGTH_LONG).show() else editing = null
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Delete all capability records?") },
            text = { Text("This removes every record and its history from this phone. It can't be undone.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmClear = false
                    runCatching { reports.clearAll(session) }.onFailure { onLocked() }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun RecordDialog(r: CapabilityRecord, onDismiss: () -> Unit, onApply: (GapStatus?, String?) -> Unit) {
    var note by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(r.id) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(r.title, style = MaterialTheme.typography.bodyMedium)
                Text("Status: ${r.status.name} · seen ${r.occurrenceCount}×", style = MaterialTheme.typography.bodySmall, color = MaxColors.textSecondary)
                OutlinedTextField(note, { note = it }, label = { Text("Note or evidence") }, modifier = Modifier.fillMaxWidth())
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val actions = listOf(
                        "Investigating" to GapStatus.INVESTIGATING,
                        "Planned" to GapStatus.PLANNED,
                        "In Progress" to GapStatus.IN_PROGRESS,
                        "Resolved" to GapStatus.RESOLVED,
                        "Verified" to GapStatus.VERIFIED,
                        "Dismissed" to GapStatus.DISMISSED,
                        "Reopen" to GapStatus.OPEN
                    )
                    actions.filter { it.second != r.status }.forEach { (label, status) ->
                        OutlinedButton(onClick = { onApply(status, note) }) { Text(label) }
                    }
                }
                Note("Verified needs a Resolved record and a note with the execution evidence.")
            }
        },
        confirmButton = { TextButton(onClick = { onApply(null, note) }, enabled = note.isNotBlank()) { Text("Add note") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

/** Copies the whole report (not just what is on screen) and reads it back to confirm. */
private fun copy(context: Context, text: String): String = runCatching {
    val cm = context.getSystemService(ClipboardManager::class.java) ?: return "Clipboard isn't available on this phone."
    cm.setPrimaryClip(ClipData.newPlainText("MAX capability report", text))
    val back = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
    if (back == null || back == text) "Capability report copied to clipboard." else "Copy didn't complete. Try again, or use Download TXT."
}.getOrElse { "Couldn't reach the clipboard. Try again, or use Download TXT." }

/** UTF-8 text file in Download (Android 10+), or the app's own download folder before that. */
private fun download(context: Context, text: String): String? = runCatching {
    val bytes = text.toByteArray(Charsets.UTF_8)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, CapabilityReport.FILE_NAME)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: return@runCatching null
        resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: return@runCatching null
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        Environment.DIRECTORY_DOWNLOADS
    } else {
        val dir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        File(dir, CapabilityReport.FILE_NAME).writeBytes(bytes)
        dir.absolutePath
    }
}.getOrNull()
