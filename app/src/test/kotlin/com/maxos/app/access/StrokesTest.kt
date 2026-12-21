package com.maxos.app.access

import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StrokesTest {
    private val from = Pt(0f, 0f)
    private val to = Pt(100f, 100f)
    private val screen = Box(0f, 0f, 1000f, 1000f)
    private val box = Box(100f, 100f, 900f, 900f)

    @Test fun easeIsTheSmoothstepCurve() {
        assertEquals(0f, Strokes.ease(0f), 0.0001f)
        assertEquals(1f, Strokes.ease(1f), 0.0001f)
        assertEquals(0.5f, Strokes.ease(0.5f), 0.0001f)
        assertEquals(0.15625f, Strokes.ease(0.25f), 0.0001f)
    }

    @Test fun atStartsAtFrom() {
        assertEquals(from, Strokes.at(from, to, 0f))
    }

    @Test fun atEndsAtTo() {
        assertEquals(to, Strokes.at(from, to, 1f))
    }

    @Test fun atReturnsFromWhenFromEqualsTo() {
        assertEquals(from, Strokes.at(from, from, 0.5f))
    }

    @Test fun atMovesAlongTheLine() {
        val mid = Strokes.at(from, to, 0.5f)
        assertTrue(mid.x in from.x..to.x)
        assertTrue(mid.y in from.y..to.y)
    }

    @Test fun pointsAreEqualTimePieces() {
        val pts = Strokes.points(from, to)
        assertEquals(Strokes.SEGMENTS + 1, pts.size)
        assertEquals(from, pts.first())
        assertEquals(to, pts.last())
    }

    @Test fun scrollDownMovesContentDown() {
        val (start, end) = Strokes.scroll("down", box, screen, 1f, 0.5f)!!
        assertTrue(start.y > end.y)
    }

    @Test fun scrollUpMovesContentUp() {
        val (start, end) = Strokes.scroll("up", box, screen, 1f, 0.5f)!!
        assertTrue(start.y < end.y)
    }

    @Test fun scrollRightMovesHorizontally() {
        val (start, end) = Strokes.scroll("right", box, screen, 1f, 0.5f)!!
        assertTrue(start.x > end.x)
        assertEquals(start.y, end.y)
    }

    @Test fun scrollLeftMovesHorizontally() {
        val (start, end) = Strokes.scroll("left", box, screen, 1f, 0.5f)!!
        assertTrue(start.x < end.x)
        assertEquals(start.y, end.y)
    }

    @Test fun scrollRefusesUnknownDirection() {
        assertNull(Strokes.scroll("diagonal", box, screen, 1f, 0.5f))
    }

    @Test fun scrollRefusesContainerWithoutRoom() {
        assertNull(Strokes.scroll("down", Box(0f, 0f, 10f, 1000f), screen, 1f, 0.5f))
        assertNull(Strokes.scroll("down", Box(0f, 0f, 1000f, 10f), screen, 1f, 0.5f))
    }

    @Test fun pinchInSpreadsTheFingers() {
        val c = Pt(100f, 100f)
        val pairs = Strokes.pinch("in", c, 100f)
        assertEquals(2, pairs.size)
        for (pair in pairs) {
            val (a, b) = pair
            assertTrue(distanceFrom(c, a) < distanceFrom(c, b))
            assertTrue(a != b)
        }
    }

    @Test fun pinchOutClosesTheFingers() {
        val c = Pt(100f, 100f)
        val pairs = Strokes.pinch("out", c, 100f)
        for (pair in pairs) {
            val (a, b) = pair
            assertTrue(distanceFrom(c, a) > distanceFrom(c, b))
            assertTrue(a != b)
        }
    }

    private fun distanceFrom(c: Pt, p: Pt): Float = hypot(p.x - c.x, p.y - c.y)
}

class StrokesCurveTest {
    @Test fun curveKeepsEndpointsExact() {
        val pts = listOf(Pt(0f, 0f), Pt(50f, 80f), Pt(100f, 0f))
        val c = Strokes.curve(pts)
        assertEquals(pts.first(), c.first())
        assertEquals(pts.last(), c.last())
        assertTrue(c.size > pts.size)
    }

    @Test fun curveCopiesShortPaths() {
        val one = listOf(Pt(1f, 2f))
        assertEquals(one, Strokes.curve(one))
        val two = listOf(Pt(0f, 0f), Pt(10f, 10f))
        assertEquals(two, Strokes.curve(two))
    }

    @Test fun curveStaysCollinearOnAStraightLine() {
        val c = Strokes.curve(listOf(Pt(0f, 0f), Pt(50f, 0f), Pt(100f, 0f)))
        assertTrue(c.all { it.y == 0f })
        assertTrue(c.zipWithNext().all { (a, b) -> b.x >= a.x })
    }
}
