package com.maxos.app.access

/** Input with adb-level rights, for apps that ignore accessibility actions. Every call says whether it ran. */
interface PowerInput {
    fun tap(at: Pt): Boolean
    fun swipe(from: Pt, to: Pt, ms: Long): Boolean
    fun drag(from: Pt, to: Pt, ms: Long): Boolean
    fun text(text: String): Boolean
    fun key(name: String): Boolean
}

/**
 * The only commands Power input can run, as argument lists. They are started directly, never through
 * a shell, so nothing in [text] can become a command. Null means refused.
 */
object PowerCommands {
    private const val MAX_TEXT = 1_000
    private const val MAX_PX = 20_000
    private val KEYS = mapOf("enter" to "ENTER", "backspace" to "DEL", "tab" to "TAB", "back" to "BACK", "home" to "HOME")

    fun tap(x: Int, y: Int) = if (onScreen(x, y)) listOf("input", "tap", "$x", "$y") else null

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = stroke("swipe", x1, y1, x2, y2, ms)

    fun drag(x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = stroke("draganddrop", x1, y1, x2, y2, ms)

    private fun stroke(kind: String, x1: Int, y1: Int, x2: Int, y2: Int, ms: Int) = if (onScreen(x1, y1, x2, y2) && ms in 1..5_000) listOf("input", kind, "$x1", "$y1", "$x2", "$y2", "$ms") else null

    /**
     * `input text` knows only keys of a US keyboard and reads "%s" as a space, so text it would get
     * wrong is refused. A leading dash would be read as an option.
     */
    fun text(text: String): List<String>? {
        if (text.isEmpty() || text.length > MAX_TEXT || text.any { it !in ' '..'~' } || "%s" in text || text.startsWith("-")) return null
        return listOf("input", "text", text.replace(" ", "%s"))
    }

    fun key(name: String) = KEYS[name]?.let { listOf("input", "keyevent", it) }

    private fun onScreen(vararg v: Int) = v.all { it in 0..MAX_PX }
}
