package com.maxos.app.access

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.accessibilityservice.GestureDescription.StrokeDescription
import android.graphics.Path
import com.maxos.app.overlay.OrbOverlay
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Real touch strokes. Coordinates are screen pixels. */
class TouchGestures(private val service: AccessibilityService, private val orb: () -> OrbOverlay?, private val screen: () -> Box) {
    suspend fun press(at: Pt, ms: Long): Boolean = clear(listOf(at)) { send(listOf(StrokeDescription(dot(at), 0, ms))) }

    suspend fun doubleTap(at: Pt): Boolean = clear(listOf(at)) { send(listOf(StrokeDescription(dot(at), 0, 50), StrokeDescription(dot(at), 150, 50))) }

    /**
     * One continuous finger stroke through [waypoints] (screen pixels) over [ms]: the smooth curve
     * through them as a single stroke, so drawing apps see one unbroken line. Accessibility gestures
     * carry no pressure or tilt, so brush width follows the app's own settings.
     */
    suspend fun path(waypoints: List<Pt>, ms: Long): Boolean {
        if (waypoints.size < 2) return false
        val clamped = waypoints.map(::clamp)
        return clear(Strokes.curve(clamped)) {
            val pts = Strokes.curve(clamped)
            val path = Path().apply {
                moveTo(pts.first().x, pts.first().y)
                pts.drop(1).forEach { lineTo(it.x, it.y) }
            }
            send(listOf(StrokeDescription(path, 0, ms.coerceAtLeast(1))))
        }
    }

    /**
     * Moves one or more fingers together, after resting [holdMs] on the start. Each stroke goes out in
     * pieces of equal time and unequal length, because a single stroke can only move at one speed.
     */
    suspend fun move(fingers: List<Pair<Pt, Pt>>, ms: Long, holdMs: Long = 0, restMs: Long = 0): Boolean {
        if (fingers.size > GestureDescription.getMaxStrokeCount()) return false
        val paths = fingers.map { (a, b) -> Strokes.points(clamp(a), clamp(b)) }
        return clear(paths.flatten()) {
            var strokes: List<StrokeDescription>? = null
            suspend fun step(lasts: Long, goesOn: Boolean, path: (List<Pt>) -> Path): Boolean {
                val next = paths.mapIndexed { i, p -> strokes?.get(i)?.continueStroke(path(p), 0, lasts, goesOn) ?: StrokeDescription(path(p), 0, lasts, goesOn) }
                strokes = next
                return send(next)
            }
            if (holdMs > 0 && !step(holdMs, true) { dot(it.first()) }) return@clear false
            val piece = (ms / Strokes.SEGMENTS).coerceAtLeast(16)
            for (i in 1..Strokes.SEGMENTS) {
                val goesOn = i < Strokes.SEGMENTS || restMs > 0
                if (!step(piece, goesOn) { p -> line(p[i - 1], p[i]) }) return@clear false
            }
            restMs == 0L || step(restMs, false) { dot(it.last()) }
        }
    }

    private suspend fun clear(points: List<Pt>, block: suspend () -> Boolean): Boolean {
        val o = orb() ?: return block()
        return try {
            o.stepAside(points)
            block()
        } finally {
            o.comeBack()
        }
    }

    private suspend fun send(strokes: List<StrokeDescription>): Boolean {
        val g = GestureDescription.Builder().apply { strokes.forEach(::addStroke) }.build()
        return withTimeoutOrNull(3_000) {
            suspendCancellableCoroutine { cont ->
                val callback = object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(d: GestureDescription?) = answer(true)
                    override fun onCancelled(d: GestureDescription?) = answer(false)
                    private fun answer(v: Boolean) {
                        if (cont.isActive) cont.resume(v)
                    }
                }
                if (!service.dispatchGesture(g, callback, null) && cont.isActive) cont.resume(false)
            }
        } ?: false
    }

    private fun clamp(p: Pt): Pt {
        val b = screen()
        return Pt(p.x.coerceIn(0f, b.right - 1), p.y.coerceIn(0f, b.bottom - 1))
    }

    private fun dot(p: Pt) = clamp(p).let { Path().apply { moveTo(it.x, it.y) } }
    private fun line(a: Pt, b: Pt) = clamp(b).let { c ->
        Path().apply {
            moveTo(a.x, a.y)
            lineTo(c.x, c.y)
        }
    }
}
