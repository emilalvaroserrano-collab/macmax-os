package com.maxos.app.skills

import com.maxos.app.agent.ToolResult
import kotlinx.serialization.json.JsonObject

/** A group of tools that work through Android APIs instead of the screen. */
interface Skill {
    val tools: Set<String>

    /** Drop in-memory drafts and similar session data without dispatching them. */
    fun clearTransient() = Unit

    /** Checks and resolves the request without doing it. [userSaid] tells whether the user spoke a text recently. */
    suspend fun prepare(tool: String, args: JsonObject, userSaid: (String) -> Boolean): Step
}

sealed interface Step {
    /** Finished, or impossible. */
    data class Result(val result: ToolResult) : Step

    /** Safe to run right away. */
    class Run(val run: suspend () -> ToolResult) : Step

    /** A payment must be confirmed by both voice and an on-screen Approve tap. */
    class Ask(val question: String, val approveTap: Boolean = false, val run: suspend () -> ToolResult) : Step
}

/** Thrown when Android hasn't granted what a skill needs. */
class NeedsAccess(val what: String) : Exception(what)

fun failed(why: String) = Step.Result(ToolResult.failed(why))
