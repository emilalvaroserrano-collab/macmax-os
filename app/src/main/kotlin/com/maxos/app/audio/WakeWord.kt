package com.maxos.app.audio

import android.annotation.SuppressLint
import android.content.res.AssetManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import kotlin.concurrent.thread
import kotlin.math.sqrt

/** Spots "Max", "Maxie", "Hey Max" and "Hey Maxie" on the device. Not thread-safe. */
class WakeDetector(assets: AssetManager) {
    private val spotter = KeywordSpotter(
        assets,
        KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = AudioEngine.MIC_RATE, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig("wake/encoder.onnx", "wake/decoder.onnx", "wake/joiner.onnx"),
                tokens = "wake/tokens.txt",
                numThreads = 1
            ),
            keywordsFile = "wake/keywords.txt",
            // Waits a moment after the word, so "maximum" doesn't count as "Max".
            numTrailingBlanks = 3
        )
    )
    private val stream = spotter.createStream("")
    private val recent = ArrayDeque<Float>()

    /** Feeds 16 kHz samples; returns the keyword if the user just called Max. */
    fun feed(samples: FloatArray): String? {
        samples.forEach(recent::addLast)
        while (recent.size > LOOK_BACK) recent.removeFirst()
        stream.acceptWaveform(samples, AudioEngine.MIC_RATE)
        var heard: String? = null
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            val word = spotter.getResult(stream).keyword
            if (word.isNotEmpty()) {
                spotter.reset(stream)
                if (word != "MAX" || startsSentence(recent.toFloatArray())) heard = word
            }
        }
        return heard
    }

    fun release() {
        stream.release()
        spotter.release()
    }

    private companion object {
        const val LOOK_BACK = AudioEngine.MIC_RATE * 14 / 10
    }
}

/**
 * True if [tail], which ends in a spotted word, has a pause before its loudest part. It tells
 * "Max, open YouTube" from "my friend Max is coming".
 */
fun startsSentence(tail: FloatArray): Boolean {
    val rms = FloatArray(tail.size / WINDOW) { w ->
        var sum = 0f
        for (i in w * WINDOW until (w + 1) * WINDOW) sum += tail[i] * tail[i]
        sqrt(sum / WINDOW)
    }
    val peak = rms.indices.maxByOrNull { rms[it] } ?: return false
    val quiet = rms[peak] * 0.1f
    return (0 until peak - 2).any { rms[it] < quiet && rms[it + 1] < quiet && rms[it + 2] < quiet }
}

private const val WINDOW = 800 // 50 ms

/**
 * Listens for the wake word until [finish]. Audio stays in memory on this phone. After a hit it
 * keeps the words that follow, so a request said in the same breath isn't lost while connecting.
 */
class WakeListener(private val assets: AssetManager, private val onWake: () -> Unit) {
    private val kept = ArrayDeque<ByteArray>()

    @Volatile private var running = true

    @Volatile private var awake = false
    private val worker = thread(name = "wake-word") { run() }

    /** Stops listening and frees the mic. Returns what was said from the wake word on, if it was heard. */
    fun finish(): List<ByteArray> {
        running = false
        worker.join(JOIN_MS)
        return synchronized(kept) { if (awake) kept.toList() else emptyList() }
    }

    private fun run() {
        val detector = WakeDetector(assets)
        try {
            while (running) {
                runCatching { record(detector) }
                // Another app may hold the mic; try again shortly.
                var waited = 0
                while (running && waited++ < 20) Thread.sleep(100)
            }
        } finally {
            detector.release()
        }
    }

    @SuppressLint("MissingPermission")
    private fun record(detector: WakeDetector) {
        val min = AudioRecord.getMinBufferSize(AudioEngine.MIC_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            AudioEngine.MIC_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(min, AudioEngine.FRAME_BYTES * 10)
        )
        try {
            if (rec.state != AudioRecord.STATE_INITIALIZED) return
            rec.startRecording()
            while (running) {
                val frame = ByteArray(AudioEngine.FRAME_BYTES)
                var read = 0
                while (read < frame.size) {
                    val n = rec.read(frame, read, frame.size - read)
                    if (n <= 0) return
                    read += n
                }
                synchronized(kept) {
                    kept.addLast(frame)
                    while (kept.size > if (awake) MAX_FRAMES else BEFORE_FRAMES) kept.removeFirst()
                }
                if (!awake && detector.feed(Pcm.toFloats(frame)) != null) {
                    awake = true
                    onWake()
                }
            }
        } finally {
            rec.release()
        }
    }

    private companion object {
        const val JOIN_MS = 1_000L
        const val BEFORE_FRAMES = 16 // 1.6 s: the wake word itself
        const val MAX_FRAMES = 150 // 15 s
    }
}
