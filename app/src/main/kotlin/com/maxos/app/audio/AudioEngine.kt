package com.maxos.app.audio

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Mic capture (VOICE_COMMUNICATION + AEC/NS/AGC) and model-speech playback (§5.10).
 * Requires RECORD_AUDIO to already be granted and the process to be in a microphone FGS.
 */
class AudioEngine(private val gain: () -> Float = { DEFAULT_GAIN }) : AudioIO {
    private val micFlow = MutableSharedFlow<ByteArray>(extraBufferCapacity = 16)
    override val micFrames: Flow<ByteArray> = micFlow

    private val _micLevel = MutableStateFlow(0f)
    override val micLevel: StateFlow<Float> = _micLevel
    private val _speakerLevel = MutableStateFlow(0f)
    override val speakerLevel: StateFlow<Float> = _speakerLevel

    private var scope: CoroutineScope? = null
    private var record: AudioRecord? = null
    private var track: AudioTrack? = null
    private val effects = mutableListOf<android.media.audiofx.AudioEffect>()
    private var playQueue = Channel<ByteArray>(Channel.UNLIMITED)
    private var playJob: Job? = null

    @Volatile private var generation = 0

    @Volatile private var playingUntil = 0L

    override val playbackRemainingMs: Long get() = (playingUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0)

    @SuppressLint("MissingPermission")
    @Synchronized
    override fun start() {
        if (scope != null) return
        val s = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = s

        val minRec = AudioRecord.getMinBufferSize(MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MIC_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minRec, FRAME_BYTES * 4)
        )
        check(rec.state == AudioRecord.STATE_INITIALIZED) { "AudioRecord failed to initialise" }
        record = rec
        if (AcousticEchoCanceler.isAvailable()) {
            AcousticEchoCanceler.create(rec.audioSessionId)?.also {
                it.enabled = true
                effects += it
            }
        }
        if (NoiseSuppressor.isAvailable()) {
            NoiseSuppressor.create(rec.audioSessionId)?.also {
                it.enabled = true
                effects += it
            }
        }
        if (AutomaticGainControl.isAvailable()) {
            AutomaticGainControl.create(rec.audioSessionId)?.also {
                it.enabled = true
                effects += it
            }
        }

        val minPlay = AudioTrack.getMinBufferSize(PLAY_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val trk = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(PLAY_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            // ~100 ms of 24 kHz PCM16 (4800 bytes), at least the platform minimum.
            .setBufferSizeInBytes(maxOf(minPlay, PLAY_RATE / 10 * 2))
            .build()
        track = trk
        trk.play()
        rec.startRecording()

        s.launch {
            val buf = ByteArray(FRAME_BYTES)
            while (isActive) {
                var read = 0
                while (read < FRAME_BYTES && isActive) {
                    val n = rec.read(buf, read, FRAME_BYTES - read)
                    if (n <= 0) return@launch
                    read += n
                }
                _micLevel.value = smooth(_micLevel.value, Pcm.level(buf))
                micFlow.tryEmit(buf.copyOf())
            }
        }
        playJob = s.launch {
            for (chunk in playQueue) {
                val louder = Pcm.amplify(chunk, gain())
                _speakerLevel.value = smooth(_speakerLevel.value, Pcm.level(louder))
                // Small slices so a flush drops the rest of this chunk instead of playing it.
                val gen = generation
                var off = 0
                while (off < louder.size && gen == generation) {
                    val n = trk.write(louder, off, minOf(SLICE_BYTES, louder.size - off))
                    if (n <= 0) break
                    off += n
                }
            }
        }
    }

    override fun play(pcm: ByteArray) {
        playingUntil = maxOf(playingUntil, SystemClock.elapsedRealtime()) + pcm.size * 1000L / (PLAY_RATE * 2)
        playQueue.trySend(pcm)
    }

    @Synchronized
    override fun flush() {
        val trk = track ?: return
        generation++
        playingUntil = 0
        // Drain not-yet-written chunks, then drop what the hardware has buffered.
        while (playQueue.tryReceive().isSuccess) { /* discard */ }
        trk.pause()
        trk.flush()
        trk.play()
        _speakerLevel.value = 0f
    }

    @Synchronized
    override fun stop() {
        generation++
        playingUntil = 0
        scope?.cancel()
        scope = null
        playJob = null
        playQueue.close()
        playQueue = Channel(Channel.UNLIMITED)
        runCatching { record?.stop() }
        record?.release()
        record = null
        effects.forEach { it.release() }
        effects.clear()
        runCatching { track?.stop() }
        track?.release()
        track = null
        _micLevel.value = 0f
        _speakerLevel.value = 0f
    }

    private fun smooth(prev: Float, next: Float) = if (next > prev) next else prev * 0.8f + next * 0.2f

    companion object {
        const val MIC_RATE = 16_000
        const val PLAY_RATE = 24_000
        private const val SLICE_BYTES = PLAY_RATE / 50 * 2 // 20 ms
        const val FRAME_BYTES = MIC_RATE / 10 * 2 // 100 ms

        /** Soft-limited playback boost so the voice is clearly louder on phone speakers. */
        const val DEFAULT_GAIN = 2.5f
        const val MAX_GAIN = 5f
    }
}
