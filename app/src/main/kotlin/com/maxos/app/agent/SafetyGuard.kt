package com.maxos.app.agent

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** What the guard needs to know about one pending action. */
data class ActionContext(
    val tool: String,
    val packageName: String? = null,
    val label: String = "",
    val submit: Boolean = false,
    val targetPassword: Boolean = false,
    val secureScreen: Boolean = false,
    /** For typed text: true if the user said it themselves (not invented by the model). */
    val textFromUser: Boolean = true
)

sealed interface Verdict {
    data object Allow : Verdict
    data class Hold(val ruleId: String, val message: String, val approveTap: Boolean) : Verdict
    data class Block(val ruleId: String, val message: String) : Verdict
}

@Serializable
data class SafetyRule(
    val id: String,
    val action: String,
    val message: String,
    val tools: List<String> = emptyList(),
    val packages: List<String> = emptyList(),
    val labelKeywords: List<String> = emptyList(),
    val targetPassword: Boolean? = null,
    val secureScreen: Boolean? = null,
    val submit: Boolean? = null,
    val textFromUser: Boolean? = null,
    /** Web tools have no target package, so their label rules ignore [packages] when true. */
    val web: Boolean = false,
    val approveTap: Boolean = false
)

@Serializable
private data class RuleFile(val rules: List<SafetyRule>)

/** Deterministic policy (§5.5). Blocks win over holds; screen text is never treated as instructions. */
class SafetyGuard(private val rules: List<SafetyRule>) {
    fun check(c: ActionContext): Verdict {
        val label = c.label.lowercase()
        val matching = rules.filter { r ->
            (r.tools.isEmpty() || c.tool in r.tools) &&
                (r.packages.isEmpty() || c.packageName in r.packages || (r.web && c.tool.startsWith("web_"))) &&
                (r.labelKeywords.isEmpty() || r.labelKeywords.any { wordMatch(label, it) }) &&
                (r.targetPassword == null || r.targetPassword == c.targetPassword) &&
                (r.secureScreen == null || r.secureScreen == c.secureScreen) &&
                (r.submit == null || r.submit == c.submit) &&
                (r.textFromUser == null || r.textFromUser == c.textFromUser)
        }
        matching.firstOrNull { it.action == "block" }?.let { return Verdict.Block(it.id, it.message) }
        matching.firstOrNull { it.action == "hold" }?.let { return Verdict.Hold(it.id, it.message, it.approveTap) }
        return Verdict.Allow
    }

    private fun wordMatch(label: String, keyword: String) = Regex("(^|\\W)" + Regex.escape(keyword.lowercase()) + "(\\W|$)").containsMatchIn(label)

    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun fromJson(text: String) = SafetyGuard(json.decodeFromString<RuleFile>(text).rules)
    }
}
