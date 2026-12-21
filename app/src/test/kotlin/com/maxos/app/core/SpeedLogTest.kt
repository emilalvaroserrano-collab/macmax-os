package com.maxos.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SpeedLogTest {
    @Test
    fun percentilesUseNearestRank() {
        val s = SpeedLog.of(listOf(100, 200, 300, 400, 500, 600, 700, 800, 900, 1000))
        assertEquals(10, s.count)
        assertEquals(500, s.p50)
        assertEquals(900, s.p90)
        assertEquals(1000, s.p95)
    }

    @Test
    fun groupsByToolAndKeepsTheLastFifty() {
        SpeedLog.reset()
        repeat(60) { SpeedLog.record("tap", it.toLong()) }
        SpeedLog.record("read_screen", 12, bytes = 900)
        assertEquals(SpeedLog.KEEP, SpeedLog.samples.value.size)
        val tap = SpeedLog.stats().getValue("tap")
        assertEquals(49, tap.count)
        assertEquals(1, SpeedLog.stats().getValue("read_screen").count)
        assertEquals(900, SpeedLog.samples.value.last().bytes)
        SpeedLog.reset()
    }

    @Test
    fun emptyIsZero() {
        assertEquals(SpeedLog.Stats(0, 0, 0, 0), SpeedLog.of(emptyList()))
    }
}
