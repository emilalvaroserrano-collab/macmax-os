package com.maxos.app.storage

import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class SpendingCapTest {
    private val disk = mutableMapOf<String, Float?>()
    private var now = ZonedDateTime.of(2026, 12, 21, 10, 0, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli()
    private val cap = SpendingCap({ disk[it] }, { k, v -> disk[k] = v }) { now }

    @Test fun restartingDoesNotResetTheLimit() {
        cap.monthly = 155f
        cap.add(150f)
        val restarted = SpendingCap({ disk[it] }, { k, v -> disk[k] = v }) { now }
        assertEquals("stop", restarted.state())
        now += 86_400_000L
        assertEquals("warn", restarted.state())
        restarted.add(6f)
        assertEquals("stop", restarted.state())
        now += 20 * 86_400_000L
        assertEquals("ok", restarted.state())
    }

    @Test fun defaultsAndThresholds() {
        assertEquals(150f, cap.daily)
        assertEquals(2_000f, cap.monthly)
        assertEquals("ok", cap.state())
        cap.add(120f)
        assertEquals("warn", cap.state())
        cap.add(31f)
        assertEquals("stop", cap.state())
        now += 24 * 60 * 60 * 1000L
        assertEquals("ok", cap.state())
        cap.daily = 5f
        assertEquals(5f, cap.daily)
    }
}
