package com.maxos.app.audio

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LoudnessTest {
    private fun pcm(vararg s: Int) = ByteArray(s.size * 2) { i -> (s[i / 2] shr (8 * (i % 2))).toByte() }
    private fun sample(b: ByteArray) = ((b[1].toInt() shl 8) or (b[0].toInt() and 0xFF)).toShort().toInt()

    @Test
    fun boostsQuietSpeechAndNeverWraps() {
        assertTrue(sample(Pcm.amplify(pcm(3000), 2.5f)) > 7000)
        assertTrue(sample(Pcm.amplify(pcm(32767), 5f)) > 32000)
        assertTrue(sample(Pcm.amplify(pcm(-32768), 5f)) < -32000)
        assertEquals(3000, sample(Pcm.amplify(pcm(3000), 1f)))
    }

    @Test
    fun prefersHeadsetThenLoudspeakerNeverEarpiece() {
        val phone = listOf(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        assertEquals(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, preferredOutput(phone))
        assertEquals(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, preferredOutput(phone + AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
    }
}
