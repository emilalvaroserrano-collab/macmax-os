package com.maxos.app.storage

/**
 * Used from the background service: the secure UI sheet sets [confirmed] after a fingerprint/PIN.
 * The value is consumed once and never passed to a model.
 */
class SheetAuthGate : AuthGate {
    @Volatile var confirmed = false
    override suspend fun authenticate(): Boolean {
        val ok = confirmed
        confirmed = false
        return ok
    }
}
