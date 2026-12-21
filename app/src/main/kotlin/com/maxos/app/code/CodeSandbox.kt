package com.maxos.app.code

import android.content.Context
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class SandboxResult(val ok: Boolean, val output: String)

interface CodeSandbox {
    val kind: String

    /** False when the sandbox needs Termux or another tool that isn't installed. */
    val ready: Boolean get() = true
    fun needsTermux(): Boolean = false
    suspend fun verify(project: CodeProject): SandboxResult
    suspend fun run(project: CodeProject, file: String?, args: String): SandboxResult
    suspend fun test(project: CodeProject): SandboxResult
}

/** Builds the fixed shell lines used by the Termux sandbox. Arguments are shell-quoted, never interpolated raw. */
object TermuxCommands {
    const val HOME = "/data/data/com.termux/files/home"

    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    fun splitArgs(args: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var quoteChar: Char? = null
        var i = 0
        while (i < args.length) {
            val c = args[i]
            if (quoteChar != null) {
                if (c == quoteChar) quoteChar = null else cur.append(c)
            } else if (c == '"' || c == '\'') {
                quoteChar = c
            } else if (c.isWhitespace()) {
                if (cur.isNotEmpty()) {
                    out += cur.toString()
                    cur.setLength(0)
                }
            } else {
                cur.append(c)
            }
            i++
        }
        if (cur.isNotEmpty()) out += cur.toString()
        return out.take(30)
    }

    private fun joinArgs(args: String): String = splitArgs(args).joinToString(" ") { quote(it) }

    fun verifyCommand(project: CodeProject): String = when (project.kind) {
        "python" -> {
            val files = project.files.filter { it.path.endsWith(".py") }.map { it.path }
            if (files.isEmpty()) "echo 'No Python files.'; exit 1" else "python3 -m py_compile " + files.joinToString(" ") { quote(it) }
        }

        "node" -> {
            val files = project.files.filter { it.path.endsWith(".js") || it.path.endsWith(".mjs") }.map { it.path }
            if (files.isEmpty()) "echo 'No JavaScript files.'; exit 1" else files.joinToString(" && ") { "node --check " + quote(it) }
        }

        "shell" -> {
            val files = project.files.filter { it.path.endsWith(".sh") }.map { it.path }
            if (files.isEmpty()) "echo 'No shell files.'; exit 1" else files.joinToString(" && ") { "bash -n " + quote(it) }
        }

        else -> "echo 'This project cannot be verified here.'; exit 2"
    }

    fun runCommand(project: CodeProject, file: String?, args: String): String {
        val target = file?.takeIf { it.isNotBlank() }
            ?: project.files.firstOrNull { it.path == "main.py" || it.path == "index.js" || it.path == "run.sh" }?.path
            ?: project.files.firstOrNull { it.path.endsWith(".py") || it.path.endsWith(".js") || it.path.endsWith(".sh") }?.path
            ?: return "echo 'No runnable file in this project.'; exit 2"
        val extra = joinArgs(args)
        val suffix = if (extra.isBlank()) "" else " $extra"
        return when {
            target.endsWith(".py") -> "python3 " + quote(target) + suffix
            target.endsWith(".js") || target.endsWith(".mjs") -> "node " + quote(target) + suffix
            target.endsWith(".sh") -> "bash " + quote(target) + suffix
            else -> "echo 'Unsupported file type.'; exit 2"
        }
    }

    fun testCommand(project: CodeProject): String = when (project.kind) {
        "python" -> "python3 -m unittest discover -s . -p 'test*.py'"
        "node" -> if (project.files.any { it.path == "package.json" }) "npm test --silent" else "node --test"
        "shell" -> if (project.files.any { it.path == "test.sh" }) "bash test.sh" else "echo 'No test.sh found.'; exit 1"
        "web" -> "test -s index.html"
        else -> "echo 'No tests for this project kind.'; exit 1"
    }
}

/** Runs Python/Node/shell in Termux when available; otherwise reports that Termux is needed. */
interface TermuxRunner {
    fun available(): Boolean
    suspend fun exec(project: CodeProject, command: String, timeoutMs: Long = 30_000): SandboxResult
}

