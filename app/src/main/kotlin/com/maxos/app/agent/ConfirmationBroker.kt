package com.maxos.app.agent

import com.maxos.app.coworkers.ScreenContext

/** An action held for the user's explicit approval. */
data class HeldAction(
    val tool: String,
    val args: Map<String, String>,
    val question: String,
    val requiresApproveTap: Boolean,
    /** What the target was when the user was asked; must be unchanged when the action runs. */
    val label: String = "",
    val packageName: String? = null,
    val screen: ScreenContext? = null
)

sealed interface ConfirmResult {
    data class Approved(val action: HeldAction) : ConfirmResult
    data class Denied(val reason: String) : ConfirmResult
}

/**
 * §5.6. Confirmations expire after 30 s. `confirm` passes only if the client's own final user
 * transcript, spoken after the question and within the last 15 s, has an explicit yes (or the user
 * tapped Approve). Payments need both. The model's `user_words` is never trusted.
 */
class ConfirmationBroker(
    private val clock: () -> Long,
    private val expiryMs: Long = 30_000,
    private val transcriptWindowMs: Long = 15_000
) {
    private class Held(val action: HeldAction, val transcriptId: Long, val expiresAt: Long, var approveTapped: Boolean = false)

    private val held = LinkedHashMap<String, Held>()
    private data class Transcript(val id: Long, val time: Long, val text: String)
    private val transcripts = ArrayDeque<Transcript>()
    private var transcriptId = 0L
    private var counter = 0

    @Synchronized
    fun hold(action: HeldAction): String {
        val id = "c${++counter}"
        val now = clock()
        held[id] = Held(action, transcriptId, now + expiryMs)
        return id
    }

    @Synchronized
    fun noteUserTranscript(text: String) {
        if (text.isBlank()) return
        transcripts.addLast(Transcript(++transcriptId, clock(), text.lowercase()))
        while (transcripts.size > 20) transcripts.removeFirst()
    }

    /** True if the user said [text] in the last 60 s (guards against secrets the model invented). */
    @Synchronized
    fun userSaid(text: String, windowMs: Long = 60_000): Boolean {
        val t = text.lowercase().trim()
        if (t.isEmpty()) return false
        val now = clock()
        return transcripts.any { now - it.time <= windowMs && it.text.replace(" ", "").contains(t.replace(" ", "")) }
    }

    /** What the user said in the last half minute. */
    @Synchronized
    fun recentWords(): String {
        val now = clock()
        return transcripts.filter { now - it.time <= 30_000 }.joinToString(" ") { it.text }
    }

    /** True if the user asked to have something remembered in the last two minutes. */
    @Synchronized
    fun userAskedToRemember(): Boolean {
        val now = clock()
        return transcripts.any { now - it.time <= 120_000 && REMEMBER.containsMatchIn(it.text) }
    }

    /** True while an unexpired question is open. No other action may run meanwhile. */
    @Synchronized
    fun hasPending(): Boolean {
        val now = clock()
        held.entries.removeAll { now >= it.value.expiresAt }
        return held.isNotEmpty()
    }

    @Synchronized
    fun isPending(id: String) = held.containsKey(id)

    @Synchronized
    fun approveTapped(id: String) {
        held[id]?.approveTapped = true
    }

    @Synchronized
    fun cancel(id: String) {
        held.remove(id)
    }

    @Synchronized
    fun cancelAll() = held.clear()

    @Synchronized
    fun confirm(id: String, @Suppress("UNUSED_PARAMETER") modelUserWords: String): ConfirmResult {
        val h = held[id] ?: return ConfirmResult.Denied("Unknown or already used confirmation.")
        if (clock() >= h.expiresAt) {
            held.remove(id)
            return ConfirmResult.Denied("That confirmation expired. Ask the user again.")
        }
        val now = clock()
        val turns = transcripts.filter { it.id > h.transcriptId && now - it.time <= transcriptWindowMs }
        val said = turns.joinToString(" ") { it.text }
        if (NO.containsMatchIn(said)) {
            held.remove(id)
            return ConfirmResult.Denied("The user declined.")
        }
        val saidYes = turns.lastOrNull()?.text?.takeIf { it.length <= 96 }?.let(YES::matches) == true
        val approved = if (h.action.requiresApproveTap) saidYes else saidYes || h.approveTapped
        if (!approved) return ConfirmResult.Denied("No clear yes heard from the user yet.")
        if (h.action.requiresApproveTap && !h.approveTapped) {
            return ConfirmResult.Denied("Payments also need the user to tap Approve on screen.")
        }
        held.remove(id)
        return ConfirmResult.Approved(h.action)
    }

    private companion object {
        val REMEMBER = Regex("remember|don'?t forget|keep in mind|take note|make a note|note that|save (that|this)|tandaan|alalahanin|itala|kalimutan")
        val YES = Regex("""[\s,.!]*(?:(?:yes|yeah|yep|send it|go ahead|do it|oo|sige|tuloy)(?: na| mo| po)?[\s,.!]*)+(?:please[.!]?)?""")
        val NO = Regex("(^|\\W)(no|nope|hindi|huwag|wag|don't|dont|cancel|stop|wait|teka)(\\W|$)")
    }
}
