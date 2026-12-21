package com.maxos.app.storage

import com.maxos.app.agent.ToolResult
import com.maxos.app.agent.ToolStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EffectJournalTest {
    private var pending = false
    private fun open() = EffectJournal(pending) {
        pending = it
        true
    }

    @Test fun restartDoesNotReplayAnInterruptedEffect() = runTest {
        var calls = 0
        val original = open()
        try {
            original.run {
                assertTrue(pending)
                calls++
                throw CancellationException()
            }
        } catch (_: CancellationException) {
            assertTrue(original.needsReview.value)
        }
        val restarted = open()
        val blocked = restarted.run {
            calls++
            ToolResult.done("unexpected")
        }
        assertEquals(ToolStatus.BLOCKED, blocked.status)
        restarted.reviewed()
        assertEquals(1, calls)
        assertFalse(open().needsReview.value)
    }

    @Test fun failedCommitPreventsAnyDispatch() = runTest {
        val journal = EffectJournal(false) { false }
        assertEquals(ToolStatus.BLOCKED, journal.run { error("should never run") }.status)
    }

    @Test fun successfulAndAmbiguousOutcomesPersistDifferently() = runTest {
        open().run { ToolResult.done("receipt") }
        assertFalse(open().needsReview.value)
        open().run { ToolResult.failed("timeout") }
        assertTrue(open().needsReview.value)
    }
}
