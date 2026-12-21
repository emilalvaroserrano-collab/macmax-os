package com.maxos.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityStateTest {
    @Test
    fun nowLineShowsPlaceAndRunningTask() {
        val t = ActivityTracker { 100L }
        t.location("Shopee", "search results")
        t.task(TaskRecord("t2", "order a rice cooker", 6, 25))
        assertEquals("Shopee › search results · task t2 step 6/25", t.now())
    }

    @Test
    fun nowLineIsCappedAt150() {
        val t = ActivityTracker { 0L }
        t.location("A".repeat(200), "B".repeat(200))
        assertEquals(150, t.now().length)
    }

    @Test
    fun keepsOnlyTheLastFiveActions() {
        val t = ActivityTracker { 0L }
        repeat(9) { t.action("tap", "action $it", ok = true) }
        assertEquals(listOf("action 5", "action 6", "action 7", "action 8"), t.state.value.actions.takeLast(4).map { it.summary })
        assertEquals(5, t.state.value.actions.size)
    }

    @Test
    fun finishedTasksLeaveTheRunningList() {
        val t = ActivityTracker { 0L }
        t.task(TaskRecord("t1", "one", 1, 25))
        t.task(TaskRecord("t2", "two", 3, 25))
        t.taskDone("t1", "done")
        assertEquals(listOf("t2"), t.state.value.tasks.map { it.id })
    }

    @Test
    fun jsonStaysUnderTheBudget() {
        val t = ActivityTracker { 0L }
        t.location("com.shopee.ph", "S".repeat(200))
        repeat(3) { t.task(TaskRecord("t$it", "G".repeat(200), 25, 25, "L".repeat(200))) }
        repeat(8) { t.action("tap", "summary ".repeat(40), ok = it % 2 == 0) }
        t.studio("drawing a house")
        t.browser("youtube.com")
        t.pending(listOf(PendingNote("c1", "Q".repeat(200), 0)))
        val json = t.state.value.toJson().toString()
        assertTrue("was ${json.length}", json.length < 1_500)
    }

    @Test
    fun privateScreenIsRemembered() {
        val t = ActivityTracker { 0L }
        t.privateScreen(true)
        assertTrue(t.state.value.privateScreen)
        t.location("com.example")
        assertFalse(t.state.value.privateScreen)
    }
}
