package com.maxos.app.coworkers

import com.maxos.app.storage.ThinkingStyle
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiTextBrainTest {
    @Test
    fun fallsBackWhenTheFirstModelIsOverloaded() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse(code = 503))
            server.enqueue(MockResponse(body = """{"candidates":[{"content":{"parts":[{"text":"hi"}]}}]}"""))
            server.start()
            val brain = GeminiTextBrain(OkHttpClient(), "k", listOf("big", "small"), baseUrl = server.url("/v1").toString())
            assertEquals("hi", brain.decide("x", null))
            assertEquals("/v1/models/big:generateContent", server.takeRequest().url.encodedPath)
            assertEquals("/v1/models/small:generateContent", server.takeRequest().url.encodedPath)
        }
    }

    @Test
    fun aFailedModelRestsForFiveMinutes() = runBlocking {
        MockWebServer().use { server ->
            val ok = MockResponse(body = """{"candidates":[{"content":{"parts":[{"text":"hi"}]}}]}""")
            server.enqueue(MockResponse(code = 503))
            repeat(3) { server.enqueue(ok) }
            server.start()
            var now = 0L
            val brain = GeminiTextBrain(OkHttpClient(), "k", listOf("big", "small"), baseUrl = server.url("/v1").toString(), clock = { now })
            brain.decide("x", null)
            brain.decide("x", null)
            now = 5 * 60_000L
            brain.decide("x", null)
            val asked = List(4) { server.takeRequest().url.encodedPath.substringAfterLast('/').substringBefore(':') }
            assertEquals(listOf("big", "small", "small", "big"), asked)
        }
    }

    @Test
    fun thinkingStyleSetsTheLevelOfEachStep() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            var style = ThinkingStyle.QUICK
            val brain = GeminiTextBrain(OkHttpClient(), "k", listOf("m"), style = { style }, baseUrl = server.url("/v1").toString())
            listOf(ThinkingStyle.QUICK to "low", ThinkingStyle.BALANCED to "medium", ThinkingStyle.DEEP to "high").forEach { (s, level) ->
                style = s
                server.enqueue(MockResponse(body = "{}"))
                brain.decide("x", null)
                assertTrue("\"thinkingLevel\":\"$level\"" in server.takeRequest().body!!.utf8())
            }
        }
    }
}
