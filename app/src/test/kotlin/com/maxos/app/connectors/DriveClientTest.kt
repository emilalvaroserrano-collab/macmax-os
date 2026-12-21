package com.maxos.app.connectors

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class DriveClientTest {
    private val server = MockWebServer()

    @Before fun start() = server.start()

    @After fun stop() = server.close()

    private fun client(token: String = "t1", refresh: (suspend () -> String?)? = null) = DriveClient(OkHttpClient(), { token }, refresh, server.url("/").toString().trimEnd('/'))

    @Test fun uploadsWithConversionToAGoogleDoc() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body("""{"id":"abc","webViewLink":"https://docs.example/abc"}""").build())
        val f = client().upload("Proposal 2026-12-21.docx", "PK".toByteArray(), "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "application/vnd.google-apps.document")
        assertEquals(DriveFile("abc", "https://docs.example/abc"), f)
        val req = server.takeRequest()
        assertEquals("/upload/drive/v3/files", req.url.encodedPath)
        assertEquals("multipart", req.url.queryParameter("uploadType"))
        assertEquals("Bearer t1", req.headers["Authorization"])
        assertTrue(req.headers["Content-Type"]!!.startsWith("multipart/related"))
        val body = req.body!!.utf8()
        assertTrue(body.contains("\"name\":\"Proposal 2026-12-21\""))
        assertTrue(body.contains("\"mimeType\":\"application/vnd.google-apps.document\""))
        assertTrue(body.contains("PK"))
    }

    @Test fun refreshesOnceOn401() = runTest {
        server.enqueue(MockResponse.Builder().code(401).build())
        server.enqueue(MockResponse.Builder().code(200).body("""{"id":"x"}""").build())
        val f = client(refresh = { "t2" }).upload("a.pdf", ByteArray(1), "application/pdf", null)
        assertEquals("x", f.id)
        server.takeRequest()
        assertEquals("Bearer t2", server.takeRequest().headers["Authorization"])
    }

    @Test fun missingScopeSaysWhatToDo() = runTest {
        server.enqueue(MockResponse.Builder().code(403).body("""{"error":{"message":"Request had insufficient authentication scopes."}}""").build())
        try {
            client().upload("a.pdf", ByteArray(1), "application/pdf", null)
            fail("expected an error")
        } catch (e: DriveException) {
            assertTrue(e.message!!.contains("Connect Google again"))
        }
    }
}
