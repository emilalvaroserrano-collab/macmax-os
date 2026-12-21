package com.maxos.app.coworkers

import kotlinx.coroutines.delay

/** Debounces window/content events: settled after [quietMs] of quiet or [maxMs] total (§5.3). */
class SettleWatcher(private val now: () -> Long) {
    @Volatile private var lastEvent = Long.MIN_VALUE / 2

    fun onEvent() {
        lastEvent = now()
    }

    suspend fun awaitSettled(quietMs: Long = 300, maxMs: Long = 3_000) {
        val start = now()
        while (true) {
            val t = now()
            if (t - lastEvent >= quietMs || t - start >= maxMs) return
            delay(50)
        }
    }
}
