package com.maxos.app.code

import com.maxos.app.agent.ToolResult
import com.maxos.app.agent.toStringMap
import com.maxos.app.skills.Skill
import com.maxos.app.skills.Step
import com.maxos.app.skills.failed
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Opens one project in Max Studio's code screen; a pending request is delivered when the screen attaches. */
object CodeHolder {
    data class Request(val projectId: String, val file: String?, val line: Int, val preview: Boolean)

    @Volatile var open: (() -> Unit)? = null

    @Volatile private var listener: ((Request) -> Unit)? = null

    @Volatile private var pending: Request? = null

    @Volatile private var openRequested = false

    fun show(projectId: String, file: String? = null, line: Int = 1) {
        pending = Request(projectId, file, line.coerceAtLeast(1), false)
        openRequested = true
        open?.invoke()
        deliver()
    }

    fun preview(projectId: String) {
        pending = Request(projectId, "index.html", 1, true)
        openRequested = true
        open?.invoke()
        deliver()
    }

    /** True when a tool asked for the screen while the activity wasn't listening yet. */
    fun consumeOpenRequest(): Boolean = openRequested.also { openRequested = false }

    fun attach(handler: (Request) -> Unit) {
        listener = handler
        deliver()
    }

    fun detach() {
        listener = null
    }

    fun clear() {
        open = null
        listener = null
        pending = null
        openRequested = false
    }

    private fun deliver() {
        val request = pending ?: return
        val handler = listener ?: return
        pending = null
        handler(request)
    }
}

/** Max Code tools: build with a coding sub-model, run in a sandbox, export, and show in Studio. */
class CodeSkill(
    private val runner: CodeRunner,
    private val store: CodeProjectStore,
    private val termuxRunner: TermuxRunner,
    private val export: suspend (CodeProject) -> String? = { null },
    private val share: suspend (CodeProject) -> Boolean = { false },
    private val openScreen: () -> Unit = {}
) : Skill {
    override val tools = setOf("code_task", "code_run", "code_test", "code_status", "code_stop", "code_show", "code_export")

    override suspend fun prepare(tool: String, args: JsonObject, userSaid: (String) -> Boolean): Step {
        val a = args.toStringMap()
        return when (tool) {
            "code_task" -> {
                val goal = a["goal"]?.trim() ?: return failed("Missing goal.")
                if (goal.isBlank()) return failed("Missing goal.")
                val rawKind = a["kind"]
                if (rawKind != null && rawKind !in CodeProjectStore.KINDS) return failed("Unknown project kind.")
                val kind = rawKind ?: "web"
                Step.Result(runner.start(goal, a["project"], kind))
            }

            "code_run" -> {
                val ref = a["project"] ?: return failed("Missing project.")
                val project = store.find(ref) ?: return failed("No project \"$ref\".")
                val file = a["file"]?.takeIf { it.isNotBlank() }
                if (file != null && project.files.none { it.path == file }) {
                    return failed("That file isn't in the project.")
                }
                val sandbox = when (a["sandbox"]) {
                    null -> sandboxFor(project.kind, termuxRunner)
                    "web" -> WebSandbox()
                    "python" -> TermuxSandbox(termuxRunner, "python")
                    "linux" -> TermuxSandbox(termuxRunner, "shell")
                    else -> return failed("Use web, python or linux.")
                }
                Step.Ask("Run \"${project.name}\" in the ${sandboxKindLabel(sandbox)} sandbox?") {
                    val result = sandbox.run(project, file, a["args"].orEmpty())
                    if (result.ok && sandbox is WebSandbox) {
                        CodeHolder.preview(project.id)
                        openScreen()
                    }
                    report(result, if (result.ok) "Ran \"${project.name}\"." else "Run failed")
                }
            }

            "code_test" -> {
                val ref = a["project"] ?: return failed("Missing project.")
                val project = store.find(ref) ?: return failed("No project \"$ref\".")
                val sandbox = sandboxFor(project.kind, termuxRunner)
                Step.Ask("Run tests for \"${project.name}\"?") {
                    val result = sandbox.test(project)
                    if (result.ok && sandbox is WebSandbox) {
                        CodeHolder.preview(project.id)
                        openScreen()
                    }
                    report(result, if (result.ok) "Tests passed for \"${project.name}\"." else "Tests failed")
                }
            }

            "code_status" -> {
                val id = a["task_id"] ?: return failed("Missing task_id.")
                Step.Result(runner.status(id))
            }

            "code_stop" -> {
                val id = a["task_id"] ?: return failed("Missing task_id.")
                Step.Result(runner.stop(id))
            }

            "code_show" -> {
                val ref = a["project"] ?: return failed("Missing project.")
                val project = store.find(ref) ?: return failed("No project \"$ref\".")
                val file = a["file"]?.takeIf { requested -> project.files.any { it.path == requested } }
                val line = a["line"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
                CodeHolder.show(project.id, file, line)
                openScreen()
                Step.Result(ToolResult.done("Opened \"${project.name}\" in Max Studio's code view.", buildJsonObject { put("project_id", project.id) }))
            }

            "code_export" -> {
                val ref = a["project"] ?: return failed("Missing project.")
                val project = store.find(ref) ?: return failed("No project \"$ref\".")
                when (a["to"] ?: "downloads") {
                    "share" -> Step.Result(
                        if (share(project)) ToolResult.done("Shared \"${project.name}\" as a zip.") else ToolResult.failed("Sharing isn't available.")
                    )

                    "zip", "downloads" -> {
                        val path = export(project)
                        Step.Result(
                            if (path != null) {
                                ToolResult.done("Saved \"${project.name}\" as a zip.", buildJsonObject { put("path", path) })
                            } else {
                                ToolResult.failed("Couldn't save the zip.")
                            }
                        )
                    }

                    else -> failed("Use zip, share or downloads.")
                }
            }

            else -> failed("Unknown code tool.")
        }
    }

    private fun sandboxKindLabel(sandbox: CodeSandbox): String = when (sandbox) {
        is WebSandbox -> "web"
        is TermuxSandbox -> if (sandbox.kind == "python") "Python" else "Linux"
        else -> "code"
    }

    private fun report(result: SandboxResult, okSummary: String): ToolResult {
        val output = result.output.take(2_000)
        return if (result.ok) {
            ToolResult.done(okSummary, buildJsonObject { put("output", output) })
        } else {
            ToolResult.failed("$okSummary: $output".take(2_200))
        }
    }
}
