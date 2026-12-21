package com.maxos.app.live

import com.maxos.app.core.DiagLog
import java.io.IOException
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/** A failure that retrying won't fix (bad key, rejected setup). */
class FatalLiveException(message: String, val aboutVoice: Boolean = false) : IOException(message)

/** Gemini Live 1 over the BidiGenerateContent WebSocket (§3). */
class Live1BidiBackend(
    private val client: OkHttpClient,
    private val apiKey: String,
    private val config: LiveConfig,
    private val scope: CoroutineScope,
    private val url: String = URL,
    private val maxAttempts: Int = 12,
    private val setupTimeoutMs: Long = 15_000,
    /** Raw server frames, for capturing wire samples in tests. */
    private val onRawFrame: ((String) -> Unit)? = null,
    private val fallbackContext: () -> String? = { null }
) : LiveBackend {
    private inner class Conn : WebSocketListener() {
        val ready = CompletableDeferred<Unit>()
        lateinit var socket: WebSocket

        override fun onOpen(webSocket: WebSocket, response: Response) {
            val resume = handle
            val context = if (resume == null) fallbackContext() else null
            val setupConfig = if (context == null) config else config.copy(systemInstruction = "${config.systemInstruction}\n\n$context")
            val setup = WireCodec.setup(setupConfig, resume, config.voices[voiceIndex])
            DiagLog.log { WireCodec.describeSetup(setup) }
            webSocket.send(setup)
        }

        override fun onMessage(webSocket: WebSocket, text: String) = onFrame(this, text)
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = onFrame(this, bytes.utf8())

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            DiagLog.log { "closed $code" }
            val fatal = code == 1007 || code == 1008
            val error = when {
                "quota" in reason -> FatalLiveException("Your service key has no quota left right now. Try again later, or check your plan with the key's provider.")

                // The server's own words can name the provider, so they aren't shown.
                fatal -> FatalLiveException(if (KEY_PROBLEM.containsMatchIn(reason)) BAD_KEY else "The voice service refused the conversation ($code).", aboutVoice = "voice" in reason.lowercase())

                else -> IOException("The voice service closed the connection ($code).")
            }
            dropped(this, error)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            val code = response?.code
            DiagLog.log { "connection failed http=$code ${t.javaClass.simpleName}" }
            val err = when (code) {
                400, 401, 403, 404 -> FatalLiveException("$BAD_KEY (HTTP $code)")
                else -> IOException("Can't reach the voice service. Check your internet connection.", t)
            }
            dropped(this, err)
        }
    }

    private val out = Channel<LiveEvent>(Channel.UNLIMITED)
    override val events: Flow<LiveEvent> = out.receiveAsFlow()

    private val lock = Any()

    @Volatile private var current: Conn? = null

    @Volatile private var handle: String? = config.resumeHandle

    /** The latest resumption handle, for the conversation store (A7). */
    val resumptionHandle: String? get() = handle

    @Volatile private var closed = false

    @Volatile private var voiceIndex = 0
    private var recovery: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)

    override suspend fun connect() {
        val c = openWithAnyVoice()
        synchronized(lock) { current = c }
    }

    private suspend fun openWithAnyVoice(): Conn {
        while (true) {
            try {
                return open()
            } catch (e: FatalLiveException) {
                if (handle != null && !e.aboutVoice) {
                    handle = null
                    continue
                }
                if (!e.aboutVoice || voiceIndex == config.voices.lastIndex) throw e
                voiceIndex++
            }
        }
    }

    private suspend fun open(): Conn {
        val conn = Conn()
        // Header, never the URL, so the key can't end up in logs.
        val request = Request.Builder().url(url).header("x-goog-api-key", apiKey).build()
        conn.socket = client.newWebSocket(request, conn)
        try {
            withTimeoutOrNull(setupTimeoutMs) { conn.ready.await() } ?: throw IOException("The voice service did not answer")
        } catch (t: Throwable) {
            conn.socket.cancel()
            throw t
        }
        return conn
    }

    private fun onFrame(conn: Conn, text: String) {
        onRawFrame?.invoke(text)
        val f = runCatching { WireCodec.parse(text) }.getOrNull() ?: return
        if (f.setupComplete) DiagLog.log { "setup ok" }
        if (f.setupComplete) conn.ready.complete(Unit)
        if (conn !== current && current != null) return // already handed over
        f.newHandle?.let { handle = it }
        f.events.forEach { out.trySend(it) }
        if (f.goAway) recover(handover = true)
    }

    private fun dropped(conn: Conn, cause: IOException) {
        if (conn.ready.completeExceptionally(cause)) return // failed during setup; open() reports it
        if (closed || conn !== current) return
        recover(handover = false)
    }

    /**
     * Replaces the connection. On a planned handover the old socket keeps working until the new
     * one is ready; after a drop the user is told we're reconnecting.
     */
    private fun recover(handover: Boolean) = synchronized(lock) {
        if (closed) return@synchronized
        if (recovery?.isActive == true) {
            if (!handover) out.trySend(LiveEvent.Reconnecting)
            return@synchronized
        }
        recovery = scope.launch {
            if (!handover) out.trySend(LiveEvent.Reconnecting)
            var resumed = handle != null
            var wait = 250L
            var last: Throwable? = null
            repeat(maxAttempts) { attempt ->
                if (attempt > 0) {
                    withTimeoutOrNull(wait + Random.nextLong(wait / 2 + 1)) { wake.receive() }
                    wait = (wait * 2).coerceAtMost(10_000)
                }
                try {
                    val next = open()
                    val old = synchronized(lock) { current.also { current = next } }
                    if (closed) {
                        next.socket.cancel()
                        return@launch
                    }
                    old?.socket?.close(1000, null)
                    out.trySend(LiveEvent.Reconnected(resumed))
                    return@launch
                } catch (e: CancellationException) {
                    throw e
                } catch (e: FatalLiveException) {
                    last = e
                    // A stale resumption handle looks like this: try once more from scratch.
                    if (handle == null) {
                        out.trySend(LiveEvent.Closed(e.message, true))
                        return@launch
                    }
                    handle = null
                    resumed = false
                } catch (e: Exception) {
                    last = e
                }
            }
            out.trySend(LiveEvent.Closed(last?.message ?: "Connection lost", true))
        }
    }

    override fun retryNow() {
        wake.trySend(Unit)
    }

    private fun send(s: String) {
        current?.socket?.send(s)
    }

    override fun sendAudio(pcm: ByteArray) = send(WireCodec.audio(pcm))
    override fun sendText(text: String, turnComplete: Boolean) = send(WireCodec.text(text, turnComplete))
    override fun sendImage(jpeg: ByteArray) = send(WireCodec.image(jpeg))
    override fun sendToolResponse(id: String, name: String, response: JsonObject) = send(WireCodec.toolResponse(id, name, response))

    override fun close() {
        closed = true
        synchronized(lock) {
            recovery?.cancel()
            current?.socket?.close(1000, null)
            current = null
        }
    }

    companion object {
        private const val BAD_KEY = "The service key was refused. Check it in Settings."
        private val KEY_PROBLEM = Regex("(?i)api.?key")
        const val URL = "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
    }
}
