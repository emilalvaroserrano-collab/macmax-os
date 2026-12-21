package com.maxos.app.observer

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * `max_capability_observations` and its history in an app-private SQLite file, so records survive
 * restarts, crashes and conversation resets. Migrations go in [onUpgrade], one step per version.
 */
class SqliteCapabilityDb(context: Context) :
    SQLiteOpenHelper(context.applicationContext, FILE, null, VERSION),
    CapabilityDb {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE $TABLE (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                capability_key TEXT NOT NULL UNIQUE,
                conversation_id TEXT NOT NULL DEFAULT '',
                timestamp INTEGER NOT NULL,
                title TEXT NOT NULL,
                category TEXT NOT NULL,
                priority TEXT NOT NULL,
                status TEXT NOT NULL,
                user_request TEXT NOT NULL DEFAULT '',
                max_response_summary TEXT NOT NULL DEFAULT '',
                missing_capability TEXT NOT NULL,
                root_cause TEXT,
                root_cause_verified INTEGER NOT NULL DEFAULT 0,
                required_component TEXT NOT NULL,
                recommended_solution TEXT NOT NULL,
                affected_platform TEXT NOT NULL,
                occurrence_count INTEGER NOT NULL DEFAULT 1,
                first_detected_at INTEGER NOT NULL,
                last_detected_at INTEGER NOT NULL,
                resolution_notes TEXT,
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL
            )"""
        )
        db.execSQL("CREATE INDEX idx_capability_status_priority ON $TABLE(status, priority)")
        db.execSQL("CREATE INDEX idx_capability_last_detected ON $TABLE(last_detected_at)")
        db.execSQL(
            """CREATE TABLE $EVENTS (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                capability_id INTEGER NOT NULL REFERENCES $TABLE(id) ON DELETE CASCADE,
                at INTEGER NOT NULL,
                kind TEXT NOT NULL,
                detail TEXT NOT NULL
            )"""
        )
        db.execSQL("CREATE INDEX idx_capability_events ON $EVENTS(capability_id, at)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Version 1 is the first schema; add one block per future version here, never drop data.
    }

    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun all(): List<CapabilityRecord> = readableDatabase.query(TABLE, null, null, null, null, null, "id").use { c -> generateSequence { if (c.moveToNext()) row(c) else null }.toList() }

    override fun get(rowId: Long): CapabilityRecord? = readableDatabase.query(TABLE, null, "id = ?", arrayOf(rowId.toString()), null, null, null).use { c -> if (c.moveToFirst()) row(c) else null }

    override fun byKey(key: String): CapabilityRecord? = readableDatabase.query(TABLE, null, "capability_key = ?", arrayOf(key), null, null, null).use { c -> if (c.moveToFirst()) row(c) else null }

    override fun insert(r: CapabilityRecord): Long = writableDatabase.insertOrThrow(TABLE, null, values(r))

    override fun update(r: CapabilityRecord) {
        writableDatabase.update(TABLE, values(r), "id = ?", arrayOf(r.rowId.toString()))
    }

    override fun addEvent(e: CapabilityEvent) {
        writableDatabase.insert(
            EVENTS,
            null,
            ContentValues().apply {
                put("capability_id", e.rowId)
                put("at", e.at)
                put("kind", e.kind)
                put("detail", e.detail)
            }
        )
    }

    override fun events(rowId: Long): List<CapabilityEvent> = readableDatabase.query(EVENTS, null, "capability_id = ?", arrayOf(rowId.toString()), null, null, "at, id").use { c ->
        generateSequence {
            if (!c.moveToNext()) {
                null
            } else {
                CapabilityEvent(c.getLong(c.getColumnIndexOrThrow("capability_id")), c.getLong(c.getColumnIndexOrThrow("at")), c.getString(c.getColumnIndexOrThrow("kind")), c.getString(c.getColumnIndexOrThrow("detail")))
            }
        }.toList()
    }

    override fun clear() {
        writableDatabase.transaction {
            delete(EVENTS, null, null)
            delete(TABLE, null, null)
        }
    }

    private inline fun SQLiteDatabase.transaction(block: SQLiteDatabase.() -> Unit) {
        beginTransaction()
        try {
            block()
            setTransactionSuccessful()
        } finally {
            endTransaction()
        }
    }

    private fun values(r: CapabilityRecord) = ContentValues().apply {
        put("capability_key", r.capabilityKey)
        put("conversation_id", r.conversationId)
        put("timestamp", r.lastDetectedAt)
        put("title", r.title)
        put("category", r.category.name)
        put("priority", r.priority.name)
        put("status", r.status.name)
        put("user_request", r.userRequest)
        put("max_response_summary", r.maxResponseSummary)
        put("missing_capability", r.missingCapability)
        put("root_cause", r.rootCause)
        put("root_cause_verified", if (r.rootCauseVerified) 1 else 0)
        put("required_component", r.requiredComponent)
        put("recommended_solution", r.recommendedSolution)
        put("affected_platform", r.affectedPlatform)
        put("occurrence_count", r.occurrenceCount)
        put("first_detected_at", r.firstDetectedAt)
        put("last_detected_at", r.lastDetectedAt)
        put("resolution_notes", r.resolutionNotes)
        put("created_at", r.createdAt)
        put("updated_at", r.updatedAt)
    }

    private fun row(c: Cursor): CapabilityRecord {
        fun s(n: String) = c.getString(c.getColumnIndexOrThrow(n))
        fun l(n: String) = c.getLong(c.getColumnIndexOrThrow(n))
        return CapabilityRecord(
            rowId = l("id"),
            capabilityKey = s("capability_key"),
            conversationId = s("conversation_id"),
            title = s("title"),
            category = GapCategory.of(s("category")),
            priority = GapPriority.of(s("priority")),
            status = GapStatus.of(s("status")),
            userRequest = s("user_request"),
            maxResponseSummary = s("max_response_summary"),
            missingCapability = s("missing_capability"),
            rootCause = s("root_cause"),
            rootCauseVerified = l("root_cause_verified") == 1L,
            requiredComponent = s("required_component"),
            recommendedSolution = s("recommended_solution"),
            affectedPlatform = s("affected_platform"),
            occurrenceCount = l("occurrence_count").toInt(),
            firstDetectedAt = l("first_detected_at"),
            lastDetectedAt = l("last_detected_at"),
            resolutionNotes = s("resolution_notes"),
            createdAt = l("created_at"),
            updatedAt = l("updated_at")
        )
    }

    companion object {
        const val FILE = "max_capability_observer.db"
        const val TABLE = "max_capability_observations"
        const val EVENTS = "max_capability_events"
        const val VERSION = 1
    }
}
