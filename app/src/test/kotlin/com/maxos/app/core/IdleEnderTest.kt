package com.maxos.app.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IdleEnderTest {
    private var now = 0L
    private val idle = IdleEnder(clock = { now }, timeoutMs = 120_000)

    @Test fun idleAfterTimeout() {
        now = 119_999
        assertFalse(idle.isIdle())
        now = 120_000
        assertTrue(idle.isIdle())
    }

    @Test fun activityResetsTimer() {
        now = 100_000
        idle.noteActivity()
        now = 200_000
        assertFalse(idle.isIdle())
    }

    @Test fun runningTaskPreventsIdleAndRestartsTimerWhenDone() {
        idle.setBusy(true)
        now = 500_000
        assertFalse(idle.isIdle())
        idle.setBusy(false)
        assertFalse(idle.isIdle())
        now = 620_000
        assertTrue(idle.isIdle())
    }
}
