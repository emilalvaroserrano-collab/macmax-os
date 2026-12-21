package com.maxos.app.access

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.text.InputType
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.inputmethod.EditorInfo
import androidx.annotation.RequiresApi
import com.maxos.app.core.DiagLog
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** Lets Max type like a keyboard, beside the user's own one. Reaches editors that ignore SET_TEXT. */
@RequiresApi(33)
class MaxInputMethod(service: AccessibilityService) : InputMethod(service)

/** Puts text into a field: direct, then as a keyboard, then by paste, then Power input, checking after each. */
class TextTyper(private val service: AccessibilityService, private val power: () -> PowerInput?) {
    /** The editor that has the cursor, through [MaxInputMethod]. */
    @RequiresApi(33)
    private class Keyboard(val c: InputMethod.AccessibilityInputConnection, val info: EditorInfo?) {
        fun text(): String? = c.getSurroundingText(MAX_TEXT, MAX_TEXT, 0)?.text?.toString()

        fun key(code: Int, meta: Int = 0) {
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) c.sendKeyEvent(KeyEvent(0, 0, action, code, 0, meta))
        }
    }

    private fun keyboard(): Keyboard? {
        if (Build.VERSION.SDK_INT < 33) return null
        val im = service.inputMethod?.takeIf { it.currentInputStarted } ?: return null
        val info = im.currentInputEditorInfo
        // Never type into our own screens.
        if (info?.packageName == service.packageName) return null
        return im.currentInputConnection?.let { Keyboard(it, info) }
    }

    /** The app whose editor has the cursor when no text field is visible in the tree; for canvas editors. */
    fun hiddenEditor(): HiddenEditor? {
        if (Build.VERSION.SDK_INT < 33) return null
        val info = keyboard()?.info ?: return null
        if (info.inputType == InputType.TYPE_NULL) return null
        return HiddenEditor(info.packageName.orEmpty(), info.hintText?.toString().orEmpty(), isPassword(info.inputType))
    }

    fun focused(): AccessibilityNodeInfo? = service.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        ?.takeIf { it.isEditable && it.packageName != service.packageName }

    /** Click, focus, and wait for the cursor. Some apps swap in another field when theirs is clicked. */
    suspend fun focus(node: AccessibilityNodeInfo): AccessibilityNodeInfo {
        if (!(node.isFocused && (Build.VERSION.SDK_INT < 33 || keyboard() != null))) {
            node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            withTimeoutOrNull(FOCUS_MS) {
                while (focused() == null || (Build.VERSION.SDK_INT >= 33 && keyboard() == null)) delay(40)
            }
        }
        if (node.refresh() && node.isFocused) return node
        return focused() ?: node
    }

    /** Types [text] after what is there, or instead of it. [node] is null for editors outside the tree. */
    suspend fun type(node: AccessibilityNodeInfo?, text: String, clearFirst: Boolean): Boolean {
        val secret = node?.isPassword == true
        val before = if (secret) null else content(node)
        val whole = if (clearFirst) text else before.orEmpty() + text
        var set = false
        var keys = false
        var paste = false
        var shell = false
        if (node != null) {
            val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, whole) }
            val took = node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            set = took && (secret || arrived(node, before, whole))
        }
        if (!set && Build.VERSION.SDK_INT >= 33) {
            keyboard()?.let { k ->
                // Replacing everything is safe to repeat, so a slow SET_TEXT can't leave the text twice.
                if (clearFirst || before != null) k.c.performContextMenuAction(android.R.id.selectAll)
                k.c.commitText(if (before != null) whole else text, 1, null)
                keys = secret || arrived(node, before, whole)
            }
        }
        if (!set && !keys && node != null) paste = paste(node, text, secret) && (secret || arrived(node, before, whole))
        if (!set && !keys && !paste) shell = power()?.text(text) == true && (secret || arrived(node, before, whole))
        DiagLog.log { "type_text: node=${node != null} SET_TEXT=$set IME=$keys PASTE=$paste POWER=$shell" }
        return set || keys || paste || shell
    }

    private fun content(node: AccessibilityNodeInfo?): String? {
        // The editor's own text is exact; a node can show its placeholder as if it were typed.
        if (Build.VERSION.SDK_INT >= 33 && (node == null || node.isFocused)) keyboard()?.text()?.let { return it }
        if (node == null || !node.refresh()) return null
        val t = node.text?.toString() ?: return ""
        return if (node.isShowingHintText || t == node.hintText?.toString()) "" else t
    }

    private suspend fun arrived(node: AccessibilityNodeInfo?, before: String?, whole: String): Boolean = withTimeoutOrNull(VERIFY_MS) {
        while (true) {
            val now = content(node)
            if (now != null && (now == whole || (now != before && now.isNotEmpty()))) return@withTimeoutOrNull true
            delay(60)
        }
        @Suppress("UNREACHABLE_CODE")
        false
    } ?: false

    private suspend fun paste(node: AccessibilityNodeInfo, text: String, secret: Boolean): Boolean {
        val cm = service.getSystemService(ClipboardManager::class.java)
        val previous = runCatching { cm.primaryClip }.getOrNull()
        val clip = ClipData.newPlainText("", text)
        if (secret && Build.VERSION.SDK_INT >= 33) clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
        cm.setPrimaryClip(clip)
        val ok = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        if (ok) delay(150) // some apps read the clipboard a moment later
        if (previous != null) {
            cm.setPrimaryClip(previous)
        } else if (Build.VERSION.SDK_INT >= 28) {
            cm.clearPrimaryClip()
        }
        return ok
    }

    /** Presses the keyboard's action key. False if there is none, for example in a multi-line message. */
    fun submit(node: AccessibilityNodeInfo?): Boolean {
        node?.refresh()
        val enter = Build.VERSION.SDK_INT >= 30 && node?.performAction(AccessibilityAction.ACTION_IME_ENTER.id) == true
        var key = "none"
        if (!enter && Build.VERSION.SDK_INT >= 33) {
            keyboard()?.let { k ->
                val options = k.info?.imeOptions ?: 0
                val action = options and EditorInfo.IME_MASK_ACTION
                when {
                    // Here Enter only starts a new line.
                    options and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0 -> key = "newline"

                    action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED -> {
                        k.c.performEditorAction(action)
                        key = "action"
                    }

                    else -> {
                        k.key(KeyEvent.KEYCODE_ENTER)
                        key = "enter"
                    }
                }
            }
        }
        DiagLog.log { "submit: IME_ENTER=$enter IME=$key" }
        return enter || key == "action" || key == "enter"
    }

    /** Null when it worked, otherwise why not. */
    fun press(key: String): String? {
        if (key !in KEYS) return "Unknown key $key."
        val k = if (Build.VERSION.SDK_INT >= 33) keyboard() else null
        val worked = when {
            k != null && Build.VERSION.SDK_INT >= 33 -> {
                send(k, key)
                true
            }

            key == "enter" && Build.VERSION.SDK_INT >= 30 -> focused()?.performAction(AccessibilityAction.ACTION_IME_ENTER.id) == true

            else -> false
        } || power()?.key(key) == true
        DiagLog.log { "press_key $key: IME=${k != null} ok=$worked" }
        return when {
            worked -> null
            Build.VERSION.SDK_INT < 33 && key != "enter" -> "The $key key needs Android 13 or newer."
            else -> "No text field has the cursor. Tap one first, then press the key."
        }
    }

    @RequiresApi(33)
    private fun send(k: Keyboard, key: String) {
        when (key) {
            "enter" -> k.key(KeyEvent.KEYCODE_ENTER)

            "tab" -> k.key(KeyEvent.KEYCODE_TAB)

            "backspace" -> k.key(KeyEvent.KEYCODE_DEL)

            "select_all" -> k.c.performContextMenuAction(android.R.id.selectAll)

            "delete_word" -> {
                val s = k.c.getSurroundingText(WORD_REACH, 0, 0)
                val left = s?.text?.take(s.selectionStart.coerceAtLeast(0))?.toString().orEmpty()
                val n = lastWordLength(left)
                if (n > 0) k.c.deleteSurroundingText(n, 0) else k.key(KeyEvent.KEYCODE_DEL, KeyEvent.META_CTRL_ON)
            }
        }
    }

    companion object {
        val KEYS = setOf("enter", "backspace", "tab", "delete_word", "select_all")
        private const val MAX_TEXT = 10_000
        private const val WORD_REACH = 200
        private const val FOCUS_MS = 400L
        private const val VERIFY_MS = 700L

        /** Length of the last word of [s], with the spaces after it. */
        fun lastWordLength(s: String): Int = s.length - s.trimEnd().dropLastWhile { !it.isWhitespace() }.length

        fun isPassword(inputType: Int): Boolean {
            val variation = inputType and InputType.TYPE_MASK_VARIATION
            return when (inputType and InputType.TYPE_MASK_CLASS) {
                InputType.TYPE_CLASS_TEXT -> variation in setOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
                InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
                else -> false
            }
        }
    }
}

data class HiddenEditor(val packageName: String, val hint: String, val password: Boolean)
