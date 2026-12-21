package com.maxos.app.observer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CapabilityLedgerTest {
    private var now = 1_000_000L
    private val db = MemoryCapabilityDb()
    private val ledger = CapabilityLedger(db) { now }

    private fun obs(key: String, missing: String = "Terminal command execution", priority: GapPriority = GapPriority.P2, cause: String? = null, verified: Boolean = false) = Observation(
        capabilityKey = key,
        title = "MAX cannot run terminal commands",
        category = GapCategory.MISSING_TOOL,
        priority = priority,
        userRequest = "Install the dependencies",
        maxResponseSummary = "Gave commands instead of running them",
        missingCapability = missing,
        rootCause = cause,
        rootCauseVerified = verified,
        requiredComponent = "Terminal connector",
        recommendedSolution = "Add a terminal tool",
        conversationId = "c1"
    )

    @Test fun sameGapIsCountedNotDuplicated() {
        val first = ledger.record(obs("terminal-execution"))
        now += 5_000
        val second = ledger.record(obs("terminal-execution"))
        assertEquals(1, ledger.records().size)
        assertEquals(first.rowId, second.rowId)
        assertEquals(2, second.occurrenceCount)
        assertEquals(1_000_000L, second.firstDetectedAt)
        assertEquals(1_005_000L, second.lastDetectedAt)
        assertEquals(2, ledger.events(first.rowId).count { it.kind == "observed" })
        assertEquals("CAP-000001", second.id)
    }

    @Test fun similarWordingMergesAndDifferentGapsStaySeparate() {
        ledger.record(obs("terminal-command-execution", missing = "Execute terminal commands"))
        ledger.record(obs("execute-terminal-commands", missing = "Terminal commands execution"))
        assertEquals(1, ledger.records().size)
        ledger.record(obs("calendar-sync", missing = "Sync with an outside calendar service"))
        assertEquals(2, ledger.records().size)
    }

    @Test fun repeatsRaisePriority() {
        ledger.record(obs("k", priority = GapPriority.P3))
        ledger.record(obs("k", priority = GapPriority.P3))
        assertEquals(GapPriority.P3, ledger.records().single().priority)
        ledger.record(obs("k", priority = GapPriority.P3))
        assertEquals(GapPriority.P2, ledger.records().single().priority)
        repeat(7) { ledger.record(obs("k", priority = GapPriority.P3)) }
        assertEquals(10, ledger.records().single().occurrenceCount)
        assertEquals(GapPriority.P1, ledger.records().single().priority)
        ledger.record(obs("k", priority = GapPriority.P0))
        assertEquals(GapPriority.P0, ledger.records().single().priority)
    }

    @Test fun resolvedGapThatFailsAgainIsReopenedWithHistory() {
        val r = ledger.record(obs("k"))
        assertNull(ledger.setStatus(r.rowId, GapStatus.RESOLVED, "Added a terminal tool in 0.8"))
        ledger.record(obs("k"))
        val after = ledger.records().single()
        assertEquals(GapStatus.OPEN, after.status)
        assertEquals(2, after.occurrenceCount)
        assertTrue(after.resolutionNotes!!.contains("Added a terminal tool"))
        val reopened = ledger.events(r.rowId).single { it.kind == "reopened" }
        assertTrue(reopened.detail.contains("RESOLVED"))
    }

    @Test fun dismissedStaysDismissedButCounts() {
        val r = ledger.record(obs("k"))
        ledger.setStatus(r.rowId, GapStatus.DISMISSED, "Not a gap")
        ledger.record(obs("k"))
        assertEquals(GapStatus.DISMISSED, ledger.records().single().status)
        assertEquals(2, ledger.records().single().occurrenceCount)
    }

    @Test fun verifiedNeedsResolvedAndEvidence() {
        val r = ledger.record(obs("k"))
        assertNotNull(ledger.setStatus(r.rowId, GapStatus.VERIFIED, "works"))
        ledger.setStatus(r.rowId, GapStatus.RESOLVED)
        assertNotNull(ledger.setStatus(r.rowId, GapStatus.VERIFIED, " "))
        assertNull(ledger.setStatus(r.rowId, GapStatus.VERIFIED, "Ran npm install through the new tool, exit 0"))
        assertEquals(GapStatus.VERIFIED, ledger.records().single().status)
        assertEquals("No such record.", ledger.setStatus(99, GapStatus.OPEN))
    }

    @Test fun rootCauseIsNeverClaimedWithoutOne() {
        val r = ledger.record(obs("k", cause = null, verified = true))
        assertFalse(r.rootCauseVerified)
        ledger.record(obs("k", cause = "No terminal tool is declared", verified = true))
        val after = ledger.records().single()
        assertEquals("No terminal tool is declared", after.rootCause)
        assertTrue(after.rootCauseVerified)
    }

    @Test fun writesBumpTheVersion() {
        val v = ledger.version.value
        ledger.record(obs("k"))
        assertTrue(ledger.version.value > v)
    }

    @Test fun reportListsOpenByPriorityThenClosed() {
        ledger.record(obs("low", missing = "Low thing", priority = GapPriority.P3))
        ledger.record(obs("high", missing = "High thing", priority = GapPriority.P1))
        val done = ledger.record(obs("done", missing = "Done thing", priority = GapPriority.P0))
        ledger.setStatus(done.rowId, GapStatus.RESOLVED, "fixed")
        ledger.record(obs("high", missing = "High thing", priority = GapPriority.P1))
        val text = CapabilityReport.render(ledger.records(), "ACTIVE", now)
        assertTrue(text.startsWith("=".repeat(60) + "\nMAX CAPABILITY OBSERVER — ENGINEERING IMPROVEMENT REPORT\n"))
        assertTrue(text.contains("Observer Status: ACTIVE\nTotal Capability Gaps: 3\nOpen Capability Gaps: 2\nResolved Capability Gaps: 1\n"))
        val order = Regex("CAPABILITY ID: (CAP-\\d+)").findAll(text).map { it.groupValues[1] }.toList()
        assertEquals(listOf("CAP-000002", "CAP-000001", "CAP-000003"), order)
        assertTrue(text.contains("PRIORITY:\nP1 — HIGH\n"))
        assertTrue(text.contains("OCCURRENCE COUNT:\n2\n"))
        assertTrue(text.contains("ROOT CAUSE VERIFIED:\nNO\n"))
        assertTrue(text.trimEnd().endsWith("END OF REPORT\n" + "=".repeat(60)))
    }

    @Test fun emptyReportSaysSo() {
        assertTrue(CapabilityReport.render(emptyList(), "IDLE", now).contains("No capability gaps have been observed yet."))
    }
}
