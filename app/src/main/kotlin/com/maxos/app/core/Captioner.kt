package com.maxos.app.core

/**
 * Turns streaming transcript fragments into at most [maxRows] caption rows (§5.8).
 * A new row starts after a pause of [pauseMs] or once a row reaches [maxWords] words.
 */
class Captioner(
    private val clock: () -> Long,
    private val maxRows: Int = 3,
    private val pauseMs: Long = 900,
    private val maxWords: Int = 13
) {
    private val rows = ArrayDeque<String>()
    private var lastAt = 0L

    fun onFragment(fragment: String): List<String> {
        if (fragment.isEmpty()) return snapshot()
        val now = clock()
        if (rows.isEmpty() || (now - lastAt > pauseMs && rows.last().isNotBlank())) rows.addLast("")
        lastAt = now
        for (token in Regex("\\s*\\S+\\s*|\\s+").findAll(fragment).map { it.value }) {
            if (wordCount(rows.last()) >= maxWords && token.isNotBlank()) rows.addLast("")
            rows[rows.lastIndex] = rows.last() + token
        }
        while (rows.size > maxRows) rows.removeFirst()
        return snapshot()
    }

    fun clear() {
        rows.clear()
        lastAt = 0L
    }

    private fun snapshot() = rows.map { it.trim() }.filter { it.isNotEmpty() }

    private fun wordCount(s: String) = s.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
}
