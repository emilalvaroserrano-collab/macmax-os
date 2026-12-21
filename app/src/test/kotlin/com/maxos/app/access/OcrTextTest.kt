package com.maxos.app.access

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrTextTest {
    @Test fun joinsTrimmedLines() {
        assertEquals("Hello\nWorld", OcrText.format(listOf(" Hello ", "", "World", "  ")))
    }

    @Test fun emptyWhenNothingRecognised() {
        assertEquals("", OcrText.format(emptyList()))
        assertEquals("", OcrText.format(listOf()))
    }

    @Test fun capsVeryLongScreens() {
        val out = OcrText.format(listOf("x".repeat(5_000)))
        assertEquals(OcrText.MAX_CHARS, out.length)
        assertTrue(out.length <= OcrText.MAX_CHARS)
    }
}
