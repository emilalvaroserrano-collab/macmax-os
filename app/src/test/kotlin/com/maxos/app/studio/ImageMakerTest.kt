package com.maxos.app.studio

import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ImageMakerTest {
    private val server = MockWebServer()
    private val png = OfficeWritersTest.tinyPng(2, 2)

    @Before fun start() = server.start()

    @After fun stop() = server.close()

    private fun maker(models: List<String> = listOf("img-model")) = GeminiImageMaker(OkHttpClient(), { "secret-key" }, { models }, server.url("/v1beta").toString().trimEnd('/'), timeoutMs = 5_000)

    private fun ok(body: String) = MockResponse.Builder().code(200).body(body).build()

    private fun imageReply(mime: String = "image/png") = """{"candidates":[{"content":{"parts":[{"text":"here"},{"inlineData":{"mimeType":"$mime","data":"${Base64.getEncoder().encodeToString(png)}"}}]},"finishReason":"STOP"}]}"""

    @Test fun sendsPromptAspectAndKeyOnlyInTheHeader() = runTest {
        server.enqueue(ok(imageReply()))
        val out = maker().make(ImageRequest("a cat astronaut", "16:9", "watercolor"))
        assertTrue(out is ImageOutcome.Made)
        assertTrue((out as ImageOutcome.Made).bytes.contentEquals(png))
        val req = server.takeRequest()
        assertEquals("/v1beta/models/img-model:generateContent", req.url.encodedPath)
        assertEquals("secret-key", req.headers["x-goog-api-key"])
        assertFalse(req.url.toString().contains("secret-key"))
        val body = Json.parseToJsonElement(req.body!!.utf8()).jsonObject
        val text = body["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        assertTrue(text.contains("a cat astronaut") && text.contains("watercolor"))
        assertEquals("16:9", body["generationConfig"]!!.jsonObject["imageConfig"]!!.jsonObject["aspectRatio"]!!.jsonPrimitive.content)
        assertTrue(body["generationConfig"].toString().contains("IMAGE"))
    }

    @Test fun editLastSendsThePreviousImage() = runTest {
        server.enqueue(ok(imageReply()))
        maker().make(ImageRequest("add a hat", previous = png))
        val parts = Json.parseToJsonElement(server.takeRequest().body!!.utf8()).jsonObject["contents"]!!.jsonArray[0].jsonObject["parts"]!!.jsonArray
        assertTrue(parts[0].jsonObject["text"]!!.jsonPrimitive.content.startsWith("Edit this image"))
        assertEquals(Base64.getEncoder().encodeToString(png), parts[1].jsonObject["inlineData"]!!.jsonObject["data"]!!.jsonPrimitive.content)
    }

    @Test fun refusalsAreNotRetried() = runTest {
        server.enqueue(ok("""{"promptFeedback":{"blockReason":"SAFETY"}}"""))
        assertEquals(ImageOutcome.Refused("safety"), maker().make(ImageRequest("x")))
        server.enqueue(ok("""{"candidates":[{"content":{"parts":[]},"finishReason":"IMAGE_SAFETY"}]}"""))
        assertEquals(ImageOutcome.Refused("image safety"), maker().make(ImageRequest("x")))
        assertEquals(2, server.requestCount)
    }

    @Test fun retriesOnceOn5xxButNotOnQuota() = runTest {
        server.enqueue(MockResponse.Builder().code(503).build())
        server.enqueue(ok(imageReply("image/jpeg")))
        val out = maker().make(ImageRequest("x"))
        assertEquals("image/jpeg", (out as ImageOutcome.Made).mime)
        assertEquals(2, server.requestCount)

        server.enqueue(MockResponse.Builder().code(500).build())
        server.enqueue(MockResponse.Builder().code(500).build())
        assertTrue(maker().make(ImageRequest("x")) is ImageOutcome.Failed)
        assertEquals(4, server.requestCount)

        server.enqueue(MockResponse.Builder().code(429).build())
        assertEquals(ImageOutcome.Failed("The image quota is used up for now. Try again later."), maker().make(ImageRequest("x")))
        assertEquals(5, server.requestCount)
    }

    @Test fun unknownModelFallsBackToTheNextOne() = runTest {
        server.enqueue(MockResponse.Builder().code(404).build())
        server.enqueue(ok(imageReply()))
        val out = maker(listOf("new-model", "old-model")).make(ImageRequest("x"))
        assertEquals("old-model", (out as ImageOutcome.Made).model)
        assertTrue(server.takeRequest().url.encodedPath.endsWith("new-model:generateContent"))
        assertTrue(server.takeRequest().url.encodedPath.endsWith("old-model:generateContent"))
    }

    @Test fun noKeyNoCall() = runTest {
        val out = GeminiImageMaker(OkHttpClient(), { null }, baseUrl = server.url("/").toString()).make(ImageRequest("x"))
        assertTrue(out is ImageOutcome.Failed)
        assertEquals(0, server.requestCount)
    }
}
