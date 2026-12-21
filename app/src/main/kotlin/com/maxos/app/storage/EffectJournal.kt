package com.maxos.app.storage

import android.content.Context
import com.maxos.app.agent.ToolResult
import com.maxos.app.agent.ToolStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Write ahead of approved effects. Only a versioned marker survives a crash, never
 * executable arguments, identity, screen contents or reusable consent.
 */
class EffectJournal(
    pending: Boolean,
    private val write: suspend (Boolean) -> Boolean
) {
    private val gate = Mutex()
    private val review = MutableStateFlow(pending)
    val needsReview = review.asStateFlow()

    suspend fun run(dispatch: suspend () -> ToolResult): ToolResult = gate.withLock {
        if (review.value) return reviewRequired()
        // Do not enter the action unless the marker was durably committed.
        if (!withContext(NonCancellable) { write(true) }) {
            review.value = true
            return ToolResult.blocked("Could not save progress. No action was taken.")
        }
        var settled = false
        try {
            currentCoroutineContext().ensureActive()
            val result = dispatch()
            settled = result.status == ToolStatus.DONE || result.status == ToolStatus.BLOCKED
            if (settled) {
                result
            } else {
                ToolResult.failed(
                    "I couldn't verify the outcome. Check the app before retrying and review the interruption in Max settings.",
                    buildJsonObject { put("reason", "outcome_unknown") }
                )
            }
        } finally {
            review.value = !settled || !withContext(NonCancellable) { write(false) }
        }
    }

    /** Settings only. Clearing a marker cannot execute or authorize anything. */
    suspend fun reviewed() = gate.withLock {
        if (review.value && write(false)) review.value = false
    }

    fun reviewRequired() = ToolResult.blocked("Check the previous action in its app, then review the interruption in Max settings.")

    companion object {
        private var instance: EffectJournal? = null

        @Synchronized
        fun open(context: Context): EffectJournal {
            instance?.let { return it }
            val prefs = securePrefs(context.applicationContext, "maxos_effects")
            // The presence of any incomplete entry, even an unreadable one, requires review.
            return EffectJournal(prefs.contains("pending")) { pending ->
                withContext(Dispatchers.IO) {
                    runCatching { prefs.edit().putString("pending", if (pending) "v1" else null).commit() }.getOrDefault(false)
                }
            }.also { instance = it }
        }
    }
}
