package com.maxos.app.connectors

import java.io.IOException
import java.time.Duration
import java.util.Base64
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

data class MailSummary(
    val id: String,
    val from: String,
    val subject: String,
    val date: String,
    val snippet: String,
    val threadId: String = "",
    val labels: List<String> = emptyList()
)

data class AttachmentMeta(val id: String, val filename: String, val mimeType: String = "", val size: Long = 0)
data class MailBody(
    val text: String,
    val attachments: List<String>,
    val attachmentMeta: List<AttachmentMeta> = emptyList(),
    val labels: List<String> = emptyList()
)

data class DraftPreview(val id: String, val to: String, val cc: String, val subject: String, val body: String, val threadId: String = "", val revision: String, val bcc: String)

class OutgoingAttachment(val name: String, val mimeType: String, val data: ByteArray)

/** Gmail REST client. Tokens come from the system account; only counts and lengths are logged. */
class GmailClient(
    private val client: OkHttpClient,
    private val token: suspend () -> String?,
    private val base: String = "https://gmail.googleapis.com/gmail/v1/users/me",
    private val refresh: (suspend () -> String?)? = null
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun profile(): String? = get("/profile")["emailAddress"]?.jsonPrimitive?.contentOrNull

    suspend fun search(query: String, max: Int = 20): List<MailSummary> {
        val q = java.net.URLEncoder.encode(query, "UTF-8")
        val root = get("/messages?q=$q&maxResults=${max.coerceIn(1, 50)}")
        val ids = root["messages"]?.jsonArray.orEmpty().mapNotNull {
            (it as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
        }
        return coroutineScope {
            ids.map { id -> async { summary(id) } }.awaitAll().filterNotNull()
        }
    }

    private suspend fun summary(id: String): MailSummary? {
        if (!ID.matches(id)) return null
        val full = get("/messages/$id?format=metadata&metadataHeaders=From&metadataHeaders=Subject&metadataHeaders=Date")
        val headers = full["payload"]?.jsonObject?.get("headers")?.jsonArray.orEmpty().associate { h ->
            val o = h as? JsonObject ?: return@associate "" to ""
            (o["name"]?.jsonPrimitive?.content.orEmpty()) to (o["value"]?.jsonPrimitive?.content.orEmpty())
        }
        val labels = full["labelIds"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        return MailSummary(
            id = id,
            from = headers["From"].orEmpty().take(200),
            subject = headers["Subject"].orEmpty().take(240),
            date = headers["Date"].orEmpty().take(60),
            snippet = hideCodes(full["snippet"]?.jsonPrimitive?.content.orEmpty()).take(240),
            threadId = full["threadId"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            labels = labels.take(20)
        )
    }

    suspend fun read(id: String): MailBody {
        val root = get("/messages/${safeId(id)}?format=full")
        val payload = root["payload"]?.jsonObject
        val text = findText(payload)
        val attachments = ArrayList<AttachmentMeta>()
        fun walk(n: JsonObject?) {
            n ?: return
            val name = n["filename"]?.jsonPrimitive?.content.orEmpty()
            val body = n["body"]?.jsonObject
            val attachmentId = body?.get("attachmentId")?.jsonPrimitive?.contentOrNull
            if (name.isNotEmpty() && !attachmentId.isNullOrBlank()) {
                attachments += AttachmentMeta(
                    id = attachmentId,
                    filename = name.take(160),
                    mimeType = n["mimeType"]?.jsonPrimitive?.content.orEmpty().take(80),
                    size = body["size"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 0L
                )
            }
            n["parts"]?.jsonArray?.forEach { walk(it as? JsonObject) }
        }
        walk(payload)
        val labels = root["labelIds"]?.jsonArray?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        return MailBody(hideCodes(text), attachments.map { it.filename }.take(20), attachments.take(20), labels.take(20))
    }

    /** Downloads one attachment selected by the user. Bounded to [maxBytes] to protect memory. */
    suspend fun downloadAttachment(messageId: String, attachmentId: String, maxBytes: Int = 8 * 1024 * 1024): ByteArray {
        if (maxBytes !in 1..MAX_ATTACHMENT_BYTES) ioFail("Attachment limit is invalid.")
        val root = get("/messages/${safeId(messageId)}/attachments/${safeId(attachmentId)}")
        val data = root["data"]?.jsonPrimitive?.contentOrNull ?: ioFail("Attachment has no data.")
        if (data.length > (maxBytes * 4L / 3L) + 16) ioFail("Attachment is larger than ${maxBytes / 1_000_000} MB.")
        val bytes = runCatching { Base64.getUrlDecoder().decode(pad(data)) }.getOrElse { ioFail("Attachment data was unreadable.") }
        if (bytes.size > maxBytes) ioFail("Attachment is larger than ${maxBytes / 1_000_000} MB.")
        return bytes
    }

    private fun ioFail(message: String): Nothing = throw IOException(message)

    suspend fun draft(
        to: String,
        cc: String?,
        subject: String,
        body: String,
        replyTo: String?,
        attachments: List<OutgoingAttachment> = emptyList()
    ): String {
        if (attachments.size > MAX_ATTACHMENTS) ioFail("At most $MAX_ATTACHMENTS attachments.")
        if (attachments.sumOf { it.data.size } > MAX_ATTACHMENT_TOTAL) ioFail("Attachments are too large.")
        val cleanTo = header(to)
        val cleanCc = cc?.takeIf { it.isNotBlank() }?.let(::header)
        val cleanSubject = header(subject)
        var threadId: String? = null
        var inReplyTo: String? = null
        if (replyTo != null) {
            val orig = get("/messages/${safeId(replyTo)}?format=metadata&metadataHeaders=Message-ID")
            threadId = orig["threadId"]?.jsonPrimitive?.contentOrNull
            inReplyTo = orig["payload"]?.jsonObject?.get("headers")?.jsonArray?.orEmpty()?.firstOrNull { h ->
                (h as? JsonObject)?.get("name")?.jsonPrimitive?.contentOrNull.equals("Message-ID", true)
            }.let { (it as? JsonObject)?.get("value")?.jsonPrimitive?.contentOrNull }
        }
        val raw = encodeMessage(cleanTo, cleanCc, cleanSubject, body, inReplyTo, attachments)
        val payload = kotlinx.serialization.json.buildJsonObject {
            put(
                "message",
                kotlinx.serialization.json.buildJsonObject {
                    put("raw", raw)
                    if (!threadId.isNullOrBlank()) put("threadId", threadId)
                }
            )
        }
        val root = request("POST", "/drafts", payload.toString())
        return root["id"]?.jsonPrimitive?.content.orEmpty()
    }

    suspend fun draftPreview(id: String): DraftPreview {
        val root = get("/drafts/${safeId(id)}?format=full")
        val message = root["message"] as? JsonObject ?: JsonObject(emptyMap())
        val payload = message["payload"] as? JsonObject
        val headers = payload?.get("headers")?.jsonArray.orEmpty().mapNotNull { it as? JsonObject }
        fun header(name: String) = headers.filter { it["name"]?.jsonPrimitive?.content.equals(name, true) }
            .joinToString(", ") { it["value"]?.jsonPrimitive?.content.orEmpty() }
        return DraftPreview(
            id = root["id"]?.jsonPrimitive?.content ?: id,
            to = header("To"),
            cc = header("Cc"),
            bcc = header("Bcc"),
            subject = header("Subject"),
            body = hideCodes(findText(payload).take(4_000)),
            revision = message["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            threadId = (message["threadId"] ?: root["threadId"])?.jsonPrimitive?.contentOrNull.orEmpty()
        )
    }

    /** The draft id is stable across edits. Its underlying message id changes. */
    suspend fun send(draftId: String): String {
        val payload = kotlinx.serialization.json.buildJsonObject { put("id", safeId(draftId)) }
        val sent = request("POST", "/drafts/send", payload.toString())
        return sent["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: ioFail("Missing send receipt.")
    }

    private fun encodeMessage(
        to: String,
        cc: String?,
        subject: String,
        body: String,
        inReplyTo: String?,
        attachments: List<OutgoingAttachment>
    ): String {
        val headers = buildString {
            append("To: ").append(to).append("\r\n")
            if (!cc.isNullOrBlank()) append("Cc: ").append(cc).append("\r\n")
            append("Subject: ").append(subject).append("\r\n")
            if (!inReplyTo.isNullOrBlank()) {
                val clean = header(inReplyTo)
                append("In-Reply-To: ").append(clean).append("\r\n")
                append("References: ").append(clean).append("\r\n")
            }
            append("MIME-Version: 1.0\r\n")
        }
        val mime = if (attachments.isEmpty()) {
            headers + "Content-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: 8bit\r\n\r\n" + body
        } else {
            val boundary = "maxos-" + java.util.UUID.randomUUID().toString().replace("-", "")
            buildString {
                append(headers)
                append("Content-Type: multipart/mixed; boundary=\"").append(boundary).append("\"\r\n\r\n")
                append("--").append(boundary).append("\r\n")
                append("Content-Type: text/plain; charset=UTF-8\r\nContent-Transfer-Encoding: 8bit\r\n\r\n")
                append(body).append("\r\n")
                attachments.forEach { a ->
                    val name = header(a.name).replace("\"", "")
                    val mimeType = a.mimeType.replace(Regex("[^A-Za-z0-9/+.-]"), "").ifBlank { "application/octet-stream" }
                    append("--").append(boundary).append("\r\n")
                    append("Content-Type: ").append(mimeType).append("; name=\"").append(name).append("\"\r\n")
                    append("Content-Transfer-Encoding: base64\r\n")
                    append("Content-Disposition: attachment; filename=\"").append(name).append("\"\r\n\r\n")
                    append(wrap64(Base64.getEncoder().encodeToString(a.data))).append("\r\n")
                }
                append("--").append(boundary).append("--\r\n")
            }
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(mime.toByteArray(Charsets.UTF_8))
    }

    private fun wrap64(b64: String): String = b64.chunked(76).joinToString("\r\n")
    private fun header(s: String): String = s.replace(Regex("[\\r\\n]+"), " ").trim().take(500)
    private fun safeId(id: String): String = if (ID.matches(id)) id else ioFail("That id is not valid.")
    private fun pad(s: String): String = s + "=".repeat((4 - s.length % 4) % 4)

    private suspend fun get(path: String): JsonObject = request("GET", path, null)

    private suspend fun request(method: String, path: String, body: String?): JsonObject {
        val bearer = token() ?: ioFail("Gmail account isn't connected. Open Settings › Connections.")
        val first = call(method, path, body, bearer)
        if (first.first == 401) {
            val renewed = refresh?.invoke() ?: throw IOException("Gmail sign-in expired. Reconnect it in Settings › Connections.")
            val second = call(method, path, body, renewed)
            return parse(second)
        }
        return parse(first)
    }

    private suspend fun parse(resp: Pair<Int, String>): JsonObject {
        val (code, text) = resp
        if (code !in 200..299) {
            if (code == 401) throw IOException("Gmail sign-in expired. Reconnect it in Settings › Connections.")
            throw IOException("Gmail returned HTTP $code")
        }
        return runCatching { json.parseToJsonElement(text).jsonObject }.getOrElse { JsonObject(emptyMap()) }
    }

    private suspend fun call(method: String, path: String, body: String?, bearer: String): Pair<Int, String> {
        val req = Request.Builder()
            .url(base + path)
            .header("Authorization", "Bearer $bearer")
            .method(method, body?.toRequestBody("application/json".toMediaType()))
            .build()
        return client.newBuilder().retryOnConnectionFailure(method == "GET").readTimeout(Duration.ofSeconds(12)).build().newCall(req).awaitHttp()
    }

    private fun findText(n: JsonObject?): String {
        n ?: return ""
        val mime = n["mimeType"]?.jsonPrimitive?.content.orEmpty()
        if (mime == "text/plain") {
            val data = n["body"]?.jsonObject?.get("data")?.jsonPrimitive?.content.orEmpty()
            if (data.isNotEmpty()) return decodeBody(data)
        }
        if (mime == "text/html") {
            val data = n["body"]?.jsonObject?.get("data")?.jsonPrimitive?.content.orEmpty()
            if (data.isNotEmpty()) return decodeBody(data).replace(Regex("<[^>]+>"), " ")
        }
        return n["parts"]?.jsonArray?.firstNotNullOfOrNull { findText(it as? JsonObject) }.orEmpty()
    }

    private fun decodeBody(data: String): String = runCatching { String(Base64.getUrlDecoder().decode(pad(data))) }.getOrDefault("")

    private suspend fun Call.awaitHttp(): Pair<Int, String> = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                val r = runCatching {
                    response.use { it.code to it.body.string() }
                }
                r.fold(cont::resume, cont::resumeWithException)
            }
        })
    }

    companion object {
        val CODES = Regex("""\b\d{4,8}\b|\b[A-Z0-9]{6,12}\b""")
        private val ID = Regex("[A-Za-z0-9_-]{1,200}")
        const val MAX_ATTACHMENTS = 5
        const val MAX_ATTACHMENT_BYTES = 8 * 1024 * 1024
        const val MAX_ATTACHMENT_TOTAL = 15 * 1024 * 1024
        fun hideCodes(text: String): String = text.replace(CODES, "••••")
    }
}