class TermuxSandbox(
    private val runner: TermuxRunner,
    override val kind: String,
    private val verifier: String = kind
) : CodeSandbox {
    override val ready: Boolean get() = runner.available()
    override fun needsTermux(): Boolean = true

    override suspend fun verify(project: CodeProject): SandboxResult = runOrExplain(project, TermuxCommands.verifyCommand(project.copy(kind = verifier)))

    override suspend fun run(project: CodeProject, file: String?, args: String): SandboxResult = runOrExplain(project, TermuxCommands.runCommand(project.copy(kind = verifier), file, args))

    override suspend fun test(project: CodeProject): SandboxResult = runOrExplain(project, TermuxCommands.testCommand(project.copy(kind = verifier)))

    private suspend fun runOrExplain(project: CodeProject, command: String): SandboxResult = if (!runner.available()) {
        SandboxResult(false, "Python and Linux sandboxes need Termux. Install Termux, then try again.")
    } else {
        runner.exec(project, command)
    }
}

/** Offline web projects: static checks here, preview in Max Studio's code screen. */
class WebSandbox : CodeSandbox {
    override val kind = "web"

    override suspend fun verify(project: CodeProject): SandboxResult {
        val index = project.files.firstOrNull { it.path == "index.html" }
            ?: return SandboxResult(false, "index.html is missing.")
        if (index.content.isBlank()) return SandboxResult(false, "index.html is empty.")
        val refs = Regex("""(?:src|href)\s*=\s*["']([^"']+)["']""").findAll(index.content).map { it.groupValues[1] }
        val missing = refs.mapNotNull { ref ->
            val clean = normaliseRef(ref)
            when {
                clean == null -> null
                project.files.none { it.path == clean } -> clean
                else -> null
            }
        }.firstOrNull()
        if (missing != null) return SandboxResult(false, "Missing local file referenced by index.html: $missing")
        return SandboxResult(true, "Web project is ready to preview.")
    }

    private fun normaliseRef(ref: String): String? {
        val clean = ref.trim().substringBefore('?').substringBefore('#').removePrefix("./")
        return when {
            clean.isBlank() -> null
            clean.startsWith("http://") || clean.startsWith("https://") -> null
            clean.startsWith("data:") || clean.startsWith("mailto:") || clean.startsWith("javascript:") -> null
            clean.startsWith("#") || clean.startsWith("/") -> null
            !CodeProjectStore.validPath(clean) -> clean
            else -> clean
        }
    }

    override suspend fun run(project: CodeProject, file: String?, args: String): SandboxResult = verify(project)

    override suspend fun test(project: CodeProject): SandboxResult = verify(project)
}

fun sandboxFor(kind: String, runner: TermuxRunner): CodeSandbox = when (kind) {
    "web" -> WebSandbox()
    "python" -> TermuxSandbox(runner, "python")
    "node" -> TermuxSandbox(runner, "node")
    "shell" -> TermuxSandbox(runner, "shell")
    else -> TermuxSandbox(runner, "shell", verifier = "other")
}

/** Fixed script snippet that stages the project in Termux and reports the result over loopback. */
object SandboxTransfer {
    const val MAX_SCRIPT_CHARS = 500_000

    fun encode(content: String): String = Base64.getEncoder().encodeToString(content.toByteArray(Charsets.UTF_8))

    fun buildScript(project: CodeProject, command: String, dir: String, port: Int, token: String): String? {
        val files = project.files.filter { CodeProjectStore.validPath(it.path) }
        val b = StringBuilder()
        b.appendLine("set +e")
        b.appendLine("D=" + TermuxCommands.quote(dir))
        b.appendLine("rm -rf \"\$D\"")
        b.appendLine("mkdir -p \"\$D/app\"")
        b.appendLine("cd \"\$D/app\"")
        files.forEach { f ->
            val parent = f.path.substringBeforeLast('/', "")
            if (parent.isNotEmpty()) b.appendLine("mkdir -p " + TermuxCommands.quote(parent))
            b.appendLine("printf '%s' '" + encode(f.content) + "' | base64 -d > " + TermuxCommands.quote(f.path))
        }
        b.appendLine("( " + command + " ) > \"\$D/out.txt\" 2>&1")
        b.appendLine("code=\$?")
        b.appendLine("head -c 200000 \"\$D/out.txt\" > \"\$D/capped.txt\" 2>/dev/null || cp \"\$D/out.txt\" \"\$D/capped.txt\"")
        val url = "http://127.0.0.1:$port/done/$token/"
        b.appendLine("if command -v curl >/dev/null 2>&1; then")
        b.appendLine("  curl -fsS --max-time 8 -X POST \"${url}\$code\" --data-binary @\"\$D/capped.txt\" >/dev/null 2>&1")
        b.appendLine("elif command -v wget >/dev/null 2>&1; then")
        b.appendLine("  wget -q -O /dev/null --post-file=\"\$D/capped.txt\" \"${url}\$code\" >/dev/null 2>&1")
        b.appendLine("fi")
        val script = b.toString()
        return if (script.length > MAX_SCRIPT_CHARS) null else script
    }
}

