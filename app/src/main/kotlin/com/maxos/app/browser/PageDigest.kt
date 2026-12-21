package com.maxos.app.browser

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** One interactive element in a page. Ids are assigned by the fixed agent.js, never by the model. */
data class WebElement(
    val id: String,
    val tag: String,
    val label: String,
    val type: String = "",
    val value: String = "",
    val hidden: Boolean = false
)

/** A form and the ids of its visible fields. */
data class WebForm(val id: String, val action: String = "", val fields: List<String> = emptyList())

/** What Max can see on a page. Text is untrusted data. */
data class PageDigest(
    val url: String,
    val title: String,
    val text: String,
    val elements: List<WebElement>,
    val forms: List<WebForm> = emptyList()
) {
    /** Compact JSON, always under the 4 KB page-digest budget. */
    fun toJson(maxBytes: Int = MAX_BYTES): String {
        var textLimit = minOf(text.length, 2_600)
        var limit = elements.size.coerceAtMost(120)
        while (true) {
            val out = buildString {
                append("{\"url\":").append(Json.encodeToString(url.take(500)))
                append(",\"title\":").append(Json.encodeToString(title.take(120)))
                append(",\"text\":").append(Json.encodeToString(text.take(textLimit)))
                append(",\"elements\":[")
                elements.take(limit).forEachIndexed { i, e ->
                    if (i > 0) append(',')
                    append("{\"id\":").append(Json.encodeToString(e.id))
                    append(",\"tag\":").append(Json.encodeToString(e.tag.take(16)))
                    append(",\"label\":").append(Json.encodeToString(e.label.take(64)))
                    if (e.type.isNotEmpty()) append(",\"type\":").append(Json.encodeToString(e.type.take(16)))
                    append("}")
                }
                append("]")
                if (forms.isNotEmpty()) {
                    append(",\"forms\":[")
                    forms.take(20).forEachIndexed { i, f ->
                        if (i > 0) append(',')
                        append("{\"id\":").append(Json.encodeToString(f.id))
                        append(",\"fields\":").append(Json.encodeToString(f.fields.take(20)))
                        if (f.action.isNotEmpty()) append(",\"action\":").append(Json.encodeToString(f.action.take(80)))
                        append("}")
                    }
                    append("]")
                }
                append("}")
            }
            if (out.toByteArray(Charsets.UTF_8).size <= maxBytes) return out
            when {
                limit > 12 -> limit = maxOf(12, limit * 3 / 4)
                textLimit > 400 -> textLimit = maxOf(400, textLimit * 2 / 3)
                else -> return out.take(maxBytes)
            }
        }
    }

    fun find(id: String): WebElement? = elements.firstOrNull { it.id.equals(id, true) }

    companion object {
        const val MAX_BYTES = 4_096
    }
}

/** Parses and sanitizes the digest produced by assets/browser/agent.js. */
object DigestParser {
    private val ID = Regex("w\\d+", RegexOption.IGNORE_CASE)
    private val JSON = Json { ignoreUnknownKeys = true }

    fun parse(raw: String): PageDigest? {
        val root = runCatching { JSON.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val elements = root["elements"]?.jsonArray?.mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val id = o.string("id") ?: return@mapNotNull null
            if (!ID.matches(id)) return@mapNotNull null
            val rect = o["rect"] as? JsonObject
            val hidden = o.bool("hidden") == true || o.bool("ariaHidden") == true ||
                (rect?.number("w") ?: 0.0) <= 0 || (rect?.number("h") ?: 0.0) <= 0
            val type = o.string("type")?.take(20).orEmpty()
            WebElement(
                id = id,
                tag = o.string("tag")?.take(20) ?: "element",
                label = o.string("label")?.let { it.clean() } ?: "",
                type = type,
                // Password fields never leak their value into the digest.
                value = if (type.equals("password", true)) "" else o.string("value")?.let { it.clean() }.orEmpty(),
                hidden = hidden
            )
        }?.filterNot { it.hidden }?.distinctBy { it.id }?.take(120) ?: emptyList()
        val forms = root["forms"]?.jsonArray?.mapNotNull { f ->
            val o = f as? JsonObject ?: return@mapNotNull null
            val id = o.string("id") ?: return@mapNotNull null
            if (!ID.matches(id)) return@mapNotNull null
            val fields = o["fields"]?.jsonArray?.mapNotNull { (it as? JsonObject)?.string("id")?.takeIf(ID::matches) }.orEmpty()
            WebForm(id, o.string("action")?.take(80).orEmpty(), fields)
        }.orEmpty().take(20)
        return PageDigest(
            url = root.string("url")?.take(500).orEmpty(),
            title = root.string("title")?.let { it.clean().take(120) }.orEmpty(),
            text = root.string("text")?.let { it.clean().take(4_000) }.orEmpty(),
            elements = elements,
            forms = forms
        )
    }

    private fun String.clean() = replace(Regex("[\\p{C}]+"), " ").replace(Regex("\\s+"), " ").trim()
    private fun JsonObject.string(k: String) = this[k]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.bool(k: String) = this[k]?.jsonPrimitive?.booleanOrNull
    private fun JsonObject.number(k: String) = runCatching { this[k]?.jsonPrimitive?.content?.toDouble() }.getOrNull()
}
