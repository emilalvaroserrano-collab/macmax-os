package com.maxos.app.storage

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationStoreTest {
    private var disk: String? = null
    private var now = ZonedDateTime.of(2026, 12, 20, 9, 0, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()

    private fun store() = ConversationStore({ disk }, { disk = it }, { now })

    @Test
    fun survivesARestart() {
        store().append(user = true, "Order a rice cooker on Shopee")
        store().append(user = false, "Sige, hahanapin ko na")
        val afterRestart = store()
        assertEquals(2, afterRestart.turns().size)
        assertEquals("Order a rice cooker on Shopee", afterRestart.turns().first().text)
        assertTrue(disk!!.startsWith("{"))
    }

    @Test
    fun keepsOnlyFortyTurnsAndReturnsTheOlderOnes() {
        val s = store()
        val overflow = ArrayList<StoredTurn>()
        repeat(45) { overflow += s.append(user = true, "turn $it") }
        assertEquals(40, store().turns().size)
        assertEquals("turn 5", store().turns().first().text)
        assertEquals(5, overflow.size)
        assertEquals("turn 0", overflow.first().text)
    }

    @Test
    fun secretsAreNeverStored() {
        val s = store()
        s.append(user = true, "my password is hunter2")
        s.append(user = true, "card 4111 1111 1111 1111")
        assertEquals(0, s.turns().size)
    }

    @Test
    fun privateScreensAreNeverStored() {
        val s = store()
        s.append(user = true, "balance is 5", private = true)
        assertEquals(0, s.turns().size)
    }

    @Test
    fun nothingIsDeletedByTimeUnlessTheUserSetsIt() {
        val s = store()
        s.append(user = true, "hello")
        now += 400L * 24 * 60 * 60 * 1000
        s.applyAutoClear(0)
        assertEquals(1, store().turns().size)
        s.applyAutoClear(30)
        assertEquals(0, store().turns().size)
    }

    @Test
    fun greetsAfterHalfAnHourOrOnANewDay() {
        val s = store()
        assertTrue(s.shouldGreet())
        s.append(user = true, "hello")
        assertFalse(store().shouldGreet())
        now += ConversationStore.GREET_AFTER_MS + 1
        assertTrue(store().shouldGreet())
    }

    @Test
    fun resumeBlockContinuesWithoutGreetingAndListsPausedTasks() {
        val s = store()
        repeat(12) { s.append(user = it % 2 == 0, "turn $it") }
        s.setSummary("The user is ordering a rice cooker.")
        s.setActivity(SavedActivity(tasks = listOf(SavedTask("t2", "order rice cooker", 6, 25)), pending = listOf("Send the order?")))
        val block = store().resumeBlock()!!
        assertTrue(block.startsWith("Conversation so far (continuing, do not greet again):"))
        assertTrue(block.contains("Summary: The user is ordering a rice cooker."))
        assertTrue(block.contains("t2"))
        assertTrue(block.contains("expired"))
        // Only the last ten turns.
        assertFalse(block.contains("User: turn 0"))
        assertTrue(block.contains("turn 11"))
    }

    @Test
    fun forgetRemovesEverything() {
        val s = store()
        s.append(user = true, "hello")
        s.setSummary("said hello")
        s.saveHandle("abc")
        s.clear()
        assertEquals(0, store().turns().size)
        assertEquals("", store().summary())
        assertNull(store().handle())
        assertNull(store().resumeBlock())
        assertEquals("", disk)
    }

    @Test
    fun summaryAccumulatesEvictionsAcrossRestartsAndKeepsConcurrentTurns() {
        repeat(44) { store().append(true, "turn $it") }
        assertTrue(store().summaryBatch().isEmpty())
        store().append(false, "turn 44")
        val s = store()
        val batch = s.summaryBatch()
        assertEquals(5, batch.size)
        s.append(false, "another")
        s.finishSummary(batch, listOf("Buying rice", "password hunter", "type secret phrase"))
        assertEquals("Buying rice\nTyped into a field.", store().summary())
        repeat(4) { s.append(true, "next $it") }
        assertEquals("turn 5", store().summaryBatch().first().text)
    }

    @Test
    fun lateCallbacksCannotResurrectClearedHistory() {
        val s = store()
        s.setActivity(SavedActivity(tasks = listOf(SavedTask("t1", "password hunter", 2, 10)), pending = listOf("Send private message?")))
        assertFalse(disk!!.contains("hunter"))
        assertFalse(disk!!.contains("private message"))
        s.clear()
        s.saveHandle("late")
        s.setSummary("late")
        s.append(false, "late")
        s.setActivity(SavedActivity(browser = "late"))
        assertNull(s.resumeBlock())
        assertNull(s.handle())
        assertEquals("", disk)
    }

    @Test
    fun handleIsValidOnlyForItsLifetime() {
        val s = store()
        s.saveHandle("h1")
        assertEquals("h1", store().handleValid())
        now += ConversationStore.HANDLE_VALID_MS + 1
        assertNull(store().handleValid())
    }
}
