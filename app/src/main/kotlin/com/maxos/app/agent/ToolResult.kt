package com.maxos.app.agent

import com.maxos.app.core.DiagLog
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

enum class ToolStatus(val wire: String) {
    DONE("done"),
    NEEDS_CONFIRMATION("needs_confirmation"),
    IN_PROGRESS("in_progress"),
    FAILED("failed"),
    CANCELLED("cancelled"),
    BLOCKED("blocked")
}

/** Common result envelope (§4). [summary] is one short line the model can say. */
data class ToolResult(
    val status: ToolStatus,
    val summary: String,
    val data: JsonObject? = null,
    val screenAfter: String? = null,
    /** A5: what is happening now, so Max never describes the screen from memory. */
    val now: String? = null
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("status", status.wire)
        put("summary", summary)
        now?.let { put("now", it) }
        data?.let { put("data", it) }
        screenAfter?.let { put("screen_after", it) }
    }

    /** For DiagLog. Only phone tools have summaries written by us; the rest can hold names and messages. */
    fun diag(tool: String): String = "${status.wire} ok=${status == ToolStatus.DONE} " +
        if (tool in ToolRouter.PHONE) DiagLog.mask(summary) else "summary(${summary.length})"

    companion object {
        fun done(summary: String, data: JsonObject? = null, screenAfter: String? = null) = ToolResult(ToolStatus.DONE, summary, data, screenAfter)
        fun failed(summary: String, data: JsonObject? = null) = ToolResult(ToolStatus.FAILED, summary, data)
        fun blocked(summary: String) = ToolResult(ToolStatus.BLOCKED, summary)
        fun cancelled() = ToolResult(ToolStatus.CANCELLED, "Cancelled.")
    }
}

data class ToolCall(val id: String, val name: String, val args: JsonObject) {
    /** Argument names with the length of each value, for DiagLog. */
    fun sizes(): String = args.entries.joinToString(",", "{", "}") { (k, v) -> "$k(${(v as? JsonPrimitive)?.contentOrNull?.length ?: v.toString().length})" }
}
