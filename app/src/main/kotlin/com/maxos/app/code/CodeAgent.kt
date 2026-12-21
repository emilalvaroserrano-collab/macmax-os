package com.maxos.app.code

import com.maxos.app.agent.ToolResult
import com.maxos.app.agent.ToolStatus
import com.maxos.app.core.ActivityTracker
import com.maxos.app.core.TaskRecord
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** Parsed coding-model reply: files to write, paths to delete, and whether it is a partial edit. */
data class CodeReply(
    val files: List<CodeFile>,
    val delete: List<String> = emptyList(),
    val mode: String = "replace",
    val summary: String = ""
)

object CodeReplyParser {
    fun extract(text: String): JsonObject? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { Json.parseToJsonElement(text.substring(start, end + 1)) as? JsonObject }.getOrNull()
    }

    fun parse(text: String): CodeReply? {
        val o = extract(text) ?: return null
        val mode = o["mode"]?.jsonPrimitive?.contentOrNull?.lowercase()?.takeIf { it == "merge" || it == "replace" } ?: "replace"
        val files = ArrayList<CodeFile>()
        (o["files"] as? JsonArray)?.forEach { e ->
            val fo = e as? JsonObject ?: return null
            val path = fo["path"]?.jsonPrimitive?.contentOrNull?.trim() ?: return null
            val content = fo["content"]?.jsonPrimitive?.contentOrNull ?: return null
            if (!CodeProjectStore.validPath(path)) return null
            if (content.length > CodeProjectStore.MAX_FILE_CHARS) return null
            files += CodeFile(path, content)
        }
        val delete = (o["delete"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        if (delete.any { !CodeProjectStore.validPath(it) }) return null
        if (files.isEmpty() && delete.isEmpty()) return null
        if (files.size > CodeProjectStore.MAX_FILES) return null
        val summary = o["summary"]?.jsonPrimitive?.contentOrNull.orEmpty().take(200)
        return CodeReply(files, delete, mode, summary)
    }
}

/** Runs a coding sub-model, validates its JSON project, verifies it, and feeds failures back (repair loop). */
class CodeRunner(
    private val store: CodeProjectStore,
    private val brain: suspend (String) -> String,
    private val sandboxFor: (String) -> CodeSandbox,
    private val scope: CoroutineScope,
    private val activity: ActivityTracker? = null,
    private val notify: (String) -> Unit = {},
    private val maxAttempts: Int = 3
) {
    private class Task(val id: String, val goal: String, val project: CodeProject) {
        lateinit var job: Job
        var step = 0
        var lastAction = "starting"
        var result: ToolResult? = null
    }

    private val tasks = LinkedHashMap<String, Task>()
    private var counter = 0

    val running: Boolean get() = tasks.values.any { it.result == null && it.job.isActive }

    @Synchronized
    fun start(goal: String, projectRef: String?, kind: String?): ToolResult {
        val cleanGoal = goal.trim().take(2_000)
        if (cleanGoal.isBlank()) return ToolResult.failed("Missing goal.")
        val existing = projectRef?.let { store.find(it) }
        val project = existing ?: store.newProject(projectRef ?: cleanGoal.take(32), kind ?: "web")
        val task = Task("c${++counter}", cleanGoal, project)
        tasks[task.id] = task
        while (tasks.size > 10) tasks.remove(tasks.keys.first())
        task.job = scope.launch { runTask(task, existing != null) }
        return ToolResult(
            ToolStatus.IN_PROGRESS,
            "Started coding task ${task.id}. Progress and the result will come back as Max OS updates.",
            buildJsonObject { put("task_id", task.id) }
        )
    }

    @Synchronized
    fun status(taskId: String): ToolResult {
        val t = tasks[taskId] ?: return ToolResult.failed("No code task $taskId.")
        t.result?.let { return it }
        return ToolResult(
            ToolStatus.IN_PROGRESS,
            t.lastAction,
            buildJsonObject {
                put("task_id", t.id)
                put("step", t.step)
            }
        )
    }

    @Synchronized
    fun stop(taskId: String?): ToolResult {
        val active = tasks.values.filter { it.result == null && (taskId == null || it.id == taskId) }
        active.forEach {
            it.result = ToolResult.cancelled()
            it.job.cancel()
            activity?.taskDone(it.id, "cancelled")
        }
        return ToolResult.done(if (active.isEmpty()) "Nothing was coding." else "Stopped coding.")
    }

    private suspend fun runTask(task: Task, isEdit: Boolean) {
        var project = task.project
        val readSpec = "Readable specs: ${CodeProjectStore.KINDS.joinToString()}"
        var feedback = ""
        var attempts = 0
        try {
            val sandbox = sandboxFor(project.kind)
            while (attempts < maxAttempts) {
                attempts++
                task.step = attempts
                if (sandbox.needsTermux() && !sandbox.ready) {
                    finish(
                        task,
                        ToolResult.failed(
                            "This ${project.kind} project needs Termux to verify. Install Termux from Brains settings, then ask again.",
                            buildJsonObject { put("project_id", project.id) }
                        )
                    )
                    return
                }
                task.lastAction = "asking the coding model (attempt $attempts of $maxAttempts)"
                activity?.task(TaskRecord(task.id, task.goal, attempts, maxAttempts, task.lastAction, "running"))
                val prompt = CodePrompts.task(task.goal, project, isEdit && attempts == 1, feedback, readSpec)
                val reply = runCatching { brain(prompt) }.getOrElse { e ->
                    if (e is CancellationException) throw e
                    val failed = ToolResult.failed("The coding model failed: ${e.message ?: "check Brains settings"}")
                    finish(task, failed)
                    return
                }
                val parsed = CodeReplyParser.parse(reply)
                if (parsed == null) {
                    feedback = "Your previous reply was not a valid JSON project with {\"files\":[{\"path\":\"index.html\",\"content\":\"...\"}],\"summary\":\"...\"}. Try again."
                    continue
                }
                project = apply(project, parsed)
                task.lastAction = "verifying ${project.name}"
                val saved = store.save(project)
                project = saved
                val check = sandbox.verify(saved)
                if (check.ok) {
                    val files = saved.files.joinToString(", ") { it.path }.take(200)
                    val result = ToolResult.done(
                        "Built \"${saved.name}\" (${saved.kind}) as project ${saved.id}. Files: $files. ${parsed.summary}".trim(),
                        buildJsonObject {
                            put("project_id", saved.id)
                            put("attempts", attempts)
                            put("verified", true)
                        }
                    )
                    finish(task, result)
                    return
                }
                feedback = "Verification failed:\n${check.output.take(1_500)}\nFix the project and return the complete JSON."
            }
            val failed = ToolResult.failed(
                "Couldn't build \"${project.name}\" after $maxAttempts attempts. Last problem: ${feedback.take(300)}",
                buildJsonObject { put("project_id", project.id) }
            )
            finish(task, failed)
        } catch (e: CancellationException) {
            if (task.result == null) task.result = ToolResult.cancelled()
            throw e
        } catch (e: Exception) {
            finish(task, ToolResult.failed("Coding task failed: ${e.message ?: e::class.simpleName}"))
        }
    }

    private fun apply(project: CodeProject, reply: CodeReply): CodeProject {
        val merged = LinkedHashMap<String, String>()
        if (reply.mode == "merge") project.files.forEach { merged[it.path] = it.content }
        reply.files.forEach { merged[it.path] = it.content }
        reply.delete.forEach { merged.remove(it) }
        return project.copy(files = merged.map { CodeFile(it.key, it.value) })
    }

    private fun finish(task: Task, result: ToolResult) {
        task.result = result
        activity?.taskDone(task.id, result.status.wire)
        notify("Code task ${task.id} ${result.status.wire}: ${result.summary}")
    }

    companion object {
        fun newProjectId(): String = "p" + UUID.randomUUID().toString().take(8)
    }
}

object CodePrompts {
    fun task(goal: String, project: CodeProject, edit: Boolean, feedback: String, specs: String): String = buildString {
        appendLine("You are Max's coding sub-model. Build or edit a small project on an Android phone.")
        appendLine("Reply with exactly one JSON object and nothing else:")
        appendLine("""{"mode":"replace","files":[{"path":"index.html","content":"..."}],"delete":[],"summary":"one short sentence"}""")
        appendLine("Rules: relative paths only (letters, digits, . _ - and /), at most 60 files, keep each file under 160 KB.")
        appendLine("Use \"replace\" to return the whole project or \"merge\" to write only changed files. No markdown fences.")
        appendLine("Write complete runnable code. Never invent credentials or external API keys.")
        appendLine(specs)
        appendLine("GOAL: $goal")
        appendLine("PROJECT: ${project.name} (${project.id}), kind=${project.kind}, existing=${edit || project.files.isNotEmpty()}")
        if (project.files.isNotEmpty()) {
            appendLine("CURRENT FILES:")
            project.files.take(20).forEach { f ->
                appendLine("--- ${f.path} (${f.content.length} chars) ---")
                appendLine(f.content.take(6_000))
            }
        }
        if (feedback.isNotBlank()) appendLine("FEEDBACK:\n$feedback")
    }.take(24_000)
}
