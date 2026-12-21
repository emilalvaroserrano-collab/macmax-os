package com.maxos.app.audio

import kotlin.math.sin
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WakeWordTest {
    private fun sound(ms: Int, volume: Float) = FloatArray(ms * 16) { volume * sin(it * 0.1f) }

    @Test
    fun wordAfterAPauseStartsASentence() = assertTrue(startsSentence(sound(800, 0.005f) + sound(400, 0.3f) + sound(200, 0.01f)))

    @Test
    fun wordInsideASentenceDoesNot() = assertFalse(startsSentence(sound(1_000, 0.2f) + sound(400, 0.3f)))
}
