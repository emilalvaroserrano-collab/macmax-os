package com.maxos.app.access

import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin

data class Pt(val x: Float, val y: Float)

/** The maths of human-like strokes: slow start and end, and a slight bow in the path. */
object Strokes {
    const val SEGMENTS = 6
    private const val BOW = 0.04f
    private const val MAX_BOW = 24f

    fun ease(t: Float) = t * t * (3 - 2 * t)

    /** Where the finger is after the share [t] (0..1) of the stroke's time. */
    fun at(from: Pt, to: Pt, t: Float): Pt {
        val p = ease(t)
        val dx = to.x - from.x
        val dy = to.y - from.y
        val len = hypot(dx, dy)
        if (len == 0f) return from
        val bow = sin(p * PI).toFloat() * (len * BOW).coerceAtMost(MAX_BOW)
        return Pt(from.x + dx * p - dy / len * bow, from.y + dy * p + dx / len * bow)
    }

    /** End points of the equal-time pieces a stroke is sent in; starts with [from] and ends exactly at [to]. */
    fun points(from: Pt, to: Pt): List<Pt> = List(SEGMENTS + 1) { i -> if (i == SEGMENTS) to else at(from, to, i / SEGMENTS.toFloat()) }

    /**
     * A smooth path through [waypoints] for drawing: each span is filled with midpoint-quadratic
     * samples so corners round off like a hand-drawn curve instead of cutting them. The first and
     * last points are the waypoints themselves, exactly.
     */
    fun curve(waypoints: List<Pt>): List<Pt> {
        if (waypoints.size < 2) return waypoints
        val out = ArrayList<Pt>(waypoints.size * 4)
        out += waypoints.first()
        var start = waypoints.first()
        for (i in 1 until waypoints.lastIndex) {
            val p1 = waypoints[i]
            val p2 = waypoints[i + 1]
            val end = Pt((p1.x + p2.x) / 2, (p1.y + p2.y) / 2)
            for (s in 1..SAMPLES) {
                val t = s / SAMPLES.toFloat()
                val u = 1 - t
                out += Pt(
                    u * u * start.x + 2 * u * t * p1.x + t * t * end.x,
                    u * u * start.y + 2 * u * t * p1.y + t * t * end.y
                )
            }
            start = end
        }
        out += waypoints.last()
        return out
    }

    private const val SAMPLES = 8

    /** Where to put a finger to scroll: inside the container, clear of the edges where system gestures start. */
    fun scroll(direction: String, box: Box, screen: Box, density: Float, share: Float): Pair<Pt, Pt>? {
        val v = 64 * density
        val h = 32 * density
        val left = maxOf(box.left, screen.left + h)
        val right = minOf(box.right, screen.right - h)
        val top = maxOf(box.top, screen.top + v)
        val bottom = minOf(box.bottom, screen.bottom - v)
        if (right <= left || bottom <= top) return null
        val cx = (left + right) / 2
        val cy = (top + bottom) / 2
        val dx = (right - left) * share / 2
        val dy = (bottom - top) * share / 2
        // Content moves opposite to the finger.
        return when (direction) {
            "down" -> Pt(cx, cy + dy) to Pt(cx, cy - dy)
            "up" -> Pt(cx, cy - dy) to Pt(cx, cy + dy)
            "right" -> Pt(cx + dx, cy) to Pt(cx - dx, cy)
            "left" -> Pt(cx - dx, cy) to Pt(cx + dx, cy)
            else -> null
        }
    }

    /** Two fingers around a centre: spreading for "in" (zoom in), closing for "out". */
    fun pinch(direction: String, c: Pt, size: Float): List<Pair<Pt, Pt>> {
        val near = size * 0.08f
        val far = size * 0.35f
        val (a, b) = if (direction == "in") near to far else far to near
        return listOf(-1, 1).map { s -> Pt(c.x + s * a, c.y + s * a) to Pt(c.x + s * b, c.y + s * b) }
    }
}

data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float)
