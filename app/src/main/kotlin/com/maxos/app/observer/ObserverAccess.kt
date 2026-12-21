package com.maxos.app.observer

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** A short-lived proof that the developer code was entered in this app process. */
class ObserverSession internal constructor(internal val token: String)

/**
 * The developer gate for the observer report. Only a PBKDF2 hash of the code ships with the app;
 * the code itself is never stored. Wrong codes are counted (persisted, so a restart doesn't reset
 * them) and lock the gate for longer each time. Unlocks live in memory only, so a restart, or 15
 * minutes, locks it again. This keeps the report away from someone holding the phone; it is not
 * a substitute for the phone's own lock screen.
 */
class ObserverAccess(
    private val load: (String) -> Long?,
    private val save: (String, Long) -> Unit,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val random: SecureRandom = SecureRandom()
) {
    private var session: Pair<String, Long>? = null

    sealed interface Result {
        data class Unlocked(val session: ObserverSession) : Result

        data class Wrong(val attemptsLeft: Int) : Result

        data class Locked(val untilMs: Long) : Result
    }

    @Synchronized
    fun unlock(code: String): Result {
        val now = clock()
        val until = load(KEY_UNTIL) ?: 0L
        if (now < until) return Result.Locked(until)
        if (matches(code)) {
            save(KEY_FAILS, 0)
            save(KEY_UNTIL, 0)
            val token = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
            session = token to now + SESSION_MS
            return Result.Unlocked(ObserverSession(token))
        }
        val fails = (load(KEY_FAILS) ?: 0L) + 1
        save(KEY_FAILS, fails)
        if (fails % MAX_TRIES == 0L) {
            val rounds = (fails / MAX_TRIES).toInt().coerceAtMost(6)
            val lock = now + LOCKOUT_MS * (1L shl (rounds - 1))
            save(KEY_UNTIL, lock)
            return Result.Locked(lock)
        }
        return Result.Wrong(MAX_TRIES - (fails % MAX_TRIES).toInt())
    }

    /** True only for the live session handed out by the last unlock, before it expires. */
    @Synchronized
    fun valid(s: ObserverSession?): Boolean {
        val (token, expires) = session ?: return false
        if (s == null || clock() >= expires) return false
        return MessageDigest.isEqual(token.toByteArray(), s.token.toByteArray())
    }

    @Synchronized
    fun lock() {
        session = null
    }

    private fun matches(code: String): Boolean {
        if (!code.matches(Regex("^\\d{4,12}$"))) return false
        val spec = PBEKeySpec(code.toCharArray(), Base64.getDecoder().decode(SALT), ITERATIONS, 256)
        val got = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        spec.clearPassword()
        return MessageDigest.isEqual(got, Base64.getDecoder().decode(HASH))
    }

    companion object {
        private const val SALT = "FcRvXEc+c1M0LHhfcD58nQ=="
        private const val HASH = "4hn0NSHoNoDzhJPJ4pLkl7bhAeaV4cNkknrhXSDESWo="
        private const val ITERATIONS = 150_000
        const val MAX_TRIES = 5
        const val LOCKOUT_MS = 5 * 60_000L
        const val SESSION_MS = 15 * 60_000L
        private const val KEY_FAILS = "observer_fails"
        private const val KEY_UNTIL = "observer_locked_until"
    }
}

/** Raised when report data is asked for without a valid unlocked session. */
class ObserverLocked : IllegalStateException("The capability observer is locked.")

/**
 * The only way to read or change capability records from the UI. Every call checks the session,
 * so the records can't be reached by skipping the unlock screen.
 */
class ObserverReports(private val access: ObserverAccess, private val ledger: CapabilityLedger, private val status: () -> String, private val clock: () -> Long = { System.currentTimeMillis() }) {
    private fun check(s: ObserverSession?) {
        if (!access.valid(s)) throw ObserverLocked()
    }

    fun report(s: ObserverSession?): String {
        check(s)
        return CapabilityReport.render(ledger.records(), status(), clock())
    }

    fun records(s: ObserverSession?): List<CapabilityRecord> {
        check(s)
        return ledger.records()
    }

    fun history(s: ObserverSession?, rowId: Long): List<CapabilityEvent> {
        check(s)
        return ledger.events(rowId)
    }

    fun setStatus(s: ObserverSession?, rowId: Long, status: GapStatus, note: String? = null): String? {
        check(s)
        return ledger.setStatus(rowId, status, note)
    }

    fun addNote(s: ObserverSession?, rowId: Long, note: String): String? {
        check(s)
        return ledger.addNote(rowId, note)
    }

    fun clearAll(s: ObserverSession?) {
        check(s)
        ledger.clear()
    }
}
