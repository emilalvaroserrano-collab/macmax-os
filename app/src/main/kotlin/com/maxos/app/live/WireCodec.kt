package com.maxos.app.live

import com.maxos.app.agent.ToolCall
import com.maxos.app.agent.Usage
import com.maxos.app.voice.Voice
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

data class LiveConfig(
    val model: String = "models/gemini-live-1",
    /** Tried in order until the model accepts one. */
    val voices: List<String> = Voice.DEFAULT.providerVoiceIds,
    /**
     * MINIMAL on purpose: with LOW or HIGH, Live 1 moved tool calls to the background and, in tests
     * with real speech, never sent them. Long reasoning belongs to the Operator.
     */
    val thinkingLevel: String? = "MINIMAL",
    val googleSearch: Boolean = true,
    val systemInstruction: String,
    val functionDeclarations: JsonArray,
    /** A saved resumption handle: the model keeps its own context if it is still valid (A7). */
    val resumeHandle: String? = null
)

/** One decoded server frame. Several fields can be present at once. */
data class ServerFrame(
    val setupComplete: Boolean = false,
    val events: List<LiveEvent> = emptyList(),
    val goAway: Boolean = false,
    val newHandle: String? = null
)

/**
 * BidiGenerateContent JSON (§1). Written from the published API reference, NOT from captured
 * frames: check against docs/wire/ once captures exist.
 */
object WireCodec {
    private val json = Json { ignoreUnknownKeys = true }

    fun setup(c: LiveConfig, handle: String?, voice: String = c.voices.first()): String = buildJsonObject {
        putJsonObject("setup") {
            put("model", c.model)
            putJsonObject("generationConfig") {
                putJsonArray("responseModalities") { add("AUDIO") }
                put("mediaResolution", "MEDIA_RESOLUTION_MEDIUM")
                c.thinkingLevel?.let { level -> putJsonObject("thinkingConfig") { put("thinkingLevel", level) } }
                putJsonObject("speechConfig") {
                    putJsonObject("voiceConfig") { putJsonObject("prebuiltVoiceConfig") { put("voiceName", voice) } }
                }
            }
            putJsonObject("systemInstruction") {
                putJsonArray("parts") { addJsonObject { put("text", c.systemInstruction) } }
            }
            putJsonArray("tools") {
                if (c.googleSearch) addJsonObject { putJsonObject("googleSearch") {} }
                addJsonObject {
                    putJsonArray("functionDeclarations") {
                        c.functionDeclarations.forEach { d ->
                            // The default is NON_BLOCKING, which lets the model talk as if the action already worked.
                            add(JsonObject((d as JsonObject) + ("behavior" to JsonPrimitive("BLOCKING"))))
                        }
                    }
                }
            }
            putJsonObject("contextWindowCompression") {
                put("triggerTokens", 104_857)
                putJsonObject("slidingWindow") { put("targetTokens", 52_428) }
            }
            putJsonObject("sessionResumption") { handle?.let { put("handle", it) } }
            putJsonObject("inputAudioTranscription") {}
            putJsonObject("outputAudioTranscription") {}
        }
    }.toString()

    /** Model, voice, thinking level and tool names of a setup frame, read back from the frame itself. */
    fun describeSetup(frame: String): String {
        val s = (json.parseToJsonElement(frame) as JsonObject).obj("setup") ?: return "setup: none"
        val g = s.obj("generationConfig")
        val names = toolNames(frame)
        val voice = g?.obj("speechConfig")?.obj("voiceConfig")?.obj("prebuiltVoiceConfig")?.string("voiceName")
        return "setup model=${s.string("model")} voice=$voice thinking=${g?.obj("thinkingConfig")?.string("thinkingLevel")} tools=${names.size} $names"
    }

    fun toolNames(setupFrame: String): List<String> = (json.parseToJsonElement(setupFrame) as JsonObject).obj("setup")?.array("tools").orEmpty()
        .flatMap { (it as JsonObject).array("functionDeclarations").orEmpty() }
        .mapNotNull { (it as JsonObject).string("name") }

