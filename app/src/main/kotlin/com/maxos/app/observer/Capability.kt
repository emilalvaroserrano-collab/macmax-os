package com.maxos.app.observer

import java.util.Locale

/** What kind of gap an observation is. */
enum class GapCategory {
    MISSING_CAPABILITY,
    MISSING_TOOL,
    MISSING_PLUGIN,
    MISSING_MCP_SERVER,
    MISSING_MODEL,
    MISSING_INTEGRATION,
    UNSUPPORTED_OPERATION,
    EXECUTION_FAILURE,
    PERMISSION_REQUIRED,
    AUTHENTICATION_REQUIRED,
    NETWORK_FAILURE,
    PLATFORM_LIMITATION,
    HARDWARE_LIMITATION,
    RESOURCE_LIMITATION,
    INCOMPLETE_IMPLEMENTATION,
    AUTOMATION_LIMITATION,
    API_LIMITATION,
    CONTEXT_LIMITATION,
    PERFORMANCE_LIMITATION,
    UNVERIFIED_EXECUTION,
    OTHER;

    companion object {
        fun of(s: String?): GapCategory = entries.firstOrNull { it.name == s?.trim()?.uppercase(Locale.ROOT) } ?: OTHER
    }
}

enum class GapPriority(val label: String) {
    P0("CRITICAL"),
    P1("HIGH"),
    P2("MEDIUM"),
    P3("LOW");

    /** One level more urgent, never past P0. */
    fun raised(): GapPriority = entries[(ordinal - 1).coerceAtLeast(0)]

    companion object {
        fun of(s: String?): GapPriority = entries.firstOrNull { it.name == s?.trim()?.uppercase(Locale.ROOT)?.take(2) } ?: P2
    }
}

enum class GapStatus {
    OPEN,
    INVESTIGATING,
    PLANNED,
    IN_PROGRESS,
    RESOLVED,
    VERIFIED,
    DISMISSED;

    /** Still waiting for engineering work. */
    val unresolved: Boolean get() = this != RESOLVED && this != VERIFIED && this != DISMISSED

    companion object {
        fun of(s: String?): GapStatus = entries.firstOrNull { it.name == s?.trim()?.uppercase(Locale.ROOT) } ?: OPEN
    }
}

/** One proposed gap from a turn, before it is merged into the database. */
data class Observation(
    val capabilityKey: String,
    val title: String,
    val category: GapCategory,
    val priority: GapPriority,
    val userRequest: String,
    val maxResponseSummary: String,
    val missingCapability: String,
    val rootCause: String?,
    val rootCauseVerified: Boolean,
    val requiredComponent: String,
    val recommendedSolution: String,
    val affectedPlatform: String = "Android",
    val conversationId: String = ""
)

/** A row of `max_capability_observations`. */
data class CapabilityRecord(
    val rowId: Long,
    val capabilityKey: String,
    val conversationId: String,
    val title: String,
    val category: GapCategory,
    val priority: GapPriority,
    val status: GapStatus,
    val userRequest: String,
    val maxResponseSummary: String,
    val missingCapability: String,
    val rootCause: String?,
    val rootCauseVerified: Boolean,
    val requiredComponent: String,
    val recommendedSolution: String,
    val affectedPlatform: String,
    val occurrenceCount: Int,
    val firstDetectedAt: Long,
    val lastDetectedAt: Long,
    val resolutionNotes: String?,
    val createdAt: Long,
    val updatedAt: Long
) {
    val id: String get() = formatId(rowId)

    companion object {
        fun formatId(rowId: Long) = String.format(Locale.ROOT, "CAP-%06d", rowId)
        fun parseId(id: String): Long? = Regex("^CAP-(\\d{1,12})$").matchEntire(id.trim().uppercase(Locale.ROOT))?.groupValues?.get(1)?.toLongOrNull()
    }
}

/** History of a record: each sighting and each status change, so a reopen keeps what came before. */
data class CapabilityEvent(val rowId: Long, val at: Long, val kind: String, val detail: String)

/**
 * Removes what must never reach the database or a model: keys, tokens, passwords, codes, e-mail
 * addresses, phone and card numbers, and URL queries. Then caps the length.
 */
object Redactor {
    private val RULES = listOf(
        Regex("(?i)\\b(password|passcode|passwd|pin|otp|one[- ]time code|verification code|security code|cvv|cvc)\\b\\s*(is|:|=)?\\s*\\S+") to "$1 [redacted]",
        Regex("(?i)\\bbearer\\s+[A-Za-z0-9._~+/=-]{8,}") to "Bearer [redacted]",
        Regex("\\bAIza[0-9A-Za-z_-]{20,}") to "[key]",
        Regex("\\b(sk|pk|rk)-[A-Za-z0-9_-]{16,}") to "[key]",
        Regex("\\b(ghp|gho|ghu|ghs|github_pat)_[A-Za-z0-9_]{16,}") to "[key]",
        Regex("\\bxox[abposr]-[A-Za-z0-9-]{10,}") to "[key]",
        Regex("\\beyJ[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{5,}") to "[token]",
        Regex("\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b") to "[email]",
        Regex("(https?://[^\\s?#]+)[?#][^\\s]*") to "$1",
        Regex("(?<![\\w-])(?:\\+?\\d[\\d ()-]{8,}\\d)(?![\\w-])") to "[number]",
        Regex("\\b\\d{4,}\\b") to "[digits]",
        Regex("\\b[A-Za-z0-9+/_-]{32,}={0,2}\\b") to "[secret]"
    )

    fun clean(text: String?, max: Int = 300): String {
        if (text.isNullOrBlank()) return ""
        var s = text.replace(Regex("\\s+"), " ").trim()
        for ((re, to) in RULES) s = s.replace(re, to)
        return if (s.length > max) s.take(max - 1).trimEnd() + "…" else s
    }
}

/** Normalised identifiers so the same gap found twice becomes one record. */
object CapabilityKeys {
    private val STOP = setOf(
        "a", "an", "the", "to", "of", "on", "in", "for", "and", "or", "max", "cannot", "can't", "cant", "not", "unable",
        "no", "with", "via", "through", "from", "into", "be", "is", "are", "does", "do", "app", "apps", "user", "users"
    )

    fun normalize(s: String?): String {
        val slug = s.orEmpty().lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')
        return slug.take(60).trimEnd('-')
    }

    fun tokens(s: String): Set<String> = s.lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+"))
        .filter { it.length > 1 && it !in STOP }
        .map { it.removeSuffix("s").ifEmpty { it } }
        .toSet()

    /** Jaccard similarity of word sets, 0..1. */
    fun similarity(a: String, b: String): Double {
        val x = tokens(a)
        val y = tokens(b)
        if (x.isEmpty() || y.isEmpty()) return 0.0
        return (x intersect y).size.toDouble() / (x union y).size
    }
}
