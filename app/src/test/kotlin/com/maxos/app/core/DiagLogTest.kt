package com.maxos.app.core

import com.maxos.app.agent.ToolCall
import com.maxos.app.agent.ToolResult
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DiagLogTest {
    @Test fun screenAndTypedTextBecomeLengths() {
        assertEquals("Tapped <6>.", DiagLog.mask("Tapped \"Kim S.\"."))
        assertEquals(
            "{text(5),target(2)}",
            ToolCall(
                "1",
                "type_text",
                buildJsonObject {
                    put("text", "hello")
                    put("target", "n1")
                }
            ).sizes()
        )
        assertFalse("Kim" in ToolResult.done("Calling Kim.").diag("phone_call"))
    }

    @Test fun keepsTheLastThirty() {
        repeat(40) { DiagLog.log { "line $it" } }
        assertEquals((10..39).map { "line $it" }, DiagLog.recent.value)
    }
}
