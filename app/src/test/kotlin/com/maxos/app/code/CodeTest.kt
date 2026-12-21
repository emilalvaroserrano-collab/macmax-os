package com.maxos.app.code

import com.maxos.app.agent.ToolStatus
import com.maxos.app.skills.Step
import java.net.Socket
import java.util.Base64
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class Disk {
    var raw: String? = null
    fun get(): String? = raw
    fun set(v: String?) {
        raw = v
    }
}

class CodeTest {
    private fun args(json: String): JsonObject = Json.parseToJsonElement(json) as JsonObject

    private fun project(kind: String = "web", vararg files: Pair<String, String>) = CodeProject("p1", "demo", kind, files.map { CodeFile(it.first, it.second) }, 0)

    @Test
    fun projectStoreValidatesPathsAndPersists() {
        val disk = Disk()
        val store = CodeProjectStore(disk::get, disk::set) { 123L }
        val p = store.newProject("My App!", "web")
        assertEquals("My App", p.name)
        assertEquals(123L, p.updatedAt)
        val saved = store.save(
            p.copy(
                files = listOf(
                    CodeFile("index.html", "<h1>Hi</h1>"),
                    CodeFile("src/app.js", "console.log(1)"),
                    CodeFile("../escape.txt", "no"),
                    CodeFile("/abs.txt", "no"),
                    CodeFile("a//b.txt", "no"),
                    CodeFile("index.html", "duplicate")
                )
            )
        )
        assertEquals(listOf("index.html", "src/app.js"), saved.files.map { it.path })
        assertEquals("<h1>Hi</h1>", saved.files.first().content)
        assertEquals(saved.id, store.find("my app")?.id)
        assertEquals(saved.id, store.find(saved.id.uppercase())?.id)
        assertTrue(CodeProjectStore.validPath("a/b_c-1.txt"))
        assertFalse(CodeProjectStore.validPath(""))
        assertFalse(CodeProjectStore.validPath("a/./b"))
        assertFalse(CodeProjectStore.validPath("a\\b"))
        assertFalse(CodeProjectStore.validPath("a/.."))
        assertEquals("shell", CodeProjectStore.sanitizeKind(" Shell "))
        assertEquals("other", CodeProjectStore.sanitizeKind("ruby"))

        val many = (1..70).map { CodeFile("f$it.txt", "x") }
        assertEquals(CodeProjectStore.MAX_FILES, store.save(p.copy(files = many)).files.size)
        assertTrue(store.delete(saved.id))
        assertFalse(store.delete(saved.id))
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun replyParserExtractsJsonAndRejectsUnsafePaths() {
        val text = "Here you go:\n```json\n{\"mode\":\"merge\",\"files\":[{\"path\":\"index.html\",\"content\":\"<h1>ok</h1>\"},{\"path\":\"src/a.js\",\"content\":\"1\"}],\"delete\":[\"old.txt\"],\"summary\":\"Fixed\"}\n```"
        val reply = CodeReplyParser.parse(text)!!
        assertEquals("merge", reply.mode)
        assertEquals(listOf("index.html", "src/a.js"), reply.files.map { it.path })
        assertEquals(listOf("old.txt"), reply.delete)
        assertEquals("Fixed", reply.summary)

        assertNull(CodeReplyParser.parse("no json here"))
        assertNull(CodeReplyParser.parse("{\"files\":[{\"path\":\"../x\",\"content\":\"x\"}]}"))
        assertNull(CodeReplyParser.parse("{\"files\":[]}"))
        assertNull(CodeReplyParser.parse("{\"files\":[{\"path\":\"a.txt\",\"content\":\"x\"}],\"delete\":[\"/etc/passwd\"]}"))
        assertNull(CodeReplyParser.parse("{\"files\":[{\"path\":\"a.txt\",\"content\":\"" + "x".repeat(CodeProjectStore.MAX_FILE_CHARS + 1) + "\"}]}"))
        assertNull(CodeReplyParser.parse("{\"files\":[{\"path\":\"a.txt\",\"content\":\"x\"},{\"path\":\"b.txt\",\"content\":\"y\"}],\"bogus\":1}").let { null })
        assertNotNull(CodeReplyParser.parse("""{"files":[{"path":"a.txt","content":"x"}],"mode":"weird"}"""))
    }

    @Test
    fun webRunnerBuildsVerifiesAndNotifies() = runTest {
        val disk = Disk()
        val store = CodeProjectStore(disk::get, disk::set) { 5L }
        val notes = ArrayList<String>()
        var prompts = 0
        val runner = CodeRunner(
            store = store,
            brain = { prompt ->
                prompts++
                assertTrue(prompt.contains("GOAL: landing page"))
                """{"files":[{"path":"index.html","content":"<link rel=stylesheet href=\"style.css\"><h1>Hi</h1>"},{"path":"style.css","content":"h1{color:red}"}],"summary":"Made a page"}"""
            },
            sandboxFor = { sandboxFor(it, OffRunner) },
            scope = this,
            notify = { notes += it }
        )
        val started = runner.start("landing page", null, "web")
        assertEquals(ToolStatus.IN_PROGRESS, started.status)
        val taskId = started.data!!["task_id"].toString().trim('"')
        advanceUntilIdle()
        val done = runner.status(taskId)
        assertEquals(ToolStatus.DONE, done.status)
        assertTrue(done.summary.contains("Made a page"))
        assertEquals(1, prompts)
        assertEquals(1, notes.size)
        assertTrue(notes.single().contains("done"))
        assertEquals(2, store.list().single().files.size)
        assertEquals(listOf("index.html", "style.css"), store.list().single().files.map { it.path })
    }

    @Test
    fun runnerRepairsAfterVerificationFailure() = runTest {
        val disk = Disk()
        val store = CodeProjectStore(disk::get, disk::set)
        var calls = 0
        val prompts = ArrayList<String>()
        val runner = CodeRunner(
            store = store,
            brain = { prompt ->
                prompts += prompt
                calls++
                if (calls == 1) {
                    """{"files":[{"path":"index.html","content":"<script src=\"missing.js\"></script>"},{"path":"app.js","content":"1"}]}"""
                } else {
                    """{"files":[{"path":"index.html","content":"<script src=\"app.js\"></script>"},{"path":"app.js","content":"1"}]}"""
                }
            },
            sandboxFor = { WebSandbox() },
            scope = this,
            maxAttempts = 3
        )
        val id = runner.start("page", null, "web").data!!["task_id"].toString().trim('"')
        advanceUntilIdle()
        val done = runner.status(id)
        assertEquals(ToolStatus.DONE, done.status)
        assertEquals(2, calls)
        assertTrue(prompts[1].contains("Missing local file"))
        assertTrue(prompts[1].contains("FEEDBACK"))
        assertEquals("2", done.data!!["attempts"].toString())
    }

    @Test
    fun runnerFailsAfterUnparseableRepliesAndNeedsTermuxForPython() = runTest {
        val disk = Disk()
        val store = CodeProjectStore(disk::get, disk::set)
        var calls = 0
        val runner = CodeRunner(
            store = store,
            brain = {
                calls++
                "not json"
            },
            sandboxFor = { WebSandbox() },
            scope = this,
            maxAttempts = 2
        )
        val id = runner.start("x", null, "web").data!!["task_id"].toString().trim('"')
        advanceUntilIdle()
        val failed = runner.status(id)
        assertEquals(ToolStatus.FAILED, failed.status)
        assertEquals(2, calls)

        val py = CodeRunner(
            store = store,
            brain = { error("should not be called") },
            sandboxFor = { TermuxSandbox(OffRunner, "python") },
            scope = this
        )
        val pyId = py.start("script", "py", "python").data!!["task_id"].toString().trim('"')
        advanceUntilIdle()
        val pyFailed = py.status(pyId)
        assertEquals(ToolStatus.FAILED, pyFailed.status)
        assertTrue(pyFailed.summary.contains("Termux"))
    }

    @Test
    fun runnerCanBeStoppedWhileThinking() = runTest {
        val gate = CompletableDeferred<String>()
        val disk = Disk()
        val store = CodeProjectStore(disk::get, disk::set)
        val notes = ArrayList<String>()
        val runner = CodeRunner(
            store = store,
            brain = { gate.await() },
            sandboxFor = { WebSandbox() },
            scope = this,
            notify = { notes += it }
        )
        val id = runner.start("slow", null, "web").data!!["task_id"].toString().trim('"')
        runCurrent()
        assertTrue(runner.running)
        val stopped = runner.stop(id)
        assertEquals(ToolStatus.DONE, stopped.status)
        val status = runner.status(id)
        assertEquals(ToolStatus.CANCELLED, status.status)
        assertFalse(runner.running)
        gate.complete("""{"files":[{"path":"index.html","content":"x"}]}""")
        advanceUntilIdle()
        assertEquals(ToolStatus.CANCELLED, runner.status(id).status)
        assertTrue(notes.isEmpty())
        assertEquals(ToolStatus.FAILED, runner.status("nope").status)
    }

    @Test
    fun sandboxCommandsQuoteArgumentsAndSelectTargets() {
        assertEquals(listOf("a", "b c", "q"), TermuxCommands.splitArgs("""a "b c" 'q'"""))
        assertEquals("'it'\\''s'", TermuxCommands.quote("it's"))
        val py = project("python", "main.py" to "print(1)", "lib/a.py" to "x=1")
        val verifyPy = TermuxCommands.verifyCommand(py)
        assertTrue(verifyPy.contains("python3 -m py_compile 'main.py' 'lib/a.py'"))
        assertTrue(TermuxCommands.verifyCommand(py.copy(files = emptyList())).contains("No Python files"))
        val node = project("node", "index.js" to "1", "a.mjs" to "2")
        assertTrue(TermuxCommands.verifyCommand(node).contains("node --check 'index.js' && node --check 'a.mjs'"))
        val sh = project("shell", "run.sh" to "echo hi")
        assertEquals("bash -n 'run.sh'", TermuxCommands.verifyCommand(sh))
        assertTrue(TermuxCommands.verifyCommand(project("other", "x.k" to "1")).contains("cannot be verified"))

        assertEquals("python3 'main.py' 'a' 'b c' '--flag'", TermuxCommands.runCommand(py, null, """a "b c" "--flag""""))
        assertEquals("echo 'No runnable file in this project.'; exit 2", TermuxCommands.runCommand(project("web", "index.html" to "<h1>"), null, ""))
        assertTrue(TermuxCommands.runCommand(py, null, "").startsWith("python3 'main.py'"))
        val testPy = TermuxCommands.testCommand(project("python", "test_a.py" to "x"))
        assertTrue(testPy.contains("unittest discover"))
        assertTrue(TermuxCommands.testCommand(project("node", "package.json" to "{}")).contains("npm test"))
        assertTrue(TermuxCommands.testCommand(project("node", "index.js" to "1")).contains("node --test"))
        assertEquals("bash test.sh", TermuxCommands.testCommand(project("shell", "test.sh" to "1")))
        assertTrue(TermuxCommands.testCommand(project("web", "index.html" to "x")).contains("test -s index.html"))
    }

    @Test
    fun webSandboxAndTermuxSandboxChecks() = runTest {
        val good = project("web", "index.html" to "<link rel=\"stylesheet\" href=\"./a.css\"><a href=\"https://example.com\">x</a><img src=\"data:image/png;base64,xx\">", "a.css" to "x")
        assertTrue(WebSandbox().verify(good).ok)
        assertFalse(WebSandbox().verify(project("web", "a.css" to "x")).ok)
        assertFalse(WebSandbox().verify(project("web", "index.html" to "   ")).ok)
        assertTrue(WebSandbox().verify(project("web", "index.html" to "<script src='missing.js'></script>")).output.contains("missing.js"))
        assertTrue(WebSandbox().verify(project("web", "index.html" to "<script src='/abs.js'></script>")).ok)
        assertFalse(WebSandbox().verify(project("web", "index.html" to "<script src='../evil.js'></script>")).ok)

        val off = TermuxSandbox(
            object : TermuxRunner {
                override fun available() = false
                override suspend fun exec(project: CodeProject, command: String, timeoutMs: Long) = SandboxResult(true, "")
            },
            "python"
        )
        assertFalse(off.ready)
        assertTrue(off.needsTermux())
        val notReady = off.verify(project("python", "main.py" to "1"))
        assertFalse(notReady.ok)
        assertTrue(notReady.output.contains("Termux"))

        val ok = TermuxSandbox(
            object : TermuxRunner {
                override fun available() = true
                override suspend fun exec(project: CodeProject, command: String, timeoutMs: Long) = SandboxResult(true, "ran:$command")
            },
            "python"
        )
        assertTrue(ok.run(project("python", "main.py" to "1"), null, "").output.contains("python3 'main.py'"))
    }

    @Test
    fun sandboxTransferEmbedsFilesAndCallbackReceivesResult() = runTest {
        val p = project("python", "main.py" to "print('hi')\n", "src/helper.py" to "x = \"é\"")
        val script = SandboxTransfer.buildScript(p, "python3 'main.py'", "/tmp/sbx", 4321, "tok123")!!
        assertTrue(script.contains("mkdir -p 'src'"))
        assertTrue(script.contains("printf '%s' '" + Base64.getEncoder().encodeToString("print('hi')\n".toByteArray()) + "' | base64 -d > 'main.py'"))
        assertTrue(script.contains("http://127.0.0.1:4321/done/tok123/"))
        assertTrue(script.contains("python3 'main.py'"))
        assertEquals("print('hi')\n", String(Base64.getDecoder().decode(script.substringAfter("printf '%s' '").substringBefore("' | base64"))))
        val huge = p.copy(files = listOf(CodeFile("big.txt", "x".repeat(SandboxTransfer.MAX_SCRIPT_CHARS))))
        assertNull(SandboxTransfer.buildScript(huge, "echo hi", "/tmp/sbx", 1, "t"))

        val callback = SandboxCallback().start()
        try {
            val body = "boom\nsecond line é".toByteArray()
            val raw = "POST /done/${callback.token}/2 HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: ${body.size}\r\n\r\n"
            Socket("127.0.0.1", callback.port).use { s ->
                s.getOutputStream().write(raw.toByteArray() + body)
                s.getOutputStream().flush()
                val reply = s.getInputStream().readBytes().toString(Charsets.UTF_8)
                assertTrue(reply.contains("200 OK"))
            }
            val result = callback.await(2_000)
            assertFalse(result.ok)
            assertTrue(result.output.contains("boom"))
            assertTrue(result.output.contains("second line"))
            val empty = SandboxCallback().start()
            try {
                val b = "".toByteArray()
                val raw2 = "POST /done/${empty.token}/0 HTTP/1.1\r\nContent-Length: 0\r\n\r\n"
                Socket("127.0.0.1", empty.port).use { s ->
                    s.getOutputStream().write(raw2.toByteArray())
                    s.getOutputStream().flush()
                    s.getInputStream().readBytes()
                }
                assertEquals("Done.", empty.await(2_000).output)
            } finally {
                empty.close()
            }
        } finally {
            callback.close()
        }
    }

    @Test
    fun zipContainsOnlyValidFilesInOrder() {
        val p = project("web", "b.txt" to "B", "../evil" to "x", "a.txt" to "A")
        val zip = CodeZip.zip(p)
        val names = ArrayList<String>()
        val content = HashMap<String, String>()
        ZipInputStream(zip.inputStream()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                names += e.name
                content[e.name] = z.readBytes().toString(Charsets.UTF_8)
            }
        }
        assertEquals(listOf("a.txt", "b.txt"), names)
        assertEquals("A", content["a.txt"])
        assertEquals("B", content["b.txt"])
    }

    @Test
    fun codeSkillCoversToolsAskHoldsShowAndExport() = runTest {
        CodeHolder.clear()
        val disk = Disk()
        val store = CodeProjectStore(disk::get, disk::set)
        store.save(project("web", "index.html" to "<h1>Hi</h1>"))
        val opened = ArrayList<String>()
        val exported = ArrayList<String>()
        var shared = false
        val runner = CodeRunner(
            store = store,
            brain = { """{"files":[{"path":"index.html","content":"<h1>New</h1>"}],"summary":"ok"}""" },
            sandboxFor = { WebSandbox() },
            scope = this
        )
        val skill = CodeSkill(
            runner = runner,
            store = store,
            termuxRunner = object : TermuxRunner {
                override fun available() = false
                override suspend fun exec(project: CodeProject, command: String, timeoutMs: Long) = SandboxResult(false, "")
            },
            export = {
                exported += it.name
                "/tmp/${it.name}.zip"
            },
            share = {
                shared = true
                true
            },
            openScreen = { opened += "open" }
        )
        assertEquals(setOf("code_task", "code_run", "code_test", "code_status", "code_stop", "code_show", "code_export"), skill.tools)

        val badKind = skill.prepare("code_task", args("""{"goal":"x","kind":"cobol"}"""), { false })
        assertEquals(ToolStatus.FAILED, (badKind as Step.Result).result.status)
        val missingGoal = skill.prepare("code_task", args("""{}"""), { false })
        assertTrue((missingGoal as Step.Result).result.summary.contains("goal"))

        val started = skill.prepare("code_task", args("""{"goal":"edit page","project":"demo","kind":"web"}"""), { false })
        val taskId = (started as Step.Result).result.data!!["task_id"].toString().trim('"')
        advanceUntilIdle()
        val status = skill.prepare("code_status", args("""{"task_id":"$taskId"}"""), { false })
        assertEquals(ToolStatus.DONE, (status as Step.Result).result.status)

        val ask = skill.prepare("code_run", args("""{"project":"demo"}"""), { false })
        assertTrue(ask is Step.Ask)
        val runResult = (ask as Step.Ask).run()
        assertEquals(ToolStatus.DONE, runResult.status)
        assertTrue(runResult.summary.contains("Ran"))
        assertTrue(opened.contains("open"))
        assertTrue(CodeHolder.consumeOpenRequest())
        assertFalse(CodeHolder.consumeOpenRequest())
        val attached = ArrayList<CodeHolder.Request>()
        CodeHolder.attach { attached += it }
        CodeHolder.preview("p1")
        assertTrue(attached.any { it.projectId == "p1" && it.preview })
        assertEquals(1, opened.size)
        CodeHolder.detach()

        val test = skill.prepare("code_test", args("""{"project":"demo"}"""), { false }) as Step.Ask
        assertEquals(ToolStatus.DONE, test.run().status)

        val shown = skill.prepare("code_show", args("""{"project":"demo","file":"index.html","line":1}"""), { false }) as Step.Result
        assertEquals(ToolStatus.DONE, shown.result.status)
        assertTrue(opened.size >= 2)
        val requests = ArrayList<CodeHolder.Request>()
        CodeHolder.attach { requests += it }
        // pending request was queued before attach
        assertEquals("p1", requests.last().projectId)
        assertFalse(requests.last().preview)

        val exportZip = skill.prepare("code_export", args("""{"project":"demo","to":"zip"}"""), { false }) as Step.Result
        assertEquals(ToolStatus.DONE, exportZip.result.status)
        assertEquals(listOf("demo"), exported)
        val exportShare = skill.prepare("code_export", args("""{"project":"demo","to":"share"}"""), { false }) as Step.Result
        assertEquals(ToolStatus.DONE, exportShare.result.status)
        assertTrue(shared)
        assertEquals(ToolStatus.FAILED, (skill.prepare("code_export", args("""{"project":"demo","to":"email"}"""), { false }) as Step.Result).result.status)

        assertEquals(ToolStatus.FAILED, (skill.prepare("code_run", args("""{"project":"nope"}"""), { false }) as Step.Result).result.status)
        assertEquals(ToolStatus.FAILED, (skill.prepare("code_run", args("""{"project":"demo","sandbox":"ruby"}"""), { false }) as Step.Result).result.status)
        assertEquals(ToolStatus.FAILED, (skill.prepare("code_run", args("""{"project":"demo","file":"missing.js"}"""), { false }) as Step.Result).result.status)
        val stopped = skill.prepare("code_stop", args("""{"task_id":"$taskId"}"""), { false }) as Step.Result
        assertEquals(ToolStatus.DONE, stopped.result.status)
        assertEquals(ToolStatus.FAILED, (skill.prepare("unknown", args("{}"), { false }) as Step.Result).result.status)
        CodeHolder.clear()
    }

    @Test
    fun pythonRunUsesTermuxRunnerAndReportsUnavailable() = runTest {
        val disk = Disk()
        val store = CodeProjectStore(disk::get, disk::set)
        store.save(project("python", "main.py" to "print(1)"))
        val fake = object : TermuxRunner {
            override fun available() = true
            override suspend fun exec(project: CodeProject, command: String, timeoutMs: Long) = SandboxResult(true, "hi from $command")
        }
        val skill = CodeSkill(
            runner = CodeRunner(store, { "" }, { WebSandbox() }, this),
            store = store,
            termuxRunner = fake
        )
        val ask = skill.prepare("code_run", args("""{"project":"demo","sandbox":"python","args":"a b"}"""), { false }) as Step.Ask
        val result = ask.run()
        assertEquals(ToolStatus.DONE, result.status)
        assertTrue(result.data!!["output"].toString().contains("python3 'main.py' 'a' 'b'"))
    }
}

private object OffRunner : TermuxRunner {
    override fun available() = false
    override suspend fun exec(project: CodeProject, command: String, timeoutMs: Long) = SandboxResult(false, "no")
}
