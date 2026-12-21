package com.maxos.app.coworkers

import com.maxos.app.agent.ConfirmationBroker
import com.maxos.app.agent.FakePhone
import com.maxos.app.agent.Ledger
import com.maxos.app.agent.ToolCall
import com.maxos.app.agent.ToolRouter
import com.maxos.app.agent.ToolStatus
import com.maxos.app.agent.realGuard
import com.maxos.app.agent.str
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OperatorTest {
    private val phone = FakePhone()
    private val updates = ArrayList<String>()
    private lateinit var broker: ConfirmationBroker
    private lateinit var router: ToolRouter

    private fun TestScope.operator(thinkMs: Long = 0, vararg replies: String): Operator {
        val clock = { testScheduler.currentTime }
        val queue = ArrayDeque(replies.toList())
        broker = ConfirmationBroker(clock)
        val op = Operator({ _, _ ->
            delay(thinkMs)
            queue.removeFirstOrNull() ?: replies.last()
        }, backgroundScope, { updates += it })
        router = ToolRouter(phone, realGuard(), broker, Ledger(clock), backgroundScope, tasks = op)
        op.router = router
        return op
    }

    private val done = """{"action":"done","evidence":{"label":"row 0"}}"""

    @Test fun discardsStaleTapWhenAnotherJobChangesApps() = runTest {
        val op = operator(100, """{"action":"open_app","name":"YouTube"}""", """{"action":"tap","target":"n2"}""", done)
        val first = async { op.run("open video app") }
        val second = async { op.run("select a row") }
        runCurrent()
        val original = phone.screen
        phone.screen = {
            if (phone.log.isNotEmpty()) phone.pkg = "com.google.android.youtube"
            original()
        }
        first.await()
        second.await()
        assertEquals(listOf("open YouTube"), phone.log)
    }

    @Test fun aModelSummaryOrEditableDraftCannotProveSuccess() = runTest {
        val modelClaim = """{"action":"done","summary":"Message sent."}"""
        assertEquals(ToolStatus.FAILED, operator(0, modelClaim).run("send").status)
        phone.screen = { ScreenFormatter.format(UiNode(packageName = "com.example", editable = true, text = "row 0", right = 10, bottom = 10)) }
        assertEquals("unverified_goal", operator(0, done).run("send").data!!.str("reason"))
    }

    @Test fun plannedChecksCannotBeReplacedByTheModel() = runTest {
        operator(0, done)
        val args = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"goal":"Enable Wi-Fi","checks":[{"label":"row 0"},{"label":"Wi-Fi","checked":true}]}"""
        ) as kotlinx.serialization.json.JsonObject
        val result = router.execute(ToolCall("task", "run_task", args))
        assertEquals("unverified_goal", result.data!!.str("reason"))
        assertTrue(phone.log.isEmpty())
    }

    @Test fun restartNeedsApprovalAndOnlyRestoresProgress() = runTest {
        val clock = { testScheduler.currentTime }
        val saved = com.maxos.app.storage.SavedTask("t4", "old private objective", 9, 25, revision = 2, verified = 3)
        val prompts = mutableListOf<String>()
        val op = Operator({ prompt, _ ->
            prompts += prompt
            done
        }, backgroundScope, {}, paused = listOf(saved))
        broker = ConfirmationBroker(clock)
        router = ToolRouter(phone, realGuard(), broker, Ledger(clock), backgroundScope, tasks = op)
        op.router = router
        val held = router.execute(
            ToolCall(
                "resume",
                "run_task",
                buildJsonObject {
                    put("goal", "Find row 0")
                    put("replace_task_id", "t4")
                }
            )
        )
        assertEquals(ToolStatus.NEEDS_CONFIRMATION, held.status)
        assertTrue(prompts.isEmpty())
        broker.noteUserTranscript("yes")
        val resumed = router.execute(ToolCall("approve", "confirm_action", held.data!!))
        assertEquals(ToolStatus.IN_PROGRESS, resumed.status)
        runCurrent()
        assertTrue(prompts.single().contains("STEP 10 of 25"))
        assertFalse(prompts.single().contains(saved.goal))
        assertEquals(ToolStatus.DONE, op.status("t4").status)
    }

    @Test fun quickTaskReturnsInline() = runTest {
        val r = operator(0, """{"action":"open_app","name":"YouTube"}""", """{"action":"go","action_name":"back"}""", done).run("x")
        assertEquals(ToolStatus.DONE, r.status)
        assertEquals(listOf("open YouTube", "go back"), phone.log)
        assertTrue(updates.isEmpty())
    }

    @Test fun longTaskReportsLaterAndBlocksDirectActions() = runTest {
        val op = operator(5_000, *Array(8) { """{"action":"tap","target":"b$it"}""" }, done)
        assertEquals(ToolStatus.IN_PROGRESS, op.run("x").status)
        val direct = router.execute(ToolCall("1", "tap", buildJsonObject { put("target", "z") }))
        assertEquals(ToolStatus.BLOCKED, direct.status)
        advanceTimeBy(60_000)
        assertEquals(8, phone.log.size)
        assertTrue(updates.single().contains("t1 done: Verified on screen: row 0."))
        assertFalse(op.running)
    }

    @Test fun stopHaltsAtOnce() = runTest {
        val op = operator(5_000, """{"action":"tap","target":"a"}""")
        op.run("x")
        val before = phone.log.size
        op.stop(null)
        assertFalse(op.running)
        advanceTimeBy(60_000)
        assertEquals(before, phone.log.size)
        assertEquals(ToolStatus.CANCELLED, op.status("t1").status)
    }

    @Test fun correctionRevokesTheOldQuestionAndKeepsTheBudget() = runTest {
        phone.pkg = "com.whatsapp"
        val op = operator(0, """{"action":"tap","target":"Send"}""", """{"action":"ask_user","question":"Which Ana?"}""", done)
        op.run("message Kim")
        val id = Regex("confirmation_id=(\\w+)").find(updates.single())!!.groupValues[1]
        val revised = op.run("message Ana", replaceId = "t1")
        assertEquals("t1", revised.data!!.str("task_id"))
        assertEquals("2", revised.data!!.str("revision"))
        assertEquals("23", revised.data!!.str("remaining_steps"))
        broker.noteUserTranscript("yes")
        val old = router.execute(ToolCall("approve", "confirm_action", buildJsonObject { put("confirmation_id", id) }))
        assertEquals(ToolStatus.BLOCKED, old.status)
        assertTrue(phone.log.isEmpty())
        op.stop(null)
    }

    @Test fun pausesForConfirmationThenContinues() = runTest {
        phone.pkg = "com.whatsapp"
        val op = operator(0, """{"action":"tap","target":"Send"}""", done)
        op.run("text Kim")
        assertTrue(phone.log.isEmpty())
        val id = Regex("confirmation_id=(\\w+)").find(updates.single())!!.groupValues[1]
        broker.noteUserTranscript("sige")
        router.execute(
            ToolCall(
                "1",
                "confirm_action",
                buildJsonObject {
                    put("confirmation_id", id)
                    put("user_words", "sige")
                }
            )
        )
        runCurrent()
        assertEquals(listOf("tap Send"), phone.log)
        assertTrue(updates.last().contains("done"))
    }

    @Test fun unansweredConfirmationCancelsTheTask() = runTest {
        phone.pkg = "com.whatsapp"
        val op = operator(0, """{"action":"tap","target":"Send"}""", done)
        op.run("text Kim")
        advanceTimeBy(40_000)
        assertFalse(op.running)
        assertTrue(phone.log.isEmpty())
    }

    @Test fun asksTheUserAndUsesTheAnswer() = runTest {
        val op = operator(0, """{"action":"ask_user","question":"Which Kim?"}""", done)
        op.run("text Kim")
        assertTrue(updates.single().contains("Which Kim?"))
        assertEquals(ToolStatus.IN_PROGRESS, op.run("answer for t1: Kim Cruz").status)
        runCurrent()
        assertFalse(op.running)
    }

    @Test fun detectsLoopsAndBadReplies() = runTest {
        phone.screen = { ScreenRead("APP com.example", emptyMap(), 1, false, "com.example") }
        assertEquals(ToolStatus.FAILED, operator(0, """{"action":"tap","target":"a"}""").run("x").status)
        assertEquals(3, phone.log.size)
        assertEquals(ToolStatus.FAILED, operator(0, "not json").run("x").status)
    }

    @Test fun stopsAtProtectedScreens() = runTest {
        phone.screen = { ScreenRead.SECURE }
        assertEquals(ToolStatus.FAILED, operator(0, done).run("x").status)
    }

    @Test fun swarmRunsTasksInParallelUpToTheCap() = runTest {
        val op = operator(60_000, done)
        val ids = ArrayList<String>()
        repeat(Operator.MAX_PARALLEL) {
            val started = async { op.run("job $it") }
            advanceTimeBy(9_000)
            val r = started.await()
            assertEquals(ToolStatus.IN_PROGRESS, r.status)
            ids += r.data!!.str("task_id")!!
        }
        assertEquals(listOf("t1", "t2", "t3"), ids)
        assertTrue(op.running)
        assertEquals(ToolStatus.BLOCKED, op.run("one too many").status)
        assertEquals(ToolStatus.DONE, op.stop(null).status)
        assertFalse(op.running)
    }
}
