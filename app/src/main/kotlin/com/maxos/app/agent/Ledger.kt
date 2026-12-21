package com.maxos.app.agent

data class LedgerEntry(val atMs: Long, val tool: String, val status: String, val args: String)

data class Usage(
    val audioInTokens: Long = 0,
    val audioOutTokens: Long = 0,
    val videoInTokens: Long = 0,
    val textInTokens: Long = 0,
    val textOutTokens: Long = 0
) {
    operator fun plus(o: Usage) = Usage(
        audioInTokens + o.audioInTokens,
        audioOutTokens + o.audioOutTokens,
        videoInTokens + o.videoInTokens,
        textInTokens + o.textInTokens,
        textOutTokens + o.textOutTokens
    )

    /** Estimated USD at the paid-tier prices in §3.6 (per 1M tokens). */
    val estimatedCostUsd: Double
        get() = (
            audioInTokens * 3.0 + audioOutTokens * 12.0 + videoInTokens * 3.0 +
                textInTokens * 0.75 + textOutTokens * 4.5
            ) / 1_000_000.0
}

/** Action ring buffer (200) with redacted args, plus usage totals (§5.9). */
class Ledger(private val clock: () -> Long, private val capacity: Int = 200) {
    private val entries = ArrayDeque<LedgerEntry>()
    var usage = Usage()
        private set

    fun record(tool: String, status: String, args: Map<String, String>) {
        // Release builds keep no typed text or screen content: only argument names and sizes.
        val redacted = args.entries.joinToString(",") { (k, v) -> "$k(${v.length})" }
        entries.addLast(LedgerEntry(clock(), tool, status, redacted))
        while (entries.size > capacity) entries.removeFirst()
    }

    /** Brain routing events: model ids and roles, never prompts, keys or screen text. */
    fun event(kind: String, detail: String) {
        entries.addLast(LedgerEntry(clock(), "brain_$kind", "info", detail.take(120)))
        while (entries.size > capacity) entries.removeFirst()
    }

    fun addUsage(u: Usage) {
        usage += u
    }

    fun recent(): List<LedgerEntry> = entries.toList()
}
