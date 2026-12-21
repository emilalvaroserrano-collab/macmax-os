package com.maxos.app.live

import com.maxos.app.agent.ToolDeclarations
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class Live1BidiBackendTest {
    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sockets = Channel<WebSocket>(Channel.UNLIMITED)
    private val received = Channel<String>(Channel.UNLIMITED)
    private lateinit var backend: Live1BidiBackend

    private fun accept() = server.enqueue(
        MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                sockets.trySend(webSocket)
            }
            override fun onMessage(webSocket: WebSocket, text: String) {
                received.trySend(text)
                if (text.startsWith("""{"setup"""")) webSocket.send("""{"setupComplete":{}}""")
            }
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }
        }).build()
    )

    @Before fun setUp() {
        server.start()
        backend = Live1BidiBackend(
            client,
            "test-key",
            LiveConfig(systemInstruction = "x", functionDeclarations = ToolDeclarations.array),
            scope,
            url = server.url("/live").toString(),
            setupTimeoutMs = 3_000
        )
    }

    @After fun tearDown() {
        backend.close()
        scope.cancel()
        client.dispatcher.executorService.shutdown()
        server.close()
    }

    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(10_000, block) }

    @Test fun keyGoesInTheHeaderNotTheUrl() = test {
        accept()
        backend.connect()
        val req = server.takeRequest()
        assertEquals("test-key", req.headers["x-goog-api-key"])
        assertFalse(req.url.toString().contains("test-key"))
    }

    @Test fun rejectedSavedHandleRetriesWithLocalContext() = test {
        server.enqueue(
            MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    received.trySend(text)
                    webSocket.close(1008, "expired handle")
                }
            }).build()
        )
        accept()
        backend = Live1BidiBackend(
            client,
            "test-key",
            LiveConfig(systemInstruction = "x", functionDeclarations = ToolDeclarations.array, resumeHandle = "old-handle"),
            scope,
            url = server.url("/live").toString(),
            fallbackContext = { "local context" }
        )
        backend.connect()
        val first = received.receive()
        val second = received.receive()
        assertTrue(first.contains("old-handle"))
        assertFalse(first.contains("local context"))
        assertFalse(second.contains("old-handle"))
        assertTrue(second.contains("local context"))
    }

    @Test fun goAwayHandsOverWithoutInterrupting() = test {
        accept()
        accept()
        backend.connect()
        received.receive()
        sockets.receive().run {
            send("""{"sessionResumptionUpdate":{"newHandle":"h1","resumable":true}}""")
            send("""{"goAway":{"timeLeft":"50s"}}""")
        }
        assertEquals(LiveEvent.Reconnected(true), backend.events.first())
        assertTrue(received.receive().contains(""""handle":"h1""""))
        backend.sendText("hello")
        assertTrue(received.receive().contains("hello"))
    }

    @Test fun dropReconnectsAndResumes() = test {
        accept()
        accept()
        backend.connect()
        received.receive()
        sockets.receive().run {
            send("""{"sessionResumptionUpdate":{"newHandle":"h2","resumable":true}}""")
            send("""{"serverContent":{"turnComplete":true}}""")
            assertEquals(LiveEvent.TurnComplete, backend.events.first())
            close(1011, "server error")
        }
        assertEquals(LiveEvent.Reconnecting, backend.events.first())
        assertEquals(LiveEvent.Reconnected(true), backend.events.first())
        assertTrue(received.receive().contains(""""handle":"h2""""))
    }

    @Test fun badKeyFailsImmediately() = test {
        server.enqueue(MockResponse(code = 403))
        val e = runCatching { backend.connect() }.exceptionOrNull()
        assertTrue(e is FatalLiveException)
        assertFalse(e!!.message!!.contains("test-key"))
    }

    @Test fun unknownVoiceFallsBackToTheNextOne() = test {
        server.enqueue(
            MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    webSocket.close(1007, "Requested voice is not available")
                }
            }).build()
        )
        accept()
        backend.connect()
        assertTrue(received.receive().contains("\"voiceName\":\"Zephyr\""))
    }

    @Test fun refusalsDontRepeatTheServersWords() = test {
        server.enqueue(
            MockResponse.Builder().webSocketUpgrade(object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    webSocket.close(1008, "models/gemini-x is not found")
                }
            }).build()
        )
        val e = runCatching { backend.connect() }.exceptionOrNull()
        assertFalse(e!!.message!!.contains("gemini"))
    }
}
