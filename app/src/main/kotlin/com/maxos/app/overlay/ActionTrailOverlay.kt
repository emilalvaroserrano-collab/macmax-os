package com.maxos.app.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import com.maxos.app.access.Box
import com.maxos.app.access.Pt
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * The non-touchable full-screen layer of the action trail (A3). Separate from the orb; never part
 * of the accessibility tree Max reads (it is an accessibility overlay window).
 */
class ActionTrailOverlay(context: Context) : ActionTrail {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private val view = TrailView(context)
    private var shown = false

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START }

    fun show() {
        if (shown) return
        runCatching { wm.addView(view, params) }.onSuccess { shown = true }
    }

    fun highlight(target: Box, text: String): Boolean {
        if (!shown) return false
        view.highlight(target, text)
        return true
    }

    fun clearHint() = view.clearHint()

    fun hide() {
        if (!shown) return
        shown = false
        view.clear()
        clearHint()
        runCatching { wm.removeView(view) }
    }

    override suspend fun reach(at: Pt, outline: Box?) {
        if (!shown) return
        val from = view.finger
        val ms = if (ValueAnimator.areAnimatorsEnabled()) TrailMath.travelMs(from, at) else 0L
        withContext(Dispatchers.Main.immediate) { view.travelTo(at, outline, ms) }
        delay(ms)
    }

    override fun press(at: Pt, holdMs: Long) {
        if (!shown) return
        view.press(at, holdMs)
    }

    override suspend fun stroke(points: List<Pt>, durationMs: Long) {
        if (!shown || points.size < 2) return
        withContext(Dispatchers.Main.immediate) { view.trailAlong(points, durationMs) }
        delay(durationMs)
    }

    override fun typing(at: Pt?, label: String) {
        if (!shown) return
        view.caret(at, label)
    }

    override fun setVisible(visible: Boolean) {
        view.visibility = if (visible) View.VISIBLE else View.INVISIBLE
        if (!visible) view.clear()
    }

    override fun clear() {
        view.clear()
    }

    private fun dp(v: Float) = v * density

    /** All the drawing and animation of the ghost finger. */
    private inner class TrailView(context: Context) : View(context) {
        private val reduced get() = !ValueAnimator.areAnimatorsEnabled()
        private var opacity = 1f
        private val fade = Runnable { animate(250) { opacity = 1f - it } }
        private val reset = Runnable { clear() }

        private fun expire(ms: Long) {
            opacity = 1f
            removeCallbacks(fade)
            removeCallbacks(reset)
            postDelayed(fade, ms)
            postDelayed(reset, ms + 260)
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x59FFFFFF }
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = EMBER
            style = Paint.Style.STROKE
            strokeWidth = dp(1.5f)
        }
        private val ember = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = EMBER
            style = Paint.Style.STROKE
            strokeWidth = dp(2f)
        }
        private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = EMBER
            style = Paint.Style.STROKE
            strokeWidth = dp(3f)
            strokeCap = Paint.Cap.ROUND
        }
        private val box = RectF()

        var finger = Pt(0f, 0f)
            private set
        private var outline: Box? = null
        private var press = 0f
        private var ripple = 0f
        private var rippleOn = false
        private var trail = List(0) { Pt(0f, 0f) }
        private var caretAt: Pt? = null
        private var caretBlink = 0f
        private var animator: ValueAnimator? = null
        private val origin = IntArray(2)
        private var hint: Pair<Box, String>? = null
        private val dismiss = Runnable { clearHint() }
        private val label = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dp(15f)
            color = Color.WHITE
        }
        private val card = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF1C1F24.toInt() }

        fun highlight(target: Box, text: String) {
            clearHint()
            hint = target to "Max · $text"
            postDelayed(dismiss, 6000)
            invalidate()
        }

        fun clearHint() {
            removeCallbacks(dismiss)
            hint = null
            invalidate()
        }

        private fun drawHint(canvas: Canvas, target: Box, text: String) {
            val gap = dp(8f)
            val line = android.text.TextUtils.ellipsize(text, label, (width - 6 * gap).coerceAtLeast(0f), android.text.TextUtils.TruncateAt.END).toString()
            val w = label.measureText(line) + 3 * gap
            val x = target.left.coerceIn(gap, (width - w - gap).coerceAtLeast(gap))
            val y = if (target.top > 10 * gap) target.top - 6 * gap else (target.bottom + gap).coerceAtMost(height - 9 * gap)
            canvas.drawRoundRect(target.left, target.top, target.right, target.bottom, gap, gap, ember)
            canvas.drawRoundRect(x, y, x + w, y + 5 * gap, gap, gap, card)
            canvas.drawText(line, x + 1.5f * gap, y + 3.2f * gap, label)
        }

        init {
            setWillNotDraw(false)
            isClickable = false
        }

        private fun animate(ms: Long, block: (Float) -> Unit) {
            animator?.cancel()
            if (reduced) {
                block(1f)
                invalidate()
                return
            }
            animator = ValueAnimator.ofFloat(0f, 1f).setDuration(ms.coerceAtLeast(1)).apply {
                addUpdateListener {
                    block(it.animatedValue as Float)
                    invalidate()
                }
                start()
            }
        }

        fun travelTo(to: Pt, target: Box?, ms: Long) {
            clear()
            expire(ms + 1500)
            outline = target
            val from = finger
            val curve = TrailMath.curve(from, to)
            animate(ms) { t ->
                finger = if (t >= 1f) to else curve[(t * curve.lastIndex).toInt()]
            }
        }

        fun press(at: Pt, holdMs: Long) {
            finger = at
            val hold = holdMs.coerceIn(0, 5_000)
            expire(1500 + hold)
            rippleOn = true
            animate(if (hold > 0) hold else 300) { t ->
                press = if (t < 0.5f) t * 2 else (1 - t) * 2
                ripple = TrailMath.ripple(t, dp(14f), dp(42f))
            }
        }

        fun trailAlong(points: List<Pt>, ms: Long) {
            expire(ms + 500)
            val lengths = points.zipWithNext().map { (a, b) -> hypot(b.x - a.x, b.y - a.y) }
            val total = lengths.sum().coerceAtLeast(1f)
            animate(ms) { t ->
                var left = total * t
                val out = ArrayList<Pt>()
                out += points.first()
                for ((i, len) in lengths.withIndex()) {
                    if (left <= 0) break
                    val a = points[i]
                    val b = points[i + 1]
                    val f = (left / len).coerceAtMost(1f)
                    out += Pt(a.x + (b.x - a.x) * f, a.y + (b.y - a.y) * f)
                    left -= len
                }
                trail = out
                finger = out.last()
            }
        }

        fun caret(at: Pt?, label: String) {
            expire(1000)
            caretAt = at
            contentDescription = label
            animate(900) { t -> caretBlink = kotlin.math.abs(1 - t * 2) }
        }

        fun clear() {
            removeCallbacks(fade)
            removeCallbacks(reset)
            animator?.cancel()
            outline = null
            rippleOn = false
            trail = emptyList()
            caretAt = null
            press = 0f
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            getLocationOnScreen(origin)
            canvas.translate(-origin[0].toFloat(), -origin[1].toFloat())
            hint?.let { (target, text) -> drawHint(canvas, target, text) }
            if (outline == null && !rippleOn && trail.isEmpty() && caretAt == null) return
            val layer = canvas.saveLayerAlpha(null, (255 * opacity).toInt())
            outline?.let {
                box.set(it.left, it.top, it.right, it.bottom)
                canvas.drawRoundRect(box, dp(8f), dp(8f), ember)
            }
            if (reduced) {
                canvas.restoreToCount(layer)
                return
            }
            for (i in 0 until trail.lastIndex) {
                val a = trail[i]
                val b = trail[i + 1]
                trailPaint.alpha = (i.toFloat() / trail.size * 130).toInt().coerceIn(20, 130)
                canvas.drawLine(a.x, a.y, b.x, b.y, trailPaint)
            }
            if (rippleOn) {
                val r = ripple
                val fade = 1f - ((r - dp(14f)) / dp(28f)).coerceIn(0f, 1f)
                ember.alpha = (fade * 120).toInt()
                canvas.drawCircle(finger.x, finger.y, r, ember)
                ember.alpha = 255
            }
            val radius = dp(14f) * TrailMath.pressScale(press)
            canvas.drawCircle(finger.x, finger.y, radius, fill)
            canvas.drawCircle(finger.x, finger.y, radius, rim)
            caretAt?.let {
                val h = dp(18f)
                rim.alpha = (60 + caretBlink * 195).toInt()
                canvas.drawRoundRect(RectF(it.x - dp(1f), it.y - h / 2, it.x + dp(1f), it.y + h / 2), dp(1f), dp(1f), rim)
                rim.alpha = 255
            }
            canvas.restoreToCount(layer)
        }
    }

    private companion object {
        const val EMBER = 0xFFFF8A3D.toInt()
    }
}
