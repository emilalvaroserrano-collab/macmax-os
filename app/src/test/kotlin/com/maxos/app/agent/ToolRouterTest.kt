package com.maxos.app.agent

import com.maxos.app.storage.ControlMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ToolRouterTest {
    private val phone = FakePhone()
    private lateinit var broker: ConfirmationBroker
    private var n = 0
    private val resolved = ArrayList<String>()

    private fun TestScope.router(mode: () -> ControlMode = { ControlMode.APPROVAL }): ToolRouter {
        val clock = { testScheduler.currentTime }
        broker = ConfirmationBroker(clock)
        return ToolRouter(phone, realGuard(), broker, Ledger(clock), backgroundScope, onResolved = { resolved += it }, controlMode = mode)
    }

    private fun call(name: String, args: String = "{}") = ToolCall("id${n++}", name, Json.parseToJsonElement(args) as JsonObject)

    @Test fun annotationIsVisualOnlyAndRejectsSecrets() = runTest {
        val clock = { testScheduler.currentTime }
        val shown = mutableListOf<String>()
        val r = ToolRouter(phone, realGuard(), ConfirmationBroker(clock), Ledger(clock), backgroundScope, annotate = { id, text ->
            shown += "$id $text"
            ToolResult.done("Shown")
        })
        assertEquals(ToolStatus.DONE, r.execute(call("annotate", """{"target":"n2","hint":"Open this"}""")).status)
        assertEquals(ToolStatus.BLOCKED, r.execute(call("annotate", """{"target":"n2","hint":"OTP 123456"}""")).status)
        assertEquals(listOf("n2 Open this"), shown)
        assertTrue(phone.log.isEmpty())
    }

    @Test fun slowPaceCanBeInterruptedBeforeFirstTap() = runTest {
        val clock = { testScheduler.currentTime }
        val r = ToolRouter(phone, realGuard(), ConfirmationBroker(clock), Ledger(clock), backgroundScope, actionDelay = { 900L })
        val result = async { r.execute(call("tap", """{"target":"n2"}""")) }
        advanceTimeBy(400)
        r.cancelAll()
        assertEquals(ToolStatus.CANCELLED, result.await().status)
        assertTrue(phone.log.isEmpty())
    }

    @Test fun declarationsMatchRouter() {
        val names = ToolDeclarations.array.map { it.jsonObject.getValue("name").jsonPrimitive.content }
        assertEquals(ToolRouter.ALL, names.toSet())
        // Gemini caps function declarations at 128 per request.
        assertTrue(names.size <= 128)
    }

    @Test fun heldSendRunsOnlyAfterTheUserSaysYes() = runTest {
        val r = router()
        phone.pkg = "com.whatsapp"
        phone.label = "Send"
        val held = r.execute(call("tap", """{"target":"n5"}"""))
        assertEquals(ToolStatus.NEEDS_CONFIRMATION, held.status)
        val id = held.data!!.str("confirmation_id")
        val confirm = """{"confirmation_id":"$id","user_words":"yes"}"""
        assertEquals(ToolStatus.BLOCKED, r.execute(call("confirm_action", confirm)).status)
        assertTrue(phone.log.isEmpty())
        broker.noteUserTranscript("oo sige")
        assertEquals(ToolStatus.DONE, r.execute(call("confirm_action", confirm)).status)
        assertEquals(listOf("tap n5"), phone.log)
    }

    @Test fun approvedActionIsDroppedIfTheTargetChanged() = runTest {
        val r = router()
        phone.pkg = "com.whatsapp"
        phone.label = "Send"
        val id = r.execute(call("tap", """{"target":"n5"}""")).data!!.str("confirmation_id")
        broker.noteUserTranscript("yes")
        phone.label = "Send to everyone"
        assertEquals(ToolStatus.BLOCKED, r.execute(call("confirm_action", """{"confirmation_id":"$id","user_words":"yes"}""")).status)
        assertTrue(phone.log.isEmpty())
    }

    @Test fun sameSendButtonInAnotherConversationCannotReuseApproval() = runTest {
        val r = router()
        phone.pkg = "com.whatsapp"
        phone.label = "Send"
        var recipient = "Kim"
        val original = phone.screen
        phone.screen = { original().copy(text = recipient) }
        val held = r.execute(call("tap", """{"target":"n5"}"""))
        val id = held.data!!.str("confirmation_id")
        recipient = "Ana"
        broker.noteUserTranscript("yes")
        val result = r.execute(call("confirm_action", """{"confirmation_id":"$id"}"""))
        assertEquals(ToolStatus.BLOCKED, result.status)
        assertTrue(phone.log.isEmpty())
    }

    @Test fun staleCoordinatesAfterRotationAreRejected() = runTest {
        val r = router()
        var rotation = 0
        val original = phone.screen
        phone.screen = { original().copy(window = com.maxos.app.coworkers.WindowContext(5, 0, rotation, 500, 500)) }
        r.execute(call("read_screen"))
        rotation = 2
        val result = r.execute(call("tap_xy", """{"x":3,"y":2}"""))
        assertEquals("stale_screen", result.data!!.str("reason"))
        assertTrue(phone.log.isEmpty())
    }

    @Test fun nothingElseRunsWhileAQuestionIsOpen() = runTest {
        val r = router()
        phone.label = "Pay now"
        r.execute(call("tap_xy", """{"x":1,"y":2}"""))
        phone.label = "Approve"
        assertEquals(ToolStatus.BLOCKED, r.execute(call("tap_xy", """{"x":3,"y":4}""")).status)
        assertTrue(phone.log.isEmpty())
    }

    @Test fun actionsRunOneAtATime() = runTest {
        val r = router()
        phone.slowMs = 100
        listOf("a", "b", "c").map { async { r.execute(call("tap", """{"target":"$it"}""")) } }.forEach { it.await() }
        assertEquals(1, phone.maxActive)
        assertEquals(3, phone.log.size)
    }

    @Test fun cancelledCallNeverReportsSuccess() = runTest {
        val r = router()
        phone.slowMs = 1_000
        val c = call("tap", """{"target":"a"}""")
        val result = async { r.execute(c) }
        runCurrent()
        r.cancel(listOf(c.id))
        assertEquals(ToolStatus.CANCELLED, result.await().status)
        assertTrue(phone.log.isEmpty())
    }

    @Test fun hungCallTimesOut() = runTest {
        val r = router()
        phone.slowMs = 60_000
        assertEquals(ToolStatus.FAILED, r.execute(call("go", """{"action":"back"}""")).status)
        assertEquals(15_000, currentTime)
    }

    @Test fun badCallsFailCleanly() = runTest {
        val r = router()
        assertEquals(ToolStatus.FAILED, r.execute(call("tap")).status)
        assertEquals(ToolStatus.FAILED, r.execute(call("nope")).status)
    }

    @Test
    fun unansweredQuestionClosesItself() = runTest {
        val r = router()
        phone.label = "Delete"
        val id = r.execute(call("tap", """{"target":"n1"}""")).data!!.str("confirmation_id")
        advanceTimeBy(32_000)
        assertEquals(listOf(id), resolved)
        phone.label = "OK"
        assertEquals(ToolStatus.DONE, r.execute(call("tap", """{"target":"n1"}""")).status)
    }

    @Test
    fun taskModeKeepsHoldsAndHardBlocks() = runTest {
        val r = router()
        phone.pkg = "com.whatsapp"
        phone.label = "Send"
        val held = r.execute(call("tap", """{"target":"n5"}"""))
        assertEquals(ToolStatus.NEEDS_CONFIRMATION, held.status)
        r.declined(held.data!!.str("confirmation_id")!!)
        phone.pkg = "com.maxos.app"
        assertEquals(ToolStatus.BLOCKED, r.execute(call("tap", """{"target":"n1"}""")).status)
        phone.pkg = "com.google.android.permissioncontroller"
        phone.label = "Allow"
        assertEquals(ToolStatus.BLOCKED, r.execute(call("tap", """{"target":"n1"}""")).status)
        phone.pkg = "com.example"
        phone.password = true
        assertEquals(ToolStatus.BLOCKED, r.execute(call("type_text", """{"text":"made-up"}""")).status)
        assertTrue(phone.log.isEmpty())
    }

    @Test
    fun switchingModeAppliesToTheNextAction() = runTest {
        var mode = ControlMode.GUIDE
        val r = router { mode }
        assertEquals(ToolStatus.DONE, r.execute(call("read_screen")).status)
        for (name in ToolRouter.ACTUATING + ToolRouter.SKILLS + setOf("run_task", "confirm_action", "look_at_screen")) {
            assertEquals(name, ToolStatus.BLOCKED, r.execute(call(name)).status)
        }
        mode = ControlMode.DIRECT
        assertEquals(ToolStatus.BLOCKED, r.execute(call("do_steps")).status)
        assertEquals(ToolStatus.BLOCKED, r.execute(call("run_task")).status)
        phone.label = "Delete"
        assertEquals(ToolStatus.NEEDS_CONFIRMATION, r.execute(call("tap", """{"target":"n1"}""")).status)
        assertTrue(phone.log.isEmpty())
    }

    @Test
    fun remembersAndForgetsButRefusesSecrets() = runTest {
        val disk = HashMap<String, String?>()
        val memory = com.maxos.app.storage.MemoryStore(disk::get, disk::set)
        val clock = { testScheduler.currentTime }
        val broker = ConfirmationBroker(clock)
        val r = ToolRouter(phone, realGuard(), broker, Ledger(clock), backgroundScope, memory = memory)
        val note = call("remember_note", """{"text":"Sister is  Ana"}""")
        assertEquals("not asked for", ToolStatus.BLOCKED, r.execute(note).status)
        broker.noteUserTranscript("Max, remember that my sister is Ana")
        phone.pkg = "com.bdo.bank"
        assertEquals("private screen", ToolStatus.BLOCKED, r.execute(note).status)
        phone.pkg = "com.example"
        assertEquals("Saved as [1].", r.execute(note).summary)
        assertEquals(ToolStatus.BLOCKED, r.execute(call("remember_note", """{"text":"PIN is 1234"}""")).status)
        assertEquals(ToolStatus.DONE, r.execute(call("forget", """{"id":1}""")).status)
        assertTrue(memory.facts.isEmpty())
        memory.enabled = false
        assertEquals(ToolStatus.FAILED, r.execute(call("remember_note", """{"text":"Likes tea"}""")).status)
    }
}
