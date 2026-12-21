package com.maxos.app.agent

import com.maxos.app.coworkers.FieldKind
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ToolRouterNewToolsTest {
    private val phone = FakePhone()
    private lateinit var broker: ConfirmationBroker
    private var n = 0

    private fun TestScope.router(): ToolRouter {
        val clock = { testScheduler.currentTime }
        broker = ConfirmationBroker(clock)
        return ToolRouter(phone, realGuard(), broker, Ledger(clock), backgroundScope)
    }

    private fun call(name: String, args: String = "{}") = ToolCall("id${n++}", name, Json.parseToJsonElement(args) as JsonObject)

    @Test fun newToolsAreDeclaredAndActuating() {
        val names = ToolDeclarations.array.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        val newOnes = listOf("press_key", "fill_form", "swipe", "drag", "double_tap", "long_press", "pinch", "scroll_until", "draw_path")
        newOnes.forEach { tool ->
            assertTrue("$tool declared", tool in names)
            assertTrue("$tool actuating", tool in ToolRouter.ACTUATING)
        }
    }

    @Test fun pressKeySendsKeys() = runTest {
        val r = router()
        assertEquals(ToolStatus.DONE, r.execute(call("press_key", """{"key":"enter"}""")).status)
        assertEquals(ToolStatus.DONE, r.execute(call("press_key", """{"key":"backspace"}""")).status)
        assertEquals(listOf("key enter", "key backspace"), phone.log)
    }

    @Test fun pressEnterInMessengerIsHeld() = runTest {
        val r = router()
        phone.pkg = "com.whatsapp"
        val held = r.execute(call("press_key", """{"key":"enter"}"""))
        assertEquals(ToolStatus.NEEDS_CONFIRMATION, held.status)
        assertTrue(phone.log.isEmpty())
    }

    @Test fun fillFormFillsWithoutSubmitting() = runTest {
        val r = router()
        phone.fields = mapOf("n7" to FakePhone.FakeField("n7"))
        val result = r.execute(call("fill_form", """{"fields":[{"field":"n7","value":"hi"}]}"""))
        assertEquals(ToolStatus.DONE, result.status)
        assertEquals("Filled 1 of 1 fields. Not submitted.", result.summary)
        assertEquals(listOf("fill n7=hi"), phone.log)
    }

    @Test fun fillFormSubmitsWhenAsked() = runTest {
        val r = router()
        phone.fields = mapOf("n7" to FakePhone.FakeField("n7"))
        phone.submitLabel = "Done"
        val result = r.execute(call("fill_form", """{"fields":[{"field":"n7","value":"hi"}],"submit":true}"""))
        assertEquals(ToolStatus.DONE, result.status)
        assertTrue(result.summary.contains("pressed \"Done\""))
        assertEquals(listOf("fill n7=hi", "tap Done"), phone.log)
    }

    @Test fun fillFormMissingFieldsFails() = runTest {
        val r = router()
        assertEquals(ToolStatus.FAILED, r.execute(call("fill_form", "{}")).status)
    }

    @Test fun fillFormOffScreenFieldIsReported() = runTest {
        val r = router()
        phone.fields = mapOf("n7" to FakePhone.FakeField("n7"))
        val result = r.execute(call("fill_form", """{"fields":[{"field":"n8","value":"hi"}]}"""))
        assertEquals(ToolStatus.FAILED, result.status)
        assertTrue(result.summary.contains("Filled 0 of 1 fields"))
        assertTrue(result.summary.contains("Not on the screen."))
    }

    @Test fun fillFormToggleField() = runTest {
        val r = router()
        phone.fields = mapOf("n7" to FakePhone.FakeField("n7", FieldKind.TOGGLE))
        val result = r.execute(call("fill_form", """{"fields":[{"field":"n7","value":"true"}]}"""))
        assertEquals(ToolStatus.DONE, result.status)
        assertEquals(listOf("fill n7=true"), phone.log)
    }

    @Test fun fillFormInventedPasswordIsBlocked() = runTest {
        val r = router()
        phone.fields = mapOf("Password" to FakePhone.FakeField("Password"))
        val result = r.execute(call("fill_form", """{"fields":[{"field":"Password","value":"hunter2"}]}"""))
        assertEquals(ToolStatus.FAILED, result.status)
        assertTrue(result.summary.contains("I can only type"))
        assertTrue(phone.log.isEmpty())
    }

    @Test fun fillFormUserSaidPasswordIsHeld() = runTest {
        val r = router()
        phone.fields = mapOf("Password" to FakePhone.FakeField("Password"))
        broker.noteUserTranscript("my password is hunter2")
        val result = r.execute(call("fill_form", """{"fields":[{"field":"Password","value":"hunter2"}]}"""))
        assertEquals(ToolStatus.FAILED, result.status)
        assertTrue(result.summary.contains("has to agree first"))
    }

    @Test fun swipeUsesDefaultDuration() = runTest {
        val r = router()
        r.execute(call("swipe", """{"from":"a","to":"b"}"""))
        assertEquals(listOf("swipe a>b 400"), phone.log)
    }

    @Test fun swipeUsesGivenDuration() = runTest {
        val r = router()
        r.execute(call("swipe", """{"from":"a","to":"b","duration_ms":900}"""))
        assertEquals(listOf("swipe a>b 900"), phone.log)
    }

    @Test fun dragUsesDefaultHold() = runTest {
        val r = router()
        r.execute(call("drag", """{"from":"a","to":"b"}"""))
        assertEquals(listOf("drag a>b 500"), phone.log)
    }

    @Test fun dragUsesGivenHold() = runTest {
        val r = router()
        r.execute(call("drag", """{"from":"a","to":"b","hold_ms":800}"""))
        assertEquals(listOf("drag a>b 800"), phone.log)
    }

    @Test fun doubleTapWorks() = runTest {
        val r = router()
        assertEquals(ToolStatus.DONE, r.execute(call("double_tap", """{"target":"a"}""")).status)
        assertEquals(listOf("double a"), phone.log)
    }

    @Test fun longPressDefaults() = runTest {
        val r = router()
        r.execute(call("long_press", """{"target":"a"}"""))
        assertEquals(listOf("long a 700"), phone.log)
    }

    @Test fun pinchWorks() = runTest {
        val r = router()
        r.execute(call("pinch", """{"direction":"in"}"""))
        assertEquals(listOf("pinch in"), phone.log)
    }

    @Test fun scrollAmounts() = runTest {
        val r = router()
        r.execute(call("scroll", """{"direction":"down","amount":"to_end"}"""))
        r.execute(call("scroll", """{"direction":"up"}"""))
        assertEquals(listOf("scroll down to_end", "scroll up page"), phone.log)
    }

    @Test fun scrollUntilDefaults() = runTest {
        val r = router()
        val result = r.execute(call("scroll_until", """{"text":"x"}"""))
        assertEquals(ToolStatus.DONE, result.status)
        assertEquals(listOf("until x down 10"), phone.log)
    }

    @Test fun scrollUntilNeedsText() = runTest {
        val r = router()
        assertEquals(ToolStatus.FAILED, r.execute(call("scroll_until", "{}")).status)
    }

    @Test fun drawPathSendsOneStroke() = runTest {
        val r = router()
        assertEquals(ToolStatus.DONE, r.execute(call("draw_path", """{"points":"100,200;150,250;200,200"}""")).status)
        assertEquals(listOf("draw 3pts 1000"), phone.log)
    }

    @Test fun drawPathUsesGivenDuration() = runTest {
        val r = router()
        r.execute(call("draw_path", """{"points":"0,0;10,10","duration_ms":500}"""))
        assertEquals(listOf("draw 2pts 500"), phone.log)
    }

    @Test fun drawPathRejectsMalformedPoints() = runTest {
        val r = router()
        assertEquals(ToolStatus.FAILED, r.execute(call("draw_path", """{"points":"100,200"}""")).status)
        assertEquals(ToolStatus.FAILED, r.execute(call("draw_path", """{"points":"a,b;c,d"}""")).status)
        assertEquals(ToolStatus.FAILED, r.execute(call("draw_path", "{}")).status)
        assertTrue(phone.log.isEmpty())
    }

    @Test fun drawPathOnSecureScreenIsBlocked() = runTest {
        val r = router()
        phone.secure = true
        val result = r.execute(call("draw_path", """{"points":"100,200;150,250"}"""))
        assertEquals(ToolStatus.BLOCKED, result.status)
        assertTrue(phone.log.isEmpty())
    }
}