    fun audio(pcm: ByteArray) = realtime("audio", "audio/pcm;rate=16000", pcm)
    fun image(jpeg: ByteArray) = realtime("video", "image/jpeg", jpeg)

    private fun realtime(field: String, mime: String, bytes: ByteArray) = buildJsonObject {
        putJsonObject("realtimeInput") {
            putJsonObject(field) {
                put("mimeType", mime)
                put("data", Base64.getEncoder().encodeToString(bytes))
            }
        }
    }.toString()

    fun text(text: String, turnComplete: Boolean = true): String = buildJsonObject {
        putJsonObject("clientContent") {
            putJsonArray("turns") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") { addJsonObject { put("text", text) } }
                }
            }
            put("turnComplete", turnComplete)
        }
    }.toString()

    fun toolResponse(id: String, name: String, response: JsonObject): String = buildJsonObject {
        putJsonObject("toolResponse") {
            putJsonArray("functionResponses") {
                addJsonObject {
                    put("id", id)
                    put("name", name)
                    put("response", response)
                }
            }
        }
    }.toString()

    fun parse(frame: String): ServerFrame {
        val root = json.parseToJsonElement(frame) as? JsonObject ?: return ServerFrame()
        val events = ArrayList<LiveEvent>()

        root.obj("serverContent")?.let { sc ->
            // Interrupt first: anything in the same frame belongs to what follows it.
            if (sc.flag("interrupted")) events += LiveEvent.Interrupted
            sc.obj("inputTranscription")?.string("text")?.let { events += LiveEvent.InputTranscript(it) }
            sc.obj("modelTurn")?.array("parts")?.forEach { part ->
                val data = (part as? JsonObject)?.obj("inlineData") ?: return@forEach
                if (data.string("mimeType")?.startsWith("audio/") != false) {
                    data.string("data")?.let { events += LiveEvent.AudioChunk(Base64.getDecoder().decode(it)) }
                }
            }
            sc.obj("outputTranscription")?.string("text")?.let { events += LiveEvent.OutputTranscript(it) }
            if (sc.flag("turnComplete")) events += LiveEvent.TurnComplete
        }
        root.obj("toolCall")?.array("functionCalls")?.mapNotNull { e ->
            val c = e as? JsonObject ?: return@mapNotNull null
            ToolCall(c.string("id").orEmpty(), c.string("name") ?: return@mapNotNull null, c.obj("args") ?: JsonObject(emptyMap()))
        }?.takeIf { it.isNotEmpty() }?.let { events += LiveEvent.ToolCalls(it) }
        root.obj("toolCallCancellation")?.array("ids")?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            ?.let { events += LiveEvent.ToolCancelled(it) }
        root.obj("usageMetadata")?.let { events += LiveEvent.UsageUpdate(usage(it)) }

        return ServerFrame(
            setupComplete = "setupComplete" in root,
            events = events,
            goAway = "goAway" in root,
            newHandle = root.obj("sessionResumptionUpdate")
                ?.takeIf { it.flag("resumable") }?.string("newHandle")?.takeIf { it.isNotEmpty() }
        )
    }

    private fun usage(u: JsonObject): Usage {
        fun count(field: String, modality: String) = u.array(field).orEmpty().sumOf { e ->
            val o = e as? JsonObject
            if (o?.string("modality") == modality) (o["tokenCount"] as? JsonPrimitive)?.longOrNull ?: 0L else 0L
        }
        val thoughts = (u["thoughtsTokenCount"] as? JsonPrimitive)?.longOrNull ?: 0L
        return Usage(
            audioInTokens = count("promptTokensDetails", "AUDIO"),
            audioOutTokens = count("responseTokensDetails", "AUDIO"),
            videoInTokens = count("promptTokensDetails", "VIDEO") + count("promptTokensDetails", "IMAGE"),
            textInTokens = count("promptTokensDetails", "TEXT"),
            textOutTokens = count("responseTokensDetails", "TEXT") + thoughts
        )
    }

    private fun JsonObject.obj(k: String) = this[k] as? JsonObject
    private fun JsonObject.array(k: String): List<JsonElement>? = this[k] as? JsonArray
    private fun JsonObject.string(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.flag(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull == true
}
