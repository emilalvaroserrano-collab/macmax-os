package com.maxos.app.live

import com.maxos.app.agent.ToolDeclarations
import com.maxos.app.agent.ToolResult
import com.maxos.app.coworkers.GeminiTextBrain
import com.maxos.app.voice.Voice
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Talks to the real API. Skipped unless MAXOS_KEY_FILE is set; costs a few cents at most. */
class RealGeminiTest {
    private val key by lazy { File(System.getenv("MAXOS_KEY_FILE")).readText().trim() }
    private val client = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()

    @Before
    fun onlyWhenAsked() = assumeTrue(System.getenv("MAXOS_KEY_FILE") != null)

    /** Three parallel sessions with recorded speech (16 kHz WAV in MAXOS_WAV); details in matrix.txt. */
    @Test
    fun spokenRequestBecomesAToolCall() = runBlocking {
        val base = LiveConfig(systemInstruction = systemInstruction(Voice.DEFAULT, com.maxos.app.storage.ControlMode.APPROVAL.instruction), functionDeclarations = ToolDeclarations.array)
        val cases = listOf(base, base, base)
        val results = cases.map { c -> async(Dispatchers.Default) { runCase(c) } }.map { it.await() }
        File(System.getenv("MAXOS_OUT"), "matrix.txt").writeText(results.joinToString("\n"))
        assertTrue(results.all { "TOOL " in it })
    }

    private suspend fun runCase(c: LiveConfig): String {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val log = ConcurrentLinkedQueue<String>()
        val b = Live1BidiBackend(client, key, c, scope, maxAttempts = 1)
        val wav = File(System.getenv("MAXOS_WAV")).readBytes()
        val speech = wav.copyOfRange(wav.size % 2 + 44, wav.size)
        val spokenMs = speech.size / 32
        try {
            b.connect()
            val t0 = System.currentTimeMillis()
            fun note(s: String) = log.add("  ${System.currentTimeMillis() - t0 - spokenMs}ms $s")
            scope.launch {
                var audio = false
                b.events.collect { e ->
                    when (e) {
                        is LiveEvent.AudioChunk -> if (!audio) note("first audio").also { audio = true }

                        is LiveEvent.UsageUpdate -> Unit

                        is LiveEvent.ToolCalls -> e.calls.forEach {
                            note("TOOL ${it.name} ${it.args}")
                            val screen = if (it.name == "open_app") SETTINGS else HOME
                            b.sendToolResponse(it.id, it.name, ToolResult.done("Done.", screenAfter = screen).toJson())
                        }

                        else -> note(e.toString())
                    }
                }
            }
            val pcm = speech + ByteArray(32_000 * 22)
            for (i in pcm.indices step 3_200) {
                b.sendAudio(pcm.copyOfRange(i, minOf(i + 3_200, pcm.size)))
                delay(100)
            }
        } catch (e: Exception) {
            log.add("  ERROR ${e.message}")
        } finally {
            b.close()
            scope.cancel()
        }
        return "## ${c.model} thinking=${c.thinkingLevel} search=${c.googleSearch}\n" + log.joinToString("\n")
    }

    @Test
    fun plannerReturnsAnAction() = runBlocking {
        val reply = GeminiTextBrain(client, key).decide(
            "Reply with one JSON object {\"action\":\"tap\",\"target\":\"<id>\"}. GOAL: open Wi-Fi. SCREEN: n1 btn \"Bluetooth\" clk, n2 btn \"Wi-Fi\" clk",
            null
        )
        File(System.getenv("MAXOS_OUT"), "planner.txt").writeText(reply)
        assertTrue(reply, "n2" in reply)
    }

    private companion object {
        const val HOME = "APP com.google.android.apps.nexuslauncher\nn1 btn \"Chrome\" clk\nn2 btn \"Phone\" clk"
        const val SETTINGS = "APP com.android.settings\nn1 btn \"Search Settings\" clk\nn2 btn \"Network & internet\" clk"
    }
}
