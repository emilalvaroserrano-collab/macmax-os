package com.maxos.app.agent

import com.maxos.app.coworkers.ScreenFormatter
import com.maxos.app.coworkers.UiNode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DoStepsTest {
    private val phone = FakePhone()
    private lateinit var broker: ConfirmationBroker
    private var n = 0

    private fun TestScope.router(): ToolRouter {
        val clock = { testScheduler.currentTime }
        broker = ConfirmationBroker(clock)
        return ToolRouter(phone, realGuard(), broker, Ledger(clock), backgroundScope, clock = clock)
    }

    private fun call(name: String, args: String) = ToolCall("id${n++}", name, Json.parseToJsonElement(args) as JsonObject)

    @Test
    fun runsSeveralStepsInOneCall() = runTest {
        val r = router()
        val res = r.execute(
            call(
                "do_steps",
                """{"steps":[{"tool":"tap","args":{"target":"a"}},{"tool":"type_text","args":{"text":"hi"}},{"tool":"go","args":{"action":"back"}}]}"""
            )
        )
        assertEquals(ToolStatus.DONE, res.status)
        assertEquals(listOf("tap a", "type hi", "go back"), phone.log)
        assertEquals(3, res.data!!.getValue("steps").jsonArray.size)
        assertTrue(res.now!!.isNotEmpty())
    }

    @Test
    fun aHoldStopsTheBatchAndListsWhatIsLeft() = runTest {
        val r = router()
        phone.labelFor = { if (it == "b") "Delete" else it }
        val res = r.execute(
            call(
                "do_steps",
                """{"steps":[{"tool":"tap","args":{"target":"a"}},{"tool":"tap","args":{"target":"b"}},{"tool":"tap","args":{"target":"c"}}]}"""
            )
        )
        assertEquals(ToolStatus.NEEDS_CONFIRMATION, res.status)
        assertEquals(listOf("tap a"), phone.log)
        val remaining = res.data!!.getValue("remaining").jsonArray
        assertEquals(1, remaining.size)
        assertEquals("c", remaining[0].jsonObject.getValue("args").jsonObject.getValue("target").jsonPrimitive.content)
        val id = res.data!!.getValue("confirmation_id").jsonPrimitive.content
        broker.noteUserTranscript("yes")
        assertEquals(ToolStatus.DONE, r.execute(call("confirm_action", """{"confirmation_id":"$id","user_words":"yes"}""")).status)
        assertEquals(listOf("tap a", "tap b"), phone.log)
    }

    @Test
    fun aFailureStopsTheBatch() = runTest {
        val r = router()
        phone.fields = mapOf("x" to FakePhone.FakeField("x"))
        val res = r.execute(
            call(
                "do_steps",
                """{"steps":[{"tool":"tap","args":{"target":"a"}},{"tool":"scroll_until","args":{"text":"nope"}},{"tool":"tap","args":{"target":"c"}}]}"""
            )
        )
        assertEquals(ToolStatus.FAILED, res.status)
        assertEquals(listOf("tap a"), phone.log)
        assertTrue(res.summary.contains("Stopped at step 2"))
    }

    @Test
    fun stopOnFailFalseKeepsGoingAndStillReportsTheFailure() = runTest {
        val r = router()
        phone.fields = mapOf("x" to FakePhone.FakeField("x"))
        val res = r.execute(
            call(
                "do_steps",
                """{"stop_on_fail":false,"steps":[{"tool":"scroll_until","args":{"text":"nope"}},{"tool":"tap","args":{"target":"c"}}]}"""
            )
        )
        assertEquals(ToolStatus.FAILED, res.status)
        assertTrue(phone.log.any { it == "tap c" })
        assertEquals(2, res.data!!.getValue("steps").jsonArray.size)
    }

    @Test
    fun aStaleIdIsReResolvedByItsLabel() = runTest {
        val r = router()
        phone.screen = {
            if (phone.log.isEmpty()) {
                ScreenFormatter.format(UiNode(packageName = "com.example", right = 10, bottom = 10, children = listOf(UiNode(text = "Search", clickable = true, right = 5, bottom = 5))))
            } else {
                ScreenFormatter.format(
                    UiNode(
                        packageName = "com.example",
                        right = 10,
                        bottom = 10,
                        children = listOf(
                            UiNode(text = "Back", clickable = true, right = 5, bottom = 5),
                            UiNode(text = "Search", clickable = true, right = 5, bottom = 5),
                            UiNode(text = "row ${phone.log.size}", right = 4, bottom = 4)
                        )
                    )
                )
            }
        }
        val res = r.execute(call("do_steps", """{"steps":[{"tool":"tap","args":{"target":"n1"}},{"tool":"tap","args":{"target":"n1"}}]}"""))
        assertEquals(ToolStatus.DONE, res.status)
        assertEquals(listOf("tap n1", "tap Search"), phone.log)
    }

    @Test
    fun cancellingMidTypingReportsTheFieldText() = runTest {
        val r = router()
        phone.slowMs = 1_000
        phone.screen = {
            ScreenFormatter.format(
                UiNode(
                    packageName = "com.example",
                    right = 10,
                    bottom = 10,
                    children = listOf(UiNode(text = "hello", editable = true, focused = true, right = 5, bottom = 5))
                )
            )
        }
        val c = call("do_steps", """{"steps":[{"tool":"type_text","args":{"text":"hello"}}]}""")
        val result = async { r.execute(c) }
        runCurrent()
        r.cancel(listOf(c.id))
        val res = result.await()
        assertEquals(ToolStatus.CANCELLED, res.status)
        assertTrue(res.summary.contains("hello"))
    }

    @Test
    fun expectMustAppearOrItIsAFailure() = runTest {
        val r = router()
        phone.screen = {
            ScreenFormatter.format(UiNode(packageName = "com.example", text = if (phone.log.isEmpty()) "Home" else "Search results", right = 10, bottom = 10))
        }
        assertEquals(ToolStatus.DONE, r.execute(call("tap", """{"target":"n1","expect":"Search results"}""")).status)
        phone.screen = { ScreenFormatter.format(UiNode(packageName = "com.example", text = "Home", right = 10, bottom = 10)) }
        r.execute(call("read_screen", "{}"))
        val bad = r.execute(call("tap", """{"target":"n1","expect":"Search results"}"""))
        assertEquals(ToolStatus.FAILED, bad.status)
        assertTrue(bad.summary.contains("didn't appear"))
    }

    @Test
    fun delayedTransitionIsObservedWithoutRepeatingTheTap() = runTest {
        val r = router()
        phone.screen = {
            val label = if (testScheduler.currentTime >= 300) "Results" else "Search"
            ScreenFormatter.format(UiNode(packageName = "com.example", text = label, right = 10, bottom = 10))
        }
        assertEquals(ToolStatus.DONE, r.execute(call("tap", """{"target":"Search"}""")).status)
        assertEquals(listOf("tap Search"), phone.log)
    }

    @Test
    fun aTapThatChangesNothingIsReportedAsFailed() = runTest {
        val r = router()
        phone.screen = { ScreenFormatter.format(UiNode(packageName = "com.example", text = "Same", right = 10, bottom = 10)) }
        val res = r.execute(call("tap", """{"target":"n1"}"""))
        assertEquals(ToolStatus.FAILED, res.status)
        assertTrue(res.summary.contains("nothing changed"))
    }

    @Test
    fun malformedOrNestedBatchIsRejectedBeforeAnyAction() = runTest {
        val r = router()
        for (step in listOf("null", """{"tool":"do_steps","args":{}}""", """{"tool":"tap","args":"bad"}""")) {
            assertEquals(ToolStatus.FAILED, r.execute(call("do_steps", """{"steps":[{"tool":"tap","args":{"target":"a"}},$step]}""")).status)
        }
        assertTrue(phone.log.isEmpty())
    }

    @Test
    fun missingWaitTargetStopsFutureSteps() = runTest {
        val res = router().execute(call("do_steps", """{"steps":[{"tool":"wait_for","args":{"text":"not present"}},{"tool":"tap","args":{"target":"a"}}]}"""))
        assertEquals(ToolStatus.FAILED, res.status)
        assertTrue(phone.log.none { it.startsWith("tap") })
    }

    @Test
    fun maxEightSteps() = runTest {
        val r = router()
        val steps = (1..9).joinToString(",") { """{"tool":"tap","args":{"target":"a$it"}}""" }
        assertEquals(ToolStatus.FAILED, r.execute(call("do_steps", """{"steps":[$steps]}""")).status)
        assertTrue(phone.log.isEmpty())
    }
}
