package com.maxos.app.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.maxos.app.R
import com.maxos.app.agent.AgentTools
import com.maxos.app.agent.SafetyGuard
import com.maxos.app.agent.ToolCall
import com.maxos.app.agent.ToolDeclarations
import com.maxos.app.audio.AudioEngine
import com.maxos.app.audio.Pcm
import com.maxos.app.audio.WakeDetector
import com.maxos.app.core.AgentStateHolder
import com.maxos.app.coworkers.GeminiTextBrain
import com.maxos.app.live.Live1BidiBackend
import com.maxos.app.live.LiveConfig
import com.maxos.app.live.LiveEvent
import com.maxos.app.live.systemInstruction
import com.maxos.app.service.phoneSkills
import com.maxos.app.skills.openActivity
import com.maxos.app.storage.AgentSettings
import com.maxos.app.storage.MemoryStore
import com.maxos.app.storage.SecureApiKeyStore
import com.maxos.app.storage.ThinkingStyle
import com.maxos.app.storage.routineStore
import com.maxos.app.voice.VoiceStore
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Debug builds only: run one tool without a model, via
 * `adb shell am broadcast -n com.maxos.app/.debug.ToolReceiver --es tool tap --es args <base64 json>`.
 * `--es said "yes"` feeds the user transcript. Results go to logcat tag MaxTool.
 */
class ToolReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val t = tools ?: create(context).also { tools = it }
        intent.getStringExtra("said")?.let(t::onUserSaid)
        intent.getStringExtra("wake")?.let { return testWake(context, File(context.getExternalFilesDir(null), it)) }
        intent.getStringExtra("chat")?.let { return chat(context, t, it) }
        intent.getStringExtra("plan")?.let { return plan(context, it) }
        intent.getStringExtra("clip")?.let { return makeClip(context, it) }
        val name = intent.getStringExtra("tool") ?: return
        val args = intent.getStringExtra("args")?.let { String(Base64.decode(it, Base64.DEFAULT)) } ?: "{}"
        scope.launch {
            val r = t.execute(ToolCall("adb", name, Json.parseToJsonElement(args).jsonObject))
            r.toJson().toString().chunked(3_000).forEach { Log.i("MaxTool", it) }
        }
    }

    /** `--es wake dir`: runs every WAV (16 kHz mono) in the app's external files/dir through the wake word detector. */
    private fun testWake(context: Context, dir: File) {
        thread {
            dir.listFiles().orEmpty().sorted().forEach { f ->
                val d = WakeDetector(context.assets)
                val pcm = ByteArray(16_000) + f.readBytes().drop(44).toByteArray() + ByteArray(32_000)
                val t0 = SystemClock.elapsedRealtime()
                val heard = pcm.toList().chunked(AudioEngine.FRAME_BYTES).mapNotNull { d.feed(Pcm.toFloats(it.toByteArray())) }
                Log.i("MaxTool", "wake ${f.name}: $heard ${SystemClock.elapsedRealtime() - t0}ms for ${pcm.size / 32}ms")
                d.release()
            }
            Log.i("MaxTool", "wake finished")
        }
    }

    /** `--es chat "hi|how are you"`: text turns with the real model, saved key, instruction and memory. A name ending in .wav is sent as speech, all at once. */
    private fun chat(context: Context, t: AgentTools, script: String) {
        val key = SecureApiKeyStore(context).get() ?: return
        val memory = MemoryStore.open(context)
        memory.beginSession()
        val voice = VoiceStore(context).selectedNow()
        val live = Live1BidiBackend(
            OkHttpClient(),
            key,
            LiveConfig(
                voices = voice.providerVoiceIds,
                thinkingLevel = if (AgentSettings(context).diagLowThinking) "LOW" else "MINIMAL",
                systemInstruction = systemInstruction(voice, com.maxos.app.storage.ControlMode.APPROVAL.instruction, memory.notes(), routineStore(context).all.map { it.name }),
                functionDeclarations = ToolDeclarations.array
            ),
            scope
        )
        Companion.live = live
        com.maxos.app.skills.CameraFeed.sink = live::sendImage
        val said = StringBuilder()
        val done = Channel<Unit>(Channel.UNLIMITED)
        scope.launch {
            runCatching { live.connect() }.onFailure { return@launch Unit.also { _ -> Log.i("MaxTool", "${it.message}\nchat finished") } }
            val job = launch {
                live.events.collect { e ->
                    when (e) {
                        is LiveEvent.OutputTranscript -> said.append(e.text)

                        is LiveEvent.InputTranscript -> Log.i("MaxTool", "heard: ${e.text}")

                        LiveEvent.TurnComplete -> done.trySend(Unit)

                        is LiveEvent.ToolCalls -> e.calls.forEach {
                            Log.i("MaxTool", "call: ${it.name} ${it.args}")
                            live.sendToolResponse(it.id, it.name, t.execute(it).toJson())
                        }

                        else -> Unit
                    }
                }
            }
            for (line in script.split("|")) {
                Log.i("MaxTool", "YOU: $line")
                if (line.endsWith(".wav")) {
                    (File(context.filesDir, line).readBytes().drop(44) + List(48_000) { 0.toByte() }).chunked(AudioEngine.FRAME_BYTES).forEach { live.sendAudio(it.toByteArray()) }
                } else {
                    live.sendText(line)
                    t.onUserSaid(line)
                }
                withTimeoutOrNull(25_000) { done.receive() }
                delay(1_500)
                Log.i("MaxTool", "MAX: $said")
                t.onMaxSaid(said.toString())
                said.clear()
            }
            job.cancel()
            live.close()
            Companion.live = null
            Log.i("MaxTool", "chat finished")
        }
    }

    /** `--es plan DEEP`: one planning step with the real text model at that thinking style. */
    private fun plan(context: Context, style: String) {
        val key = SecureApiKeyStore(context).get() ?: return
        scope.launch {
            val prompt = "Reply with one JSON object {\"action\":\"tap\",\"target\":\"<id>\"}. GOAL: open Wi-Fi. SCREEN: n1 btn \"Bluetooth\" clk, n2 btn \"Wi-Fi\" clk"
            val t0 = SystemClock.elapsedRealtime()
            val reply = runCatching { GeminiTextBrain(OkHttpClient(), key, style = { ThinkingStyle.valueOf(style) }).decide(prompt, null) }
            Log.i("MaxTool", "plan $style ${SystemClock.elapsedRealtime() - t0}ms $reply")
        }
    }

    /** `--es clip "Leda|kiara|Hi!"`: has that voice say the line into the app's external files/kiara.pcm (24 kHz mono), for the bundled voice previews. */
    private fun makeClip(context: Context, spec: String) {
        val (voice, file, line) = spec.split("|", limit = 3)
        val key = SecureApiKeyStore(context).get() ?: return
        thread {
            for (model in listOf("gemini-3.8-flash-tts", "gemini-3.8-flash-lite-tts", "gemini-3.1-flash-tts-preview")) {
                val body = buildJsonObject {
                    putJsonArray("contents") { addJsonObject { putJsonArray("parts") { addJsonObject { put("text", line) } } } }
                    putJsonObject("generationConfig") {
                        putJsonArray("responseModalities") { add("AUDIO") }
                        putJsonObject("speechConfig") { putJsonObject("voiceConfig") { putJsonObject("prebuiltVoiceConfig") { put("voiceName", voice) } } }
                    }
                }.toString()
                val request = Request.Builder().url("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
                    .header("x-goog-api-key", key).post(body.toRequestBody("application/json".toMediaType())).build()
                val text = runCatching { OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build().newCall(request).execute().use { "${it.code} ${it.body.string()}" } }.getOrElse { it.toString() }
                val audio = Regex("\"data\":\\s*\"([^\"]+)\"").find(text)?.groupValues?.get(1)
                if (audio == null) {
                    Log.i("MaxTool", "clip $file $model: ${text.take(400)}")
                    continue
                }
                File(context.getExternalFilesDir(null), "$file.pcm").writeBytes(Base64.decode(audio, Base64.DEFAULT))
                Log.i("MaxTool", "clip $file $model: ok")
                break
            }
            Log.i("MaxTool", "clip finished")
        }
    }

    private fun create(context: Context) = AgentTools(
        guard = SafetyGuard.fromJson(context.resources.openRawResource(R.raw.safety_rules).bufferedReader().use { it.readText() }),
        brain = { _, _ -> """{"action":"failed","summary":"no model in debug"}""" },
        clock = SystemClock::elapsedRealtime,
        scope = scope,
        state = AgentStateHolder.mutable,
        pushUpdate = { Log.i("MaxTool", "update: $it") },
        sendImage = { live?.sendImage(it) ?: Log.i("MaxTool", "image: ${it.size} bytes") },
        saveUsage = {},
        endSession = {},
        controlMode = { com.maxos.app.storage.AgentSettings(context).controlMode },
        memory = MemoryStore.open(context),
        skills = phoneSkills(context.applicationContext, sendImage = { live?.sendImage(it) ?: Log.i("MaxTool", "image: ${it.size} bytes") }),
        openCamera = { context.applicationContext.openActivity(Intent(context, com.maxos.app.ui.MainActivity::class.java)) }
    )

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        var tools: AgentTools? = null
        var live: Live1BidiBackend? = null
    }
}
