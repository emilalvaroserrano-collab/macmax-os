package com.maxos.app.core

/** Tracks inactivity: no speech and no running task for [timeoutMs] (§3.6). */
class IdleEnder(
    private val clock: () -> Long,
    private val timeoutMs: Long = 120_000
) {
    private var lastActivity = clock()
    private var busy = false

    fun noteActivity() {
        lastActivity = clock()
    }

    /** A running task counts as activity for as long as it runs. */
    fun setBusy(value: Boolean) {
        busy = value
        if (!value) noteActivity()
    }

    fun isIdle(): Boolean = !busy && clock() - lastActivity >= timeoutMs
}
