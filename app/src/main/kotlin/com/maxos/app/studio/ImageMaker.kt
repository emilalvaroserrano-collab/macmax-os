package com.maxos.app.studio

import java.io.IOException
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

data class ImageRequest(val prompt: String, val aspect: String? = null, val style: String? = null, val previous: ByteArray? = null, val previousMime: String = "image/png")

sealed interface ImageOutcome {
    data class Made(val bytes: ByteArray, val mime: String, val model: String) : ImageOutcome

    /** The service said no to this description. Never retried in other words by the app. */
    data class Refused(val reason: String) : ImageOutcome

    data class Failed(val message: String) : ImageOutcome
}

/** Makes pictures for `studio_image`. [pricePhp] is the estimate per picture for the spending cap. */
interface ImageMaker {
    val pricePhp: Float
    suspend fun make(request: ImageRequest): ImageOutcome
}

/**
 * Image generation through `generateContent` with image output. The key goes only in the
 * `x-goog-api-key` header. One retry on a 5xx; a refusal or a quota error is not retried.
 * Models are tried in order only when one is unknown (404), so a renamed model doesn't break Studio.
 */
class GeminiImageMaker(
    client: OkHttpClient,
    private val apiKey: () -> String?,
    private val models: () -> List<String> = { DEFAULT_MODELS },
    private val baseUrl: String = "https://generativelanguage.googleapis.com/v1beta",
    timeoutMs: Long = 60_000,
    override val pricePhp: Float = PRICE_USD * PHP_PER_USD
) : ImageMaker {
    private val client = client.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).readTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()

    override suspend fun make(request: ImageRequest): ImageOutcome {
        val key = apiKey()?.takeIf { it.isNotBlank() } ?: return ImageOutcome.Failed("No service key is saved.")
        val body = body(request)
        var last: ImageOutcome = ImageOutcome.Failed("No image model is set up.")
        for (model in models()) {
            val outcome = attempt(model, key, body, retry = true)
            if (outcome != null) return outcome
            last = ImageOutcome.Failed("The image model $model isn't available.")
        }
        return last
    }

    /** null when the model is unknown (404), so the next one is tried. */
    private suspend fun attempt(model: String, key: String, body: String, retry: Boolean): ImageOutcome? {
        val req = Request.Builder().url("$baseUrl/models/$model:generateContent")
            .header("x-goog-api-key", key)
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        val (code, text) = try {
            client.newCall(req).await()
        } catch (e: java.io.InterruptedIOException) {
            return ImageOutcome.Failed("The image service didn't answer in time.")
        } catch (e: IOException) {
            return if (retry) attempt(model, key, body, retry = false) else ImageOutcome.Failed("The image service can't be reached.")
        }
        return when {
            code == 404 -> null
            code == 429 -> ImageOutcome.Failed("The image quota is used up for now. Try again later.")
            code == 401 || code == 403 -> ImageOutcome.Failed("The service key was refused for images.")
            code >= 500 -> if (retry) attempt(model, key, body, retry = false) else ImageOutcome.Failed("The image service is having trouble. Try again in a minute.")
            code == 400 -> if (text.contains("safety", true) || text.contains("blocked", true)) ImageOutcome.Refused(reasonOf(text)) else ImageOutcome.Failed("The image request was rejected.")
            code !in 200..299 -> ImageOutcome.Failed("The image service returned HTTP $code.")
            else -> parse(text, model)
        }
    }

    private fun reasonOf(text: String): String = runCatching {
        Json.parseToJsonElement(text).jsonObject["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
    }.getOrNull()?.take(200) ?: "blocked by the image service"

    companion object {
        /** Image-output models, newest first; change them in one place when the provider renames them. */
        val DEFAULT_MODELS = listOf("gemini-3.1-flash-image-preview", "gemini-2.5-flash-image")
        const val PRICE_USD = 0.04f
        const val PHP_PER_USD = 58f
        private val REFUSALS = setOf("SAFETY", "IMAGE_SAFETY", "PROHIBITED_CONTENT", "IMAGE_PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "RECITATION", "IMAGE_RECITATION")

        fun body(r: ImageRequest): String = buildJsonObject {
            putJsonArray("contents") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        val style = r.style?.takeIf { it.isNotBlank() }?.let { " Style: $it." }.orEmpty()
                        val ask = if (r.previous != null) "Edit this image: ${r.prompt}.$style Keep everything else the same." else "Create an image: ${r.prompt}.$style"
                        addJsonObject { put("text", ask) }
                        r.previous?.let { prev ->
                            addJsonObject {
                                putJsonObject("inlineData") {
                                    put("mimeType", r.previousMime)
                                    put("data", Base64.getEncoder().encodeToString(prev))
                                }
                            }
                        }
                    }
                }
            }
            putJsonObject("generationConfig") {
                putJsonArray("responseModalities") {
                    add(kotlinx.serialization.json.JsonPrimitive("TEXT"))
                    add(kotlinx.serialization.json.JsonPrimitive("IMAGE"))
                }
                r.aspect?.let { putJsonObject("imageConfig") { put("aspectRatio", it) } }
            }
        }.toString()

        fun parse(text: String, model: String): ImageOutcome {
            val root = runCatching { Json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return ImageOutcome.Failed("The image service sent something unreadable.")
            root["promptFeedback"]?.jsonObject?.get("blockReason")?.jsonPrimitive?.contentOrNull?.let { return ImageOutcome.Refused(it.lowercase().replace('_', ' ')) }
            val candidate = (root["candidates"] as? JsonArray)?.firstOrNull()?.jsonObject
            val parts = (candidate?.get("content") as? JsonObject)?.get("parts") as? JsonArray
            parts.orEmpty().forEach { p ->
                val inline = (p as? JsonObject)?.get("inlineData") as? JsonObject ?: return@forEach
                val data = inline["data"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val mime = inline["mimeType"]?.jsonPrimitive?.contentOrNull ?: "image/png"
                val bytes = runCatching { Base64.getDecoder().decode(data) }.getOrNull() ?: return@forEach
                if (mime == "image/png" || mime == "image/jpeg") return ImageOutcome.Made(bytes, mime, model)
            }
            val finish = candidate?.get("finishReason")?.jsonPrimitive?.contentOrNull
            if (finish != null && finish in REFUSALS) return ImageOutcome.Refused(finish.lowercase().replace('_', ' '))
            val said = parts.orEmpty().mapNotNull { (it as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull }.joinToString(" ").trim()
            return if (said.isNotEmpty()) ImageOutcome.Refused(said.take(200)) else ImageOutcome.Failed("The image service returned no picture.")
        }
    }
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
