package com.maxos.app.connectors

import com.maxos.app.agent.ToolStatus
import com.maxos.app.skills.GmailSkill
import com.maxos.app.skills.Step
import java.util.Base64
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GmailTest {
    private lateinit var server: MockWebServer
    private lateinit var client: GmailClient

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        client = GmailClient(OkHttpClient(), { "token" }, server.url("/gmail/v1/users/me").toString().trimEnd('/'))
    }

    @After fun tearDown() = server.close()

    @Test fun hidesCodesInBodies() {
        assertEquals("code ••••", GmailClient.hideCodes("code 123456"))
    }

    @Test fun searchReadDraftAndSendHold() = runTest {
        server.enqueue(MockResponse(body = """{"messages":[{"id":"m1"}]}"""))
        server.enqueue(MockResponse(body = """{"snippet":"hi 123456","threadId":"t1","labelIds":["INBOX"],"payload":{"headers":[{"name":"Subject","value":"Dinner"}]}}"""))
        val found = client.search("dinner")
        assertEquals("Dinner", found.single().subject)
        assertEquals("t1", found.single().threadId)
        assertEquals("hi ••••", found.single().snippet)
        assertEquals("Bearer token", server.takeRequest().headers["Authorization"])

        server.enqueue(
            MockResponse(
                body = """{"labelIds":["INBOX"],"payload":{"mimeType":"multipart/mixed","parts":[{"mimeType":"text/plain","body":{"data":"aGVsbG8gMTIzNDU2"}},{"mimeType":"application/pdf","filename":"x.pdf","body":{"attachmentId":"att1","size":42}}]}}"""
            )
        )
        val body = client.read("m1")
        assertTrue(body.text.startsWith("hello"))
        assertFalse(body.text.contains("123456"))
        assertEquals(listOf("x.pdf"), body.attachments)
        assertEquals("att1", body.attachmentMeta.single().id)
        assertEquals("application/pdf", body.attachmentMeta.single().mimeType)

        server.enqueue(MockResponse(body = """{"id":"d1"}"""))
        assertEquals("d1", client.draft("kim@example.com", null, "Dinner", "late", null))
        assertNotNull(server.takeRequest()) // metadata from search
        assertNotNull(server.takeRequest()) // read message

        val draftBody = server.takeRequest()
        assertTrue(draftBody.body!!.utf8().contains("raw"))
        val draftPreview = """{"id":"d1","message":{"id":"rev1","payload":{"mimeType":"text/plain","headers":[{"name":"To","value":"kim@example.com"},{"name":"Subject","value":"Dinner"}],"body":{"data":"bGF0ZQ"}}}}"""
        val skill = GmailSkill(client)
        server.enqueue(MockResponse(body = draftPreview))
        val held = skill.prepare("email_send", buildJsonObject { put("draft_id", "d1") }) { true } as Step.Ask
        assertTrue(held.question.contains("kim@example.com"))
        assertTrue(held.question.contains("Dinner"))
        server.enqueue(MockResponse(body = draftPreview))
        server.enqueue(MockResponse(body = """{"id":"sent1"}"""))
        assertEquals(ToolStatus.DONE, held.run().status)
        repeat(2) { assertEquals("GET", server.takeRequest().method) }
        val send = server.takeRequest()
        assertEquals("/gmail/v1/users/me/drafts/send", send.url.encodedPath)
        assertEquals("""{"id":"d1"}""", send.body!!.utf8())
    }

    @Test fun editedDraftNeedsFreshApprovalEvenWithSameSubjectAndRecipient() = runTest {
        val before = """{"id":"d1","message":{"id":"rev1","payload":{"headers":[{"name":"To","value":"ana@example.org"}]}}}"""
        server.enqueue(MockResponse(body = before))
        server.enqueue(MockResponse(body = before.replace("rev1", "rev2")))
        val held = GmailSkill(client).prepare("email_send", buildJsonObject { put("draft_id", "d1") }) { false } as Step.Ask
        assertEquals(ToolStatus.BLOCKED, held.run().status)
        assertEquals(2, server.requestCount)
    }

    @Test fun downloadsAndSavesSelectedAttachment() = runTest {
        server.enqueue(MockResponse(body = """{"messages":[{"id":"m1"}]}"""))
        server.enqueue(MockResponse(body = """{"payload":{"headers":[]}}"""))
        client.search("x")
        server.takeRequest()
        server.takeRequest()

        server.enqueue(MockResponse(body = """{"data":"${Base64.getUrlEncoder().withoutPadding().encodeToString("pdf-bytes".toByteArray())}"}"""))
        val bytes = client.downloadAttachment("m1", "att1")
        assertEquals("pdf-bytes", String(bytes))
        assertTrue(server.takeRequest().url.encodedPath.endsWith("/messages/m1/attachments/att1"))

        server.enqueue(MockResponse(body = """{"data":"aGVsbG8="}"""))
        var savedName = ""
        var savedSize = 0
        val skill = GmailSkill(client, saveAttachment = { name, data ->
            savedName = name
            savedSize = data.size
            "/downloads/$name"
        })
        val step = skill.prepare(
            "email_save_attachment",
            buildJsonObject {
                put("message_id", "m1")
                put("attachment_id", "att1")
                put("filename", "../unsafe name.pdf")
            }
        ) { false } as Step.Run
        val result = step.run()
        assertEquals(ToolStatus.DONE, result.status)
        assertTrue(savedName.startsWith("_unsafe name.pdf"))
        assertEquals(5, savedSize)
    }

    @Test fun invalidAttachmentIdsAreRefused() = runTest {
        val failed = runCatching { client.downloadAttachment("../x", "a") }.isFailure
        assertTrue(failed)
    }

    @Test fun draftWithAttachmentsBuildsMultipartAndReplyHeaders() = runTest {
        server.enqueue(MockResponse(body = """{"id":"d2"}"""))
        val name = client.draft(
            "kim@example.com",
            "cc@example.com",
            "Report",
            "See attached",
            replyTo = null,
            attachments = listOf(OutgoingAttachment("a.txt", "text/plain", "hello".toByteArray()))
        )
        assertEquals("d2", name)
        val raw = server.takeRequest().body!!.utf8()
        val root = Json.parseToJsonElement(raw).jsonObject
        val encoded = root["message"]!!.jsonObject["raw"]!!.jsonPrimitive.content
        val mime = String(Base64.getUrlDecoder().decode(encoded + "=".repeat((4 - encoded.length % 4) % 4)))
        assertTrue(mime.contains("multipart/mixed"))
        assertTrue(mime.contains("filename=\"a.txt\""))
        assertTrue(mime.contains("Subject: Report"))
    }

    @Test fun refreshRetriesOnceOnUnauthorized() = runTest {
        var renewed = 0
        val refreshing = GmailClient(
            OkHttpClient(),
            { if (renewed == 0) "old" else "new" },
            server.url("/gmail/v1/users/me").toString().trimEnd('/'),
            refresh = {
                renewed++
                "new"
            }
        )
        server.enqueue(MockResponse(code = 401, body = "{}"))
        server.enqueue(MockResponse(body = """{"emailAddress":"me@example.com"}"""))
        assertEquals("me@example.com", refreshing.profile())
        assertEquals("Bearer old", server.takeRequest().headers["Authorization"])
        assertEquals("Bearer new", server.takeRequest().headers["Authorization"])
    }

    @Test fun searchSkipsMangledIdsAndEscapesQuery() = runTest {
        server.enqueue(MockResponse(body = """{"messages":[{"id":"ok1"},{"id":"../bad"}]}"""))
        server.enqueue(MockResponse(body = """{"payload":{"headers":[]}}"""))
        val result = client.search("from:a b")
        assertEquals(1, result.size)
        assertTrue(server.takeRequest().url.queryParameter("q") == "from:a b")
        assertEquals("ok1", result.single().id)
    }

    @Test fun stagedFilesOnlyAllowSafeNames() {
        assertEquals("passwd.pdf", AttachmentStore.safeName("../../etc/passwd.pdf"))
        assertEquals("application/pdf", AttachmentStore.guessMime("report.PDF"))
        val check = buildJsonObject { putJsonArray("x") {} }
        assertTrue(check["x"]!!.jsonArray.isEmpty())
    }
}
