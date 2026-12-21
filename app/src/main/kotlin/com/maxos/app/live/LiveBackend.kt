package com.maxos.app.live

import com.maxos.app.agent.ToolCall
import com.maxos.app.agent.Usage
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject

/** Transport-independent events from the voice model. */
sealed interface LiveEvent {
    /** 24 kHz mono PCM16 model speech. */
    class AudioChunk(val pcm: ByteArray) : LiveEvent
    data class InputTranscript(val text: String) : LiveEvent
    data class OutputTranscript(val text: String) : LiveEvent
    data object Interrupted : LiveEvent
    data object TurnComplete : LiveEvent
    data class ToolCalls(val calls: List<ToolCall>) : LiveEvent
    data class ToolCancelled(val ids: List<String>) : LiveEvent
    data class UsageUpdate(val usage: Usage) : LiveEvent
    data object Reconnecting : LiveEvent

    /** [resumed] is false when the server forgot the conversation and a fresh one was started. */
    data class Reconnected(val resumed: Boolean) : LiveEvent
    data class Closed(val reason: String?, val error: Boolean) : LiveEvent
}

/** Swappable transport (Live1Bidi | Live1Interactions | Duplex), see D5. */
interface LiveBackend {
    val events: Flow<LiveEvent>

    /** Returns once the model is ready; throws if it can't be reached. */
    suspend fun connect()

    /** 16 kHz mono PCM16. */
    fun sendAudio(pcm: ByteArray)
    fun sendText(text: String, turnComplete: Boolean = true)
    fun sendImage(jpeg: ByteArray)
    fun sendToolResponse(id: String, name: String, response: JsonObject)

    /** Network came back: retry immediately instead of waiting out the backoff. */
    fun retryNow() = Unit
    fun close()
}
