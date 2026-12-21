package com.maxos.app.audio

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

interface AudioIO {
    /** 16 kHz mono PCM16, 100 ms frames. */
    val micFrames: Flow<ByteArray>

    /** 0..1 smoothed loudness of the last played/captured audio. */
    val micLevel: StateFlow<Float>
    val speakerLevel: StateFlow<Float>

    /** How much queued speech is still to be heard. */
    val playbackRemainingMs: Long

    fun start()
    fun stop()

    /** Queue 24 kHz mono PCM16 for playback. */
    fun play(pcm: ByteArray)

    /** Drop everything queued or buffered for playback immediately (barge-in). */
    fun flush()
}

object Pcm {
    /** RMS of PCM16 little-endian, normalised to 0..1. */
    fun level(pcm: ByteArray, length: Int = pcm.size): Float {
        val n = length / 2
        if (n == 0) return 0f
        var sum = 0.0
        for (i in 0 until n) {
            val s = ((pcm[2 * i + 1].toInt() shl 8) or (pcm[2 * i].toInt() and 0xFF)).toShort().toInt()
            sum += s.toDouble() * s
        }
        val rms = kotlin.math.sqrt(sum / n) / 32768.0
        // Speech sits low in full scale; lift it so the orb is visibly alive.
        return (rms * 4).coerceIn(0.0, 1.0).toFloat()
    }

    fun toFloats(pcm: ByteArray) = FloatArray(pcm.size / 2) { i ->
        ((pcm[2 * i + 1].toInt() shl 8) or (pcm[2 * i].toInt() and 0xFF)).toShort() / 32768f
    }

    /**
     * Boosts PCM16 with a soft limiter so speech is louder without hard clipping.
     * Quiet parts get roughly [gain]x; peaks are compressed toward full scale instead of wrapping.
     */
    fun amplify(pcm: ByteArray, gain: Float): ByteArray {
        if (gain <= 1f) return pcm
        val norm = kotlin.math.tanh(gain.toDouble())
        val out = ByteArray(pcm.size)
        for (i in 0 until pcm.size - 1 step 2) {
            val s = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toInt()
            val y = (kotlin.math.tanh(s / 32768.0 * gain) / norm * 32767.0).toInt().coerceIn(-32768, 32767)
            out[i] = (y and 0xFF).toByte()
            out[i + 1] = ((y shr 8) and 0xFF).toByte()
        }
        if (pcm.size % 2 == 1) out[pcm.size - 1] = pcm[pcm.size - 1]
        return out
    }
}
