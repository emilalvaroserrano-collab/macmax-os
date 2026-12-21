package com.maxos.app.brains

import java.io.IOException
import java.time.Duration
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** Talks to OpenCode in Termux/proot Ubuntu. Keys stay in OpenCode, never in Max. */
class OpenCodeClient(
    private val client: OkHttpClient,
    private val password: () -> String?,
    private val base: String = "http://127.0.0.1:4096",
    private val username: String = "opencode"
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun health(): JsonObject = get("/global/health")
    suspend fun providers(): JsonObject = get("/provider")

    suspend fun models(): List<ModelInfo> {
        val root = providers()
        val out = ArrayList<ModelInfo>()
        val providerObjects = root["providers"]?.jsonObject ?: root["all"]?.jsonArray?.associate { entry ->
            val o = entry as? JsonObject ?: return@associate "" to entry
            (o["id"]?.jsonPrimitive?.content ?: "") to o
        }?.filterKeys { it.isNotEmpty() } ?: return emptyList()
        providerObjects.forEach { (provider, value) ->
            val models = (value as? JsonObject)?.get("models")?.jsonArray.orEmpty()
            models.forEach { m ->
                val o = m as? JsonObject ?: return@forEach
                val id = o["id"]?.jsonPrimitive?.content ?: return@forEach
                val price = priceOf(o)
                val caps = capabilitiesOf(o)
                out += ModelInfo(
                    id = id,
                    provider = provider,
                    free = price != null && price == 0.0,
                    pricePerMillion = price ?: 0.0,
                    unknownPrice = price == null,
                    capabilities = caps
                )
            }
        }
        return out.distinctBy { it.id }
    }

    /** Sum of prompt and completion price per million when the gateway published both. Null means unknown. */
    private fun priceOf(o: JsonObject): Double? {
        o["pricing"]?.jsonObject?.let { p ->
            val nums = listOf("prompt", "completion").map { k -> p[k]?.jsonPrimitive?.content?.toDoubleOrNull() ?: p[k]?.jsonPrimitive?.content?.let { runCatching { it.toDouble() }.getOrNull() } }
            if (nums.all { it != null }) return nums.sumOf { it ?: 0.0 }
        }
        o["cost"]?.jsonObject?.let { c ->
            val nums = listOf("input", "output").map { k -> c[k]?.let { it.jsonPrimitive?.content?.toDoubleOrNull() } }
            if (nums.all { it != null }) return nums.sumOf { it ?: 0.0 }
        }
        val freeFlag = o["free"]?.jsonPrimitive?.content?.toBooleanStrictOrNull() ?: return null
        return if (freeFlag) 0.0 else null
    }

    private fun capabilitiesOf(o: JsonObject): Capabilities {
        val caps = o["capabilities"]?.jsonObject
        val modalities = o["modalities"]?.jsonObject?.get("input")?.jsonArray
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        fun parent(key: String): Boolean? {
            caps?.get(key)?.jsonPrimitive?.content?.toBooleanStrictOrNull()?.let { return it }
            return o[key]?.jsonPrimitive?.content?.toBooleanStrictOrNull()
        }
        fun flag(vararg keys: String, default: Boolean): Boolean {
            keys.forEach { k ->
                parent(k)?.let { return it }
            }
            return default
        }
        val context = o["limit"]?.jsonObject?.get("context")?.jsonPrimitive?.content?.toIntOrNull()
            ?: o["context_length"]?.jsonPrimitive?.content?.toIntOrNull()
            ?: 32_000
        val vision = modalities.contains("image") || flag("vision", "attachment", "image", default = false)
        return Capabilities(
            tools = flag("tools", "tool_call", default = true),
            vision = vision,
            json = flag("json", "structured_output", default = true),
            maxContext = context
        )
    }

    /** max-relay has every tool disabled. Only short-lived, tool-less role prompts go here. */
    suspend fun relay(prompt: String, model: String, agent: String = "max-relay", imageBase64: String? = null): String {
        val parts = buildJsonObject {
            putJsonArray("parts") {
                addJsonObject {
                    put("type", "text")
                    put("text", prompt)
                }
                if (imageBase64 != null) {
                    addJsonObject {
                        put("type", "image")
                        putJsonObject("image") {
                            put("data", imageBase64)
                            put("mimeType", "image/jpeg")
                        }
                    }
                }
            }
        }
        val body = buildJsonObject {
            put("agent", agent)
            put("model", model)
            putJsonArray("messages") {
                addJsonObject {
                    put("role", "user")
                    put("parts", parts.getValue("parts"))
                }
            }
        }.toString()
        val root = request("POST", "/session", body)
        val id = root["id"]?.jsonPrimitive?.content ?: return "OpenCode did not start a session."
        val reply = request("POST", "/session/$id/prompt", body)
        return reply["text"]?.jsonPrimitive?.content
            ?: reply["parts"]?.jsonArray?.joinToString("") { (it as? JsonObject)?.get("text")?.jsonPrimitive?.content.orEmpty() }.orEmpty()
    }

    suspend fun code(prompt: String, model: String, sessionId: String? = null): Pair<String, String> {
        val body = buildJsonObject {
            put("model", model)
            putJsonArray("parts") {
                addJsonObject {
                    put("type", "text")
                    put("text", prompt)
                }
            }
        }.toString()
        val root = if (sessionId == null) request("POST", "/session", body) else request("POST", "/session/$sessionId/prompt", body)
        val id = root["id"]?.jsonPrimitive?.content ?: sessionId.orEmpty()
        val text = root["text"]?.jsonPrimitive?.content
            ?: root["parts"]?.jsonArray?.joinToString("") { (it as? JsonObject)?.get("text")?.jsonPrimitive?.content.orEmpty() }.orEmpty()
        return id to text
    }

    private suspend fun get(path: String) = request("GET", path, null)

    private suspend fun request(method: String, path: String, body: String?): JsonObject {
        val builder = Request.Builder().url(base + path)
        password()?.let { builder.header("Authorization", Credentials.basic(username, it)) }
        val req = builder.method(method, body?.toRequestBody("application/json".toMediaType())).build()
        val text = client.newBuilder().readTimeout(Duration.ZERO).build().newCall(req).await()
        return runCatching { json.parseToJsonElement(text).jsonObject }.getOrElse { JsonObject(emptyMap()) }
    }

    private suspend fun Call.await(): String = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                val r = runCatching {
                    response.use {
                        val text = it.body.string()
                        if (!it.isSuccessful) throw OpenCodeHttpException(it.code, text)
                        text
                    }
                }
                r.fold(cont::resume, cont::resumeWithException)
            }
        })
    }
}

class OpenCodeHttpException(val http: Int, val body: String) : IOException(if (http == 401) "OpenCode refused the password." else "OpenCode returned HTTP $http")
