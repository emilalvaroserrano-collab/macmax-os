package com.maxos.app.observer

/** In-memory [CapabilityDb] for logic tests; the SQLite one is tested separately. */
class MemoryCapabilityDb : CapabilityDb {
    private val rows = LinkedHashMap<Long, CapabilityRecord>()
    private val events = ArrayList<CapabilityEvent>()
    private var next = 1L

    override fun all() = rows.values.toList()
    override fun get(rowId: Long) = rows[rowId]
    override fun byKey(key: String) = rows.values.firstOrNull { it.capabilityKey == key }
    override fun insert(r: CapabilityRecord): Long {
        check(byKey(r.capabilityKey) == null) { "capability_key must be unique" }
        val id = next++
        rows[id] = r.copy(rowId = id)
        return id
    }
    override fun update(r: CapabilityRecord) {
        rows[r.rowId] = r
    }
    override fun addEvent(e: CapabilityEvent) {
        events += e
    }
    override fun events(rowId: Long) = events.filter { it.rowId == rowId }
    override fun clear() {
        rows.clear()
        events.clear()
    }
}
