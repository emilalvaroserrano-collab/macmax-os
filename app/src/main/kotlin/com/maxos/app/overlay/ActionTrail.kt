package com.maxos.app.overlay

import com.maxos.app.access.Box
import com.maxos.app.access.Pt
import com.maxos.app.access.Strokes
import kotlin.math.hypot

/**
 * The visible finger (A3): a translucent fingertip that travels to the target before Max acts,
 * an outline around what will be touched, a press and a ripple, and a fading trail along strokes.
 * A no-op implementation is used in tests and when the user turns the trail off.
 */
interface ActionTrail {
    /** Moves the finger to [at] (150-300 ms by distance), drawing [outline] meanwhile. */
    suspend fun reach(at: Pt, outline: Box? = null)

    /** The press at [at]; a long press keeps the ripple growing for [holdMs]. */
    fun press(at: Pt, holdMs: Long = 0)

    /** Follows a real swipe/drag path while it happens. */
    suspend fun stroke(points: List<Pt>, durationMs: Long)

    /** A caret pulse for typing; [at] null when the field position is unknown. */
    fun typing(at: Pt?, label: String)

    /** Hidden while Max takes a screenshot or watches the screen. */
    fun setVisible(visible: Boolean)

    fun clear()
}

object NoTrail : ActionTrail {
    override suspend fun reach(at: Pt, outline: Box?) = Unit
    override fun press(at: Pt, holdMs: Long) = Unit
    override suspend fun stroke(points: List<Pt>, durationMs: Long) = Unit
    override fun typing(at: Pt?, label: String) = Unit
    override fun setVisible(visible: Boolean) = Unit
    override fun clear() = Unit
}

/** The maths of the finger's travel, kept pure so it can be tested without a screen. */
object TrailMath {
    /** 150 ms for a short hop, 300 ms across the screen, growing with distance. */
    fun travelMs(from: Pt, to: Pt): Long = (120 + hypot(to.x - from.x, to.y - from.y) * 0.35f).toLong().coerceIn(150, 300)

    /** Eased, gently bowed path from [from] to [to] (the same feel as a real finger). */
    fun curve(from: Pt, to: Pt, samples: Int = 12): List<Pt> = List(samples + 1) { i ->
        if (i == samples) to else Strokes.at(from, to, i / samples.toFloat())
    }

    /** Ripple radius at [progress] 0..1. */
    fun ripple(progress: Float, start: Float, end: Float): Float = start + (end - start) * progress.coerceIn(0f, 1f)

    /** The finger shrinks 10% while pressing. */
    fun pressScale(progress: Float): Float = 1f - 0.1f * progress.coerceIn(0f, 1f)
}
