package com.maxos.app.ui

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.maxos.app.code.AndroidTermuxRunner
import com.maxos.app.code.CodeExports
import com.maxos.app.code.CodeHolder
import com.maxos.app.code.CodeProject
import com.maxos.app.code.CodeProjectStore
import com.maxos.app.code.CodeSandbox
import com.maxos.app.code.sandboxFor
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Max Studio code view: files, editing, jump to line, run/test and an offline web preview. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CodeScreen(onExit: () -> Unit) {
    val context = LocalContext.current
    val store = remember { CodeProjectStore.open(context) }
    val scope = rememberCoroutineScope()
    var projects by remember { mutableStateOf(store.list()) }
    var selectedId by remember { mutableStateOf<String?>(null) }
    var filePath by remember { mutableStateOf<String?>(null) }
    var line by remember { mutableStateOf(1) }
    var preview by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var output by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var version by remember { mutableIntStateOf(0) }
    val project = projects.firstOrNull { it.id == selectedId } ?: projects.firstOrNull()
    val file = project?.files?.firstOrNull { it.path == filePath } ?: project?.files?.firstOrNull()

    DisposableEffect(Unit) {
        CodeHolder.attach { req ->
            projects = store.list()
            selectedId = req.projectId
            filePath = req.file
            line = req.line
            preview = req.preview
            editing = false
            version++
        }
        onDispose { CodeHolder.detach() }
    }

    val web = remember {
        WebView(context.applicationContext).apply {
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            settings.javaScriptEnabled = true
            settings.blockNetworkLoads = true
            settings.allowFileAccess = true
            settings.allowContentAccess = false
            settings.cacheMode = WebSettings.LOAD_NO_CACHE
        }
    }
    LaunchedEffect(preview, project?.id, version) {
        val p = project
        if (preview && p != null) {
            if (p.files.none { it.path == "index.html" }) {
                output = "index.html is missing."
                preview = false
            } else {
                val dir = withContext(Dispatchers.IO) { writePreview(context.cacheDir, p) }
                web.loadUrl("file://" + File(dir, "index.html").absolutePath)
            }
        }
    }

    fun runAction(label: String, block: suspend (CodeProject, CodeSandbox) -> com.maxos.app.code.SandboxResult) {
        val p = project ?: return
        scope.launch {
            busy = true
            output = "$label…"
            val runner = AndroidTermuxRunner(context)
            val sandbox = sandboxFor(p.kind, runner)
            val result = block(p, sandbox)
            output = result.output.ifBlank { if (result.ok) "Done." else "Failed." }
            if (result.ok && sandbox is com.maxos.app.code.WebSandbox) preview = true
            busy = false
        }
    }

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Max Studio · Code", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(8.dp))
            if (project != null && project.kind == "web") {
                TextButton(enabled = !busy, onClick = {
                    preview = !preview
                    editing = false
                    if (preview) output = "Preview is offline."
                }) { Text(if (preview) "Files" else "Preview") }
            }
            TextButton(onClick = onExit) { Text("Close") }
        }
        if (projects.isEmpty()) {
            Note("No code projects yet. Ask Max to build something, or use a coding task from a session.", Modifier.padding(16.dp))
            return@Column
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            projects.forEach { p ->
                TextButton(enabled = !busy, onClick = {
                    selectedId = p.id
                    filePath = p.files.firstOrNull()?.path
                    line = 1
                    preview = false
                    editing = false
                    output = null
                    version++
                }) { Text(if (p.id == project?.id) "• ${p.name}" else p.name) }
            }
        }
        if (project != null && !preview) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(enabled = !busy, onClick = {
                    runAction("Running") { p, sandbox -> sandbox.run(p, file?.path, "") }
                }) { Text("Run") }
                TextButton(enabled = !busy, onClick = {
                    runAction("Testing") { p, sandbox -> sandbox.test(p) }
                }) { Text("Test") }
                if (file != null) {
                    TextButton(enabled = !busy, onClick = {
                        if (editing) {
                            val updated = project.files.map { if (it.path == file.path) it.copy(content = draft) else it }
                            val saved = store.save(project.copy(files = updated))
                            projects = store.list()
                            selectedId = saved.id
                            editing = false
                            output = "Saved ${file.path}."
                            version++
                        } else {
                            draft = file.content
                            editing = true
                        }
                    }) { Text(if (editing) "Save" else "Edit") }
                }
                TextButton(enabled = !busy, onClick = {
                    scope.launch {
                        busy = true
                        val path = CodeExports.save(context, project)
                        output = if (path != null) "Saved zip to $path" else "Couldn't save the zip."
                        busy = false
                    }
                }) { Text("Export") }
                TextButton(enabled = !busy, onClick = {
                    scope.launch {
                        busy = true
                        output = if (CodeExports.share(context, project)) "Opening share sheet…" else "Sharing isn't available."
                        busy = false
                    }
                }) { Text("Share") }
                TextButton(enabled = !busy && !editing, onClick = { confirmDelete = true }) { Text("Delete") }
            }
        }
        output?.let { Note(it, Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        if (project == null) return@Column
        if (preview) {
            AndroidView(factory = { web }, modifier = Modifier.fillMaxSize().weight(1f))
        } else {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                project.files.forEach { f ->
                    TextButton(enabled = !editing, onClick = {
                        filePath = f.path
                        line = 1
                        version++
                    }) { Text(if (f.path == file?.path) "• ${f.path}" else f.path) }
                }
            }
            if (editing && file != null) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it.take(CodeProjectStore.MAX_FILE_CHARS) },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxSize().weight(1f).padding(12.dp)
                )
            } else {
                Column(
                    Modifier.fillMaxSize().weight(1f).verticalScroll(rememberScrollState()).padding(12.dp).border(1.dp, MaxColors.hairline)
                ) {
                    val lines = (file?.content ?: "(no files)").lines()
                    lines.forEachIndexed { i, text ->
                        val number = i + 1
                        val marked = number == line
                        Text(
                            "${if (marked) "▶" else " "} ${number.toString().padStart(3)}  $text",
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (marked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.fillMaxWidth().background(if (marked) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.background)
                        )
                    }
                }
            }
        }
    }

    if (confirmDelete && project != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete project?") },
            text = { Text("\"${project.name}\" and its files will be removed from this phone.") },
            confirmButton = {
                TextButton(onClick = {
                    store.delete(project.id)
                    projects = store.list()
                    selectedId = null
                    filePath = null
                    preview = false
                    editing = false
                    output = "Deleted ${project.name}."
                    confirmDelete = false
                    version++
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } }
        )
    }
}

private fun writePreview(cacheDir: File, project: CodeProject): File {
    val dir = File(cacheDir, "code-preview/" + project.id)
    dir.deleteRecursively()
    dir.mkdirs()
    project.files.filter { CodeProjectStore.validPath(it.path) }.forEach { f ->
        val target = File(dir, f.path)
        target.parentFile?.mkdirs()
        target.writeText(f.content)
    }
    return dir
}