/** One-shot loopback listener that accepts the Termux sandbox's exit status and output. */
class SandboxCallback(private val socket: ServerSocket = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))) : Closeable {
    val port: Int = socket.localPort
    val token: String = UUID.randomUUID().toString().replace("-", "")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private suspend fun listen(): SandboxResult = withContext(Dispatchers.IO) {
        socket.soTimeout = 1_000
        while (!socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (e: SocketTimeoutException) {
                continue
            } catch (e: Exception) {
                break
            }
            client.use { handle(it)?.let { result -> return@withContext result } }
        }
        SandboxResult(false, "Timed out waiting for Termux.")
    }

    private fun handle(client: Socket): SandboxResult? {
        client.soTimeout = 5_000
        val input = client.getInputStream()
        val requestLine = readLine(input) ?: return null
        val parts = requestLine.split(' ')
        val method = parts.getOrNull(0).orEmpty()
        val path = parts.getOrNull(1).orEmpty()
        var length = 0
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx > 0 && line.substring(0, idx).trim().equals("Content-Length", ignoreCase = true)) {
                length = line.substring(idx + 1).trim().toIntOrNull()?.coerceIn(0, 300_000) ?: 0
            }
        }
        val expected = "/done/$token/"
        if (method != "POST" || !path.startsWith(expected)) {
            client.getOutputStream().write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
            return null
        }
        val code = path.removePrefix(expected).substringBefore('?').toIntOrNull() ?: 1
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) break
            read += n
        }
        val raw = String(body, 0, read, Charsets.UTF_8)
        client.getOutputStream().run {
            write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray())
            flush()
        }
        return SandboxResult(code == 0, raw.take(200_000).ifBlank { if (code == 0) "Done." else "Failed with exit code $code." })
    }

    private fun readLine(input: java.io.InputStream): String? {
        val buf = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.isEmpty()) null else buf.toString()
            if (b == '\n'.code) return buf.toString().trimEnd('\r')
            if (buf.length > 8_192) return buf.toString()
            buf.append(b.toChar())
        }
    }

    private var running: kotlinx.coroutines.Deferred<SandboxResult>? = null

    fun start(): SandboxCallback {
        running = scope.async { listen() }
        return this
    }

    suspend fun await(timeoutMs: Long): SandboxResult {
        val job = running ?: start().running
        return withTimeoutOrNull(timeoutMs) { job?.await() } ?: SandboxResult(false, "The sandbox didn't answer. Make sure Termux is set up and try again.")
    }

    override fun close() {
        runCatching { socket.close() }
        scope.cancel()
    }
}

/**
 * Production Termux runner. Serves the project inline to a one-shot loopback callback listener,
 * sends one fixed script through Termux RUN_COMMAND, and waits boundedly for its result.
 */
class AndroidTermuxRunner(private val context: Context) : TermuxRunner {
    override fun available(): Boolean = com.maxos.app.brains.Termux.isInstalled(context)

    override suspend fun exec(project: CodeProject, command: String, timeoutMs: Long): SandboxResult {
        val callback = SandboxCallback().start()
        try {
            val dir = TermuxCommands.HOME + "/maxos-sbx/run-" + UUID.randomUUID().toString().take(10)
            val script = SandboxTransfer.buildScript(project, command, dir, callback.port, callback.token)
                ?: return SandboxResult(false, "This project is too large to send to the Termux sandbox.")
            val intent = com.maxos.app.brains.TermuxBootstrap.scriptIntent(script, background = true)
            val sent = runCatching {
                context.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrDefault(false)
            if (!sent) return SandboxResult(false, "Couldn't reach Termux. Install Termux, then try again.")
            return callback.await(timeoutMs)
        } finally {
            callback.close()
        }
    }
}

/** Writes a project as a zip with validated relative paths. */
object CodeZip {
    fun zip(project: CodeProject): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(out).use { z ->
            project.files.sortedBy { it.path }.forEach { f ->
                if (!CodeProjectStore.validPath(f.path)) return@forEach
                z.putNextEntry(java.util.zip.ZipEntry(f.path))
                z.write(f.content.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
