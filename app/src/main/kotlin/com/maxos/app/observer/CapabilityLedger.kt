package com.maxos.app.observer

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Storage for capability records and their history. [SqliteCapabilityDb] on the phone, a map in tests. */
interface CapabilityDb {
    fun all(): List<CapabilityRecord>
    fun get(rowId: Long): CapabilityRecord?
    fun byKey(key: String): CapabilityRecord?
    fun insert(r: CapabilityRecord): Long
    fun update(r: CapabilityRecord)
    fun addEvent(e: CapabilityEvent)
    fun events(rowId: Long): List<CapabilityEvent>
    fun clear()
}

/**
 * The rules for the backlog: one record per underlying gap, counts and dates kept honest, resolved
 * gaps that fail again are reopened with their history, and VERIFIED needs evidence.
 */
class CapabilityLedger(private val db: CapabilityDb, private val clock: () -> Long = { System.currentTimeMillis() }) {
    private val _version = MutableStateFlow(0L)

    /** Bumps on every write, so an open report refreshes without polling. */
    val version: StateFlow<Long> = _version

    @Synchronized
    fun record(o: Observation): CapabilityRecord {
        val now = clock()
        val match = db.byKey(o.capabilityKey) ?: similar(o)
        if (match == null) {
            val fresh = CapabilityRecord(
                rowId = 0, capabilityKey = o.capabilityKey, conversationId = o.conversationId, title = o.title,
                category = o.category, priority = o.priority, status = GapStatus.OPEN, userRequest = o.userRequest,
                maxResponseSummary = o.maxResponseSummary, missingCapability = o.missingCapability, rootCause = o.rootCause,
                rootCauseVerified = o.rootCause != null && o.rootCauseVerified, requiredComponent = o.requiredComponent,
                recommendedSolution = o.recommendedSolution, affectedPlatform = o.affectedPlatform, occurrenceCount = 1,
                firstDetectedAt = now, lastDetectedAt = now, resolutionNotes = null, createdAt = now, updatedAt = now
            )
            val id = db.insert(fresh)
            db.addEvent(CapabilityEvent(id, now, "observed", evidence(o)))
            bump()
            return fresh.copy(rowId = id)
        }
        val count = match.occurrenceCount + 1
        var priority = minOf(match.priority, o.priority)
        // Repeats make a gap more urgent: one level at 3 sightings (no further than P1), another at 10.
        if (count == RAISE_AT) priority = maxOf(priority.raised(), minOf(priority, GapPriority.P1))
        if (count == RAISE_AGAIN_AT) priority = priority.raised()
        val reopen = match.status == GapStatus.RESOLVED || match.status == GapStatus.VERIFIED
        val cause = match.rootCause.takeIf { match.rootCauseVerified } ?: o.rootCause ?: match.rootCause
        val merged = match.copy(
            conversationId = o.conversationId.ifEmpty { match.conversationId },
            priority = priority,
            status = if (reopen) GapStatus.OPEN else match.status,
            occurrenceCount = count,
            lastDetectedAt = now,
            rootCause = cause,
            rootCauseVerified = match.rootCauseVerified || (o.rootCauseVerified && o.rootCause != null),
            userRequest = o.userRequest.ifEmpty { match.userRequest },
            maxResponseSummary = o.maxResponseSummary.ifEmpty { match.maxResponseSummary },
            updatedAt = now
        )
        db.update(merged)
        db.addEvent(CapabilityEvent(match.rowId, now, "observed", evidence(o)))
        if (reopen) db.addEvent(CapabilityEvent(match.rowId, now, "reopened", "Was ${match.status}; failed again. Earlier notes: ${match.resolutionNotes ?: "none"}"))
        bump()
        return merged
    }

    /**
     * Changes a record's status. VERIFIED needs evidence text and a record that was resolved first;
     * reopening sets OPEN. Returns the error, or null when done.
     */
    @Synchronized
    fun setStatus(rowId: Long, status: GapStatus, note: String? = null): String? {
        val r = db.get(rowId) ?: return "No such record."
        val clean = note?.let { Redactor.clean(it, 1_000) }?.takeIf { it.isNotEmpty() }
        if (status == GapStatus.VERIFIED) {
            if (r.status != GapStatus.RESOLVED && r.status != GapStatus.VERIFIED) return "Mark it Resolved first, then verify it."
            if (clean == null) return "Describe the execution evidence that shows it works."
        }
        val now = clock()
        val notes = if (clean == null) r.resolutionNotes else listOfNotNull(r.resolutionNotes, "[${stamp(now)}] $status: $clean").joinToString("\n")
        db.update(r.copy(status = status, resolutionNotes = notes, updatedAt = now))
        db.addEvent(CapabilityEvent(rowId, now, "status", "${r.status} -> $status" + (clean?.let { ": $it" } ?: "")))
        bump()
        return null
    }

    @Synchronized
    fun addNote(rowId: Long, note: String): String? {
        val r = db.get(rowId) ?: return "No such record."
        val clean = Redactor.clean(note, 1_000).ifEmpty { return "The note is empty." }
        val now = clock()
        db.update(r.copy(resolutionNotes = listOfNotNull(r.resolutionNotes, "[${stamp(now)}] $clean").joinToString("\n"), updatedAt = now))
        db.addEvent(CapabilityEvent(rowId, now, "note", clean))
        bump()
        return null
    }

