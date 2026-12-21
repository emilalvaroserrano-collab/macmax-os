package com.maxos.app.brains

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BrainsTest {
    private val disk = mutableMapOf<String, String?>()
    private var now = 1_000L
    private val free = ModelInfo("free-1", "openrouter", true, 0.0)
    private val paid = ModelInfo("paid-1", "openai", false, 5.0)

    @Test fun paidModelsAreUnapprovedByDefault() {
        val list = ApprovalChecklist(disk::get, disk::set)
        assertTrue(list.isApproved(free))
        assertFalse(list.isApproved(paid))
        list.approve("paid-1")
        assertTrue(list.isApproved(paid))
        list.setAutoFree(false)
        assertFalse(list.isApproved(free))
    }

    @Test fun rotationDetectsQuotaAndCapsSwitches() {
        val rotator = ModelRotator({ listOf(free, paid) }, { now }, cooldownMs = 1_000)
        assertTrue(rotator.isQuotaError(429, ""))
        assertTrue(rotator.isQuotaError(200, "free tier daily cap"))
        assertFalse(rotator.isQuotaError(200, "ok"))
        assertEquals("paid-1", rotator.nextAfter("free-1 quota")?.id)
        assertTrue(rotator.cooldowns().containsKey("free-1"))
        now += 1_001
        assertEquals("free-1", rotator.ready().first().id)
        repeat(5) { rotator.noteSwitch() }
        assertFalse(rotator.canSwitch())
    }

    private lateinit var server: MockWebServer
    private lateinit var client: OpenCodeClient

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        client = OpenCodeClient(OkHttpClient(), { "secret" }, server.url("/").toString().trimEnd('/'))
    }

    @After fun tearDown() = server.close()

    @Test fun healthModelsAndBasicAuth() = runTest {
        server.enqueue(MockResponse(body = """{"healthy":true,"version":"2.2.2"}"""))
        assertTrue(client.health()["healthy"].toString().contains("true"))
        assertEquals("Basic b3BlbmNvZGU6c2VjcmV0", server.takeRequest().headers["Authorization"])

        server.enqueue(MockResponse(body = """{"providers":{"openrouter":{"models":[{"id":"m1","pricing":{"prompt":"0","completion":"0"}},{"id":"m2","pricing":{"prompt":"1","completion":"2"}}]}}}"""))
        val models = client.models()
        assertEquals(2, models.size)
        assertTrue(models.first { it.id == "m1" }.free)
        assertFalse(models.first { it.id == "m2" }.free)
    }

    @Test fun relayUsesToolLessAgentAndNamedModel() = runTest {
        server.enqueue(MockResponse(body = """{"id":"s1"}"""))
        server.enqueue(MockResponse(body = """{"text":"answer"}"""))
        assertEquals("answer", client.relay("hello", "m1"))
        val first = server.takeRequest().body!!.utf8()
        assertTrue(first.contains("max-relay"))
        assertTrue(first.contains("m1"))
        val second = server.takeRequest().url.encodedPath
        assertTrue(second.contains("/session/s1/prompt"))
    }
}
