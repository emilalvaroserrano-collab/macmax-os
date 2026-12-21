package com.maxos.app.overlay

import com.maxos.app.access.Pt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailMathTest {
    @Test
    fun travelGrowsWithDistanceAndStaysInRange() {
        assertEquals(150, TrailMath.travelMs(Pt(0f, 0f), Pt(10f, 0f)))
        assertTrue(TrailMath.travelMs(Pt(0f, 0f), Pt(500f, 0f)) in 200..300)
        assertEquals(300, TrailMath.travelMs(Pt(0f, 0f), Pt(5_000f, 0f)))
    }

    @Test
    fun curveStartsAndEndsExactly() {
        val from = Pt(10f, 20f)
        val to = Pt(300f, 400f)
        val path = TrailMath.curve(from, to)
        assertEquals(from, path.first())
        assertEquals(to, path.last())
        assertEquals(13, path.size)
    }

    @Test
    fun pressShrinksTenPercentAndRippleGrows() {
        assertEquals(1f, TrailMath.pressScale(0f))
        assertEquals(0.9f, TrailMath.pressScale(1f), 0.0001f)
        assertEquals(10f, TrailMath.ripple(0f, 10f, 30f))
        assertEquals(30f, TrailMath.ripple(1f, 10f, 30f))
        assertEquals(30f, TrailMath.ripple(2f, 10f, 30f))
    }
}
