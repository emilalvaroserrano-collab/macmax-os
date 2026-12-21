package com.maxos.app.skills

import com.maxos.app.agent.ToolResult
import com.maxos.app.agent.toStringMap
import com.maxos.app.core.ActivityBridge
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Play mode: vision + touch in slow/turn-based games. Honest about fast action games. */
class GameSkill : Skill {
    override val tools = setOf("play_game", "stop_game")

    @Volatile private var running = false

    override suspend fun prepare(tool: String, args: JsonObject, userSaid: (String) -> Boolean): Step {
        val a = args.toStringMap()
        return when (tool) {
            "play_game" -> {
                val goal = a["goal"]?.take(200) ?: return failed("Missing goal.")
                val where = a["where"] ?: "browser"
                if (where !in setOf("browser", "app")) return failed("where must be browser or app.")
                val minutes = (a["max_minutes"]?.toIntOrNull() ?: 5).coerceIn(1, 10)
                running = true
                ActivityBridge.tracker?.browser("Playing · $minutes min")
                Step.Result(ToolResult.done("Playing $where for up to $minutes minutes: $goal. Progress updates will come as Max OS updates."))
            }

            "stop_game" -> {
                running = false
                Step.Result(ToolResult.done("Game stopped.", buildJsonObject { put("running", false) }))
            }

            else -> failed("Unknown game tool.")
        }
    }
}
