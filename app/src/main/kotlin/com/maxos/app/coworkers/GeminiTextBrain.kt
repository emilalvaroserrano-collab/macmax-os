package com.maxos.app.coworkers

import com.maxos.app.storage.ThinkingStyle
import java.io.IOException
import java.time.Duration
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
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

/** Operator brain on `generateContent` with a Flash-class text model. */
class GeminiTextBrain(
    client: OkHttpClient,
    private val apiKey: String,
    /** Tried in order: the bigger model is often overloaded (503), and a step must not stall on it. */
    private val models: List<String> = listOf("gemini-3.8-flash", "gemini-3.5-flash-lite"),
    /** Read for every step, so a change in Settings applies at once. */
    private val style: () -> ThinkingStyle = { ThinkingStyle.QUICK },
    private val baseUrl: String = "https://generativelanguage.googleapis.com/v1beta",
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }
) : OperatorBrain {
    /** The style's own time limit applies; OkHttp's 10 s read timeout would cut off deeper thinking. */
    private val client = client.newBuilder().readTimeout(Duration.ZERO).build()

    /** Models that just failed, and until when to leave them alone, so a slow one costs one step and not every step. */
    private val restingUntil = ConcurrentHashMap<String, Long>()

    override suspend fun decide(prompt: String, screenshot: ByteArray?): String {
        val thinking = style()
        val body = buildJsonObject {
            putJsonArray("contents") {
                addJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        addJsonObject { put("text", prompt) }
                        screenshot?.let {
                            addJsonObject {
                                putJsonObject("inlineData") {
                                    put("mimeType", "image/jpeg")
                                    put("data", Base64.getEncoder().encodeToString(it))
                                }
                            }
                        }
                    }
                }
            }
            putJsonObject("generationConfig") {
                put("responseMimeType", "application/json")
                putJsonObject("thinkingConfig") { put("thinkingLevel", thinking.level) }
            }
        }.toString()
        var last: Exception? = null
        // Resting models go last rather than away: they are still better than no plan.
        for (model in models.sortedBy { clock() < (restingUntil[it] ?: Long.MIN_VALUE) }) {
            try {
                return withTimeoutOrNull(thinking.stepMs) { ask(model, body) } ?: throw IOException("Planner model timed out")
            } catch (e: IOException) {
                last = e
                restingUntil[model] = clock() + REST_MS
            }
        }
        throw last ?: IOException("No planner model")
    }

    private suspend fun ask(model: String, body: String): String {
        val request = Request.Builder().url("$baseUrl/models/$model:generateContent")
            .header("x-goog-api-key", apiKey)
            .post(body.toRequestBody("application/json".toMediaType()))
            .build()
        val text = client.newCall(request).await()
        return Json.parseToJsonElement(text).jsonObject["candidates"]?.jsonArray?.firstOrNull()
            ?.jsonObject?.get("content")?.jsonObject?.get("parts")?.jsonArray
            ?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty() }.orEmpty()
    }

    private suspend fun Call.await(): String = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                val result = runCatching {
                    response.use {
                        if (!it.isSuccessful) throw IOException("Planner model returned HTTP ${it.code}")
                        it.body.string()
                    }
                }
                result.fold(cont::resume, cont::resumeWithException)
            }
        })
    }

    private companion object {
        const val REST_MS = 5 * 60_000L
    }
}
