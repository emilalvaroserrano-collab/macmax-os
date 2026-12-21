package com.maxos.app.connectors

import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

data class DriveFile(val id: String, val link: String?)

class DriveException(message: String) : IOException(message)

/**
 * Uploads Studio files to Google Drive with the narrow `drive.file` scope (Max only sees what it made).
 * Office files are converted to Google Docs, Sheets or Slides when [googleType] is given.
 * Sharing a Drive file with other people is not done here.
 */
class DriveClient(
    private val http: OkHttpClient,
    private val token: suspend () -> String?,
    private val refresh: (suspend () -> String?)? = null,
    private val baseUrl: String = "https://www.googleapis.com"
) {
    suspend fun upload(name: String, bytes: ByteArray, mime: String, googleType: String?): DriveFile {
        val first = token() ?: fail("Connect Google in Settings › Connections first.")
        val (code, body) = send(first, name, bytes, mime, googleType)
        val (code2, body2) = if (code == 401) {
            val fresh = refresh?.invoke() ?: fail("Google sign-in expired. Connect Google again in Settings › Connections.")
            send(fresh, name, bytes, mime, googleType)
        } else {
            code to body
        }
        when {
            code2 == 403 && (body2.contains("insufficient", true) || body2.contains("scope", true)) ->
                fail("Max can't save to Drive yet. Connect Google again in Settings › Connections to allow Drive.")

            code2 == 403 && body2.contains("storageQuota", true) -> fail("Your Google Drive is full.")

            code2 == 429 -> fail("Google Drive is busy. Try again in a minute.")

            code2 !in 200..299 -> fail("Google Drive returned HTTP $code2.")
        }
        val o = runCatching { Json.parseToJsonElement(body2).jsonObject }.getOrNull() ?: fail("Google Drive sent something unreadable.")
        val id = o["id"]?.jsonPrimitive?.contentOrNull ?: fail("Google Drive didn't return the file.")
        return DriveFile(id, o["webViewLink"]?.jsonPrimitive?.contentOrNull)
    }

    private fun fail(message: String): Nothing = throw DriveException(message)

    private suspend fun send(token: String, name: String, bytes: ByteArray, mime: String, googleType: String?): Pair<Int, String> {
        val meta = buildJsonObject {
            put("name", if (googleType != null) name.substringBeforeLast('.') else name)
            googleType?.let { put("mimeType", it) }
        }.toString()
        val multipart = MultipartBody.Builder()
            .setType("multipart/related".toMediaType())
            .addPart(meta.toRequestBody("application/json; charset=UTF-8".toMediaType()))
            .addPart(bytes.toRequestBody(mime.toMediaType()))
            .build()
        val req = Request.Builder()
            .url("$baseUrl/upload/drive/v3/files?uploadType=multipart&fields=id,webViewLink")
            .header("Authorization", "Bearer $token")
            .post(multipart)
            .build()
        return http.newCall(req).await()
    }

    private suspend fun Call.await(): Pair<Int, String> = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                val r = runCatching { response.use { it.code to it.body.string() } }
                r.fold(cont::resume, cont::resumeWithException)
            }
        })
    }
}