    @Synchronized
    fun clear() {
        db.clear()
        bump()
    }

    fun records(): List<CapabilityRecord> = sorted(db.all())

    fun events(rowId: Long) = db.events(rowId)

    /** The capability keys a model should reuse, most recent first. */
    fun knownKeys(limit: Int = 40): List<String> = db.all().sortedByDescending { it.lastDetectedAt }.take(limit).map { it.capabilityKey }

    private fun similar(o: Observation): CapabilityRecord? {
        val text = "${o.capabilityKey} ${o.missingCapability}"
        return db.all().map { it to CapabilityKeys.similarity(text, "${it.capabilityKey} ${it.missingCapability}") }
            .filter { it.second >= SIMILAR }
            .maxByOrNull { it.second }?.first
    }

    private fun evidence(o: Observation) = listOf(o.userRequest, o.maxResponseSummary).filter { it.isNotEmpty() }.joinToString(" → ").take(400)

    private fun bump() {
        _version.value = _version.value + 1
    }

    companion object {
        private const val SIMILAR = 0.6
        private const val RAISE_AT = 3
        private const val RAISE_AGAIN_AT = 10

        /** Unresolved first by priority and occurrences, then the closed ones, newest first. */
        fun sorted(list: List<CapabilityRecord>): List<CapabilityRecord> {
            val (open, closed) = list.partition { it.status.unresolved }
            return open.sortedWith(compareBy<CapabilityRecord> { it.priority.ordinal }.thenByDescending { it.occurrenceCount }.thenByDescending { it.lastDetectedAt }) +
                closed.sortedByDescending { it.updatedAt }
        }

        fun stamp(ms: Long): String = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss xxx", Locale.ROOT).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(ms))
    }
}

/** The plain-text engineering report, generated from the records every time. */
object CapabilityReport {
    const val FILE_NAME = "max-capability-observations.txt"
    private val RULE = "=".repeat(60)

    fun render(records: List<CapabilityRecord>, observerStatus: String, now: Long): String {
        val sorted = CapabilityLedger.sorted(records)
        val sb = StringBuilder()
        sb.append(RULE).append('\n')
        sb.append("MAX CAPABILITY OBSERVER — ENGINEERING IMPROVEMENT REPORT\n")
        sb.append(RULE).append("\n\n")
        sb.append("Generated At: ").append(CapabilityLedger.stamp(now)).append('\n')
        sb.append("Observer Status: ").append(observerStatus).append('\n')
        sb.append("Total Capability Gaps: ").append(sorted.size).append('\n')
        sb.append("Open Capability Gaps: ").append(sorted.count { it.status.unresolved }).append('\n')
        sb.append("Resolved Capability Gaps: ").append(sorted.count { it.status == GapStatus.RESOLVED || it.status == GapStatus.VERIFIED }).append('\n')
        val dismissed = sorted.count { it.status == GapStatus.DISMISSED }
        if (dismissed > 0) sb.append("Dismissed Capability Gaps: ").append(dismissed).append('\n')
        if (sorted.isEmpty()) sb.append("\nNo capability gaps have been observed yet.\n")
        for (r in sorted) {
            sb.append('\n').append(RULE).append('\n')
            sb.append("CAPABILITY ID: ").append(r.id).append('\n')
            sb.append(RULE).append("\n\n")
            field(sb, "TITLE", r.title)
            field(sb, "CATEGORY", r.category.name)
            field(sb, "PRIORITY", "${r.priority.name} — ${r.priority.label}")
            field(sb, "STATUS", r.status.name)
            field(sb, "USER REQUEST", r.userRequest.ifEmpty { "(not recorded)" })
            field(sb, "MAX RESPONSE", r.maxResponseSummary.ifEmpty { "(not recorded)" })
            field(sb, "MISSING CAPABILITY", r.missingCapability)
            field(sb, "ROOT CAUSE", r.rootCause ?: "Not established.")
            field(sb, "ROOT CAUSE VERIFIED", if (r.rootCauseVerified) "YES" else "NO")
            field(sb, "REQUIRED COMPONENT", r.requiredComponent)
            field(sb, "RECOMMENDED IMPLEMENTATION", r.recommendedSolution)
            field(sb, "AFFECTED PLATFORM", r.affectedPlatform)
            field(sb, "OCCURRENCE COUNT", r.occurrenceCount.toString())
            field(sb, "FIRST DETECTED", CapabilityLedger.stamp(r.firstDetectedAt))
            field(sb, "LAST DETECTED", CapabilityLedger.stamp(r.lastDetectedAt))
            r.resolutionNotes?.let { field(sb, "RESOLUTION NOTES", it) }
        }
        sb.append('\n').append(RULE).append('\n')
        sb.append("END OF REPORT\n")
        sb.append(RULE).append('\n')
        return sb.toString()
    }

    private fun field(sb: StringBuilder, name: String, value: String) {
        sb.append(name).append(":\n").append(value).append("\n\n")
    }
}
