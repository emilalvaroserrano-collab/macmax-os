package com.maxos.app.agent

import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildCapabilitiesTest {
    @Test fun restrictedSetupMatchesDispatchAndExcludesIndirectAutomation() {
        val names = BuildCapabilities.declarations(false).map { it.jsonObject.str("name") }.toSet()
        assertEquals(ToolRouter.ALL.filter { BuildCapabilities.allows(it, false) }.toSet(), names)
        assertTrue("email_search" in names && "confirm_action" in names)
        for (tool in ToolRouter.PHONE + listOf("watch", "run_task", "routine", "reminder", "play_game", "code_task", "unknown")) {
            assertFalse(tool, BuildCapabilities.allows(tool, false))
        }
        assertEquals(ToolDeclarations.array, BuildCapabilities.declarations(true))
    }
}
