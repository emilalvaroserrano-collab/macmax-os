package com.maxos.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CaptionerTest {
    private var now = 0L
    private val c = Captioner(clock = { now })

    @Test fun fragmentsWithinPauseJoinOneRow() {
        c.onFragment("Hello ")
        now += 300
        assertEquals(listOf("Hello there"), c.onFragment("there"))
    }

    @Test fun pauseStartsNewRow() {
        c.onFragment("One.")
        now += 1000
        assertEquals(listOf("One.", "Two."), c.onFragment("Two."))
    }

    @Test fun longRowWrapsAtThirteenWords() {
        val words = (1..14).joinToString(" ") { "w$it" }
        val rows = c.onFragment(words)
        assertEquals(2, rows.size)
        assertEquals(13, rows[0].split(" ").size)
        assertEquals("w14", rows[1])
    }

    @Test fun keepsOnlyThreeRows() {
        repeat(5) { i ->
            now += 1000
            c.onFragment("row$i")
        }
        assertEquals(listOf("row2", "row3", "row4"), c.onFragment(""))
    }
}
