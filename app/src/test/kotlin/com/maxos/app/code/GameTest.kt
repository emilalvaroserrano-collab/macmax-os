package com.maxos.app.code

import com.maxos.app.agent.ToolStatus
import com.maxos.app.skills.Skill
import com.maxos.app.skills.Step
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GameTest {
    private val skill = com.maxos.app.skills.GameSkill()

    @Test
    fun gameSkillTools() {
        assertEquals(setOf("play_game", "stop_game"), skill.tools)
    }

    @Test
    fun playGameHasGoal() = runTest {
        val result = skill.prepare("play_game", androidJson("""{"goal":"test game","where":"browser","max_minutes":5}"""), { false })
        assertNotNull(result)
        assertTrue(result is Step.Result)
        assertEquals(ToolStatus.DONE, (result as Step.Result).result.status)
    }

    @Test
    fun stopGame() = runTest {
        val result = skill.prepare("stop_game", androidJson("""{}"""), { false })
        assertNotNull(result)
        assertTrue(result is Step.Result)
        assertEquals(ToolStatus.DONE, (result as Step.Result).result.status)
    }

    @Test
    fun playGameMissingGoal() = runTest {
        val result = skill.prepare("play_game", androidJson("""{}"""), { false })
        assertNotNull(result)
        assertTrue(result is Step.Result)
        assertEquals(ToolStatus.FAILED, (result as Step.Result).result.status)
    }

    @Test
    fun playGameInvalidWhere() = runTest {
        val result = skill.prepare("play_game", androidJson("""{"goal":"x","where":"invalid"}"""), { false })
        assertNotNull(result)
        assertTrue(result is Step.Result)
        assertEquals(ToolStatus.FAILED, (result as Step.Result).result.status)
    }

    private fun androidJson(s: String): kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.Json.parseToJsonElement(s) as kotlinx.serialization.json.JsonObject
}
