package com.maxos.app.overlay

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.WindowManager.LayoutParams
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.maxos.app.core.AgentState
import com.maxos.app.core.AgentStateHolder
import com.maxos.app.live.SessionManager
import com.maxos.app.service.MaxOsForegroundService
import com.maxos.app.storage.AgentSettings
import com.maxos.app.storage.SecureApiKeyStore

/** Only this temporary window takes keyboard focus. Removing it restores the underlying app. */
class FloatingEditor(private val context: Context) {
    private val wm = context.getSystemService(WindowManager::class.java)
    private val keyboard = context.getSystemService(InputMethodManager::class.java)
    private val density = context.resources.displayMetrics.density
    private var panel: View? = null
    var inSession = false
        private set

    private fun dp(n: Int) = (density * n).toInt()
    private fun locked() = context.getSystemService(KeyguardManager::class.java).isDeviceLocked

    fun close() {
        val view = panel ?: return
        keyboard.hideSoftInputFromWindow(view.windowToken, 0)
        wm.removeViewImmediate(view)
        panel = null
        inSession = false
    }

    @SuppressLint("SetTextI18n")
    fun open(state: AgentState) {
        if (panel != null || locked() || (state.active && !state.takenOver)) return
        if (!AgentSettings(context).onboarded || SecureApiKeyStore(context).get() == null) return
        val input = EditText(context).apply {
            hint = if (state.active) "What should change?" else "Message Max"
            setHintTextColor(Color.LTGRAY)
            setTextColor(Color.WHITE)
            setSingleLine()
            filters = arrayOf(InputFilter.LengthFilter(SessionManager.MAX_MESSAGE))
            imeOptions = EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setOnKeyListener { _, key, event ->
                (key == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP).also { if (it) close() }
            }
        }
        fun send() {
            val text = input.text.toString().trim()
            val current = AgentStateHolder.state.value
            if (text.isBlank() || locked() || (current.active && (!current.takenOver || !current.ready))) return
            close()
            MaxOsForegroundService.message(context, text)
        }
        input.setOnEditorActionListener { _, action, _ ->
            (action == EditorInfo.IME_ACTION_SEND).also { if (it) send() }
        }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(8))
            background = GradientDrawable().apply {
                setColor(0xFF1C1F24.toInt())
                cornerRadius = dp(22).toFloat()
            }
            addView(
                TextView(context).apply {
                    text = if (state.active) "Max paused · You’re in control" else "Max · Text only"
                    setTextColor(0xFFFF8A3D.toInt())
                }
            )
            addView(input)
            addView(
                LinearLayout(context).apply {
                    gravity = Gravity.END
                    addView(action("Close") { close() })
                    if (state.active) {
                        addView(
                            action("Resume") {
                                close()
                                if (!locked()) MaxOsForegroundService.resume(context)
                            }
                        )
                    }
                    addView(action("Send", ::send))
                }
            )
        }
        val params = LayoutParams(
            minOf(dp(440), context.resources.displayMetrics.widthPixels - dp(24)),
            LayoutParams.WRAP_CONTENT,
            LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            LayoutParams.FLAG_SECURE or LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(12)
            softInputMode = LayoutParams.SOFT_INPUT_ADJUST_RESIZE or LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
        }
        wm.addView(box, params)
        panel = box
        inSession = state.active
        input.requestFocus()
        input.post { if (input.isAttachedToWindow) keyboard.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT) }
    }

    private fun action(label: String, onTap: () -> Unit) = Button(context).apply {
        isAllCaps = false
        text = label
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.TRANSPARENT)
        setOnClickListener { onTap() }
    }
}
