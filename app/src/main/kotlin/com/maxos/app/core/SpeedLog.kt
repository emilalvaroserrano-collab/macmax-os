package com.maxos.app.core

import kotlin.math.ceil
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** How fast Max's actions are (A2): the last 50, with p50/p90/p95 per tool for Diagnostics. */
object SpeedLog {
    data class Sample(val tool: String, val ms: Long, val bytes: Int = 0)

    data class Stats(val count: Int, val p50: Long, val p90: Long, val p95: Long)

    const val KEEP = 50
    private val _samples = MutableStateFlow<List<Sample>>(emptyList())
    val samples: StateFlow<List<Sample>> = _samples

    fun record(tool: String, ms: Long, bytes: Int = 0) {
        _samples.update { (it + Sample(tool, ms.coerceAtLeast(0), bytes)).takeLast(KEEP) }
    }

    /** p50/p90/p95 of the last 50 actions, grouped by tool, sorted by name. */
    fun stats(): Map<String, Stats> = _samples.value.groupBy { it.tool }.mapValues { (_, s) -> of(s.map { it.ms }) }.toSortedMap()

    fun of(values: List<Long>): Stats {
        if (values.isEmpty()) return Stats(0, 0, 0, 0)
        val sorted = values.sorted()
        fun p(q: Double): Long = sorted[(ceil(sorted.size * q).toInt() - 1).coerceIn(0, sorted.lastIndex)]
        return Stats(sorted.size, p(0.5), p(0.9), p(0.95))
    }

    fun reset() {
        _samples.value = emptyList()
    }
}
