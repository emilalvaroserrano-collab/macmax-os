package com.maxos.app.observer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ObserverAccessTest {
    private var now = 10_000_000L
    private val prefs = HashMap<String, Long>()
    private fun gate() = ObserverAccess({ prefs[it] }, { k, v -> prefs[k] = v }, { now })
    private val ledger = CapabilityLedger(MemoryCapabilityDb()) { now }
    private fun reports(gate: ObserverAccess) = ObserverReports(gate, ledger, { "ACTIVE" }) { now }

    private fun obs() = Observation("k", "MAX cannot do x", GapCategory.MISSING_TOOL, GapPriority.P2, "u", "m", "x", null, false, "c", "r", conversationId = "c")

    private fun unlock(g: ObserverAccess) = (g.unlock("120221") as ObserverAccess.Result.Unlocked).session

    @Test fun correctCodeUnlocksAndWrongCodeDoesNot() {
        val g = gate()
        assertTrue(g.unlock("120221") is ObserverAccess.Result.Unlocked)
        assertEquals(ObserverAccess.Result.Wrong(4), gate().unlock("000000"))
        assertTrue(g.unlock("12022") is ObserverAccess.Result.Wrong)
        assertTrue(g.unlock("abcdef") is ObserverAccess.Result.Wrong)
        assertTrue(g.unlock("") is ObserverAccess.Result.Wrong)
    }

    @Test fun codeIsNotStoredAnywhere() {
        val src = java.io.File("src/main/kotlin/com/maxos/app/observer").walk().filter { it.isFile }.joinToString("\n") { it.readText() }
        assertFalse(src.contains("120221"))
        val assets = java.io.File("src/main").walk().filter { it.isFile && it.extension in setOf("js", "html", "xml", "json", "kt") }.filter { !it.path.contains("/observer/") }
        assets.forEach { assertFalse("${it.path} must not contain the code", it.readText().contains("120221")) }
    }

    @Test fun lockedReportsRefuseEverything() {
        val g = gate()
        val r = reports(g)
        ledger.record(obs())
        val calls: List<() -> Any?> = listOf(
            { r.report(null) },
            { r.records(null) },
            { r.history(null, 1) },
            { r.setStatus(null, 1, GapStatus.RESOLVED) },
            { r.addNote(null, 1, "x") },
            { r.clearAll(null) }
        )
        calls.forEach { call ->
            try {
                call()
                fail("expected locked")
            } catch (e: ObserverLocked) {
                assertNotNull(e.message)
            }
        }
        assertEquals(1, ledger.records().size)
        // A session from another gate, or after lock(), is no good either.
        val other = unlock(gate())
        try {
            r.report(other)
            fail("expected locked")
        } catch (e: ObserverLocked) {
            // expected
        }
    }

    @Test fun unlockedSessionReadsAndTracks() {
        val g = gate()
        val r = reports(g)
        val s = unlock(g)
        val row = ledger.record(obs()).rowId
        assertTrue(r.report(s).contains("CAP-000001"))
        assertEquals(null, r.setStatus(s, row, GapStatus.INVESTIGATING, "looking"))
        assertEquals(GapStatus.INVESTIGATING, r.records(s).single().status)
        r.clearAll(s)
        assertTrue(r.records(s).isEmpty())
    }

    @Test fun lockAndExpiryEndTheSession() {
        val g = gate()
        val s = unlock(g)
        assertTrue(g.valid(s))
        g.lock()
        assertFalse(g.valid(s))
        val s2 = unlock(g)
        now += ObserverAccess.SESSION_MS - 1
        assertTrue(g.valid(s2))
        now += 2
        assertFalse(g.valid(s2))
    }

    @Test fun restartLocksAgain() {
        val g = gate()
        val s = unlock(g)
        assertFalse("a new process has no session", gate().valid(s))
    }

    @Test fun repeatedWrongCodesLockOutEvenWithTheRightCodeAndSurviveRestarts() {
        var g = gate()
        repeat(4) { assertTrue(g.unlock("111111") is ObserverAccess.Result.Wrong) }
        val locked = g.unlock("111111") as ObserverAccess.Result.Locked
        assertEquals(now + ObserverAccess.LOCKOUT_MS, locked.untilMs)
        g = gate()
        assertTrue(g.unlock("120221") is ObserverAccess.Result.Locked)
        now += ObserverAccess.LOCKOUT_MS + 1
        assertTrue(g.unlock("120221") is ObserverAccess.Result.Unlocked)
        // success clears the count
        repeat(4) { g.unlock("222222") }
        assertTrue(g.unlock("120221") is ObserverAccess.Result.Unlocked)
        repeat(5) { g.unlock("333333") }
        now += ObserverAccess.LOCKOUT_MS + 1
        repeat(4) { g.unlock("333333") }
        val second = g.unlock("333333") as ObserverAccess.Result.Locked
        assertEquals("the second lockout is twice as long", now + 2 * ObserverAccess.LOCKOUT_MS, second.untilMs)
    }
}
