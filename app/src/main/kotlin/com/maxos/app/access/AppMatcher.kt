package com.maxos.app.access

data class LaunchableApp(val label: String, val packageName: String)

/** Fuzzy launcher match for `open_app`: best tier wins; several in one tier are ambiguous. */
object AppMatcher {
    fun match(query: String, apps: List<LaunchableApp>): List<LaunchableApp> {
        val q = norm(query)
        if (q.isEmpty()) return emptyList()
        val tiers = listOf<(String) -> Boolean>(
            { it == q },
            { it.startsWith(q) },
            { it.contains(q) || (it.length >= 4 && q.contains(it)) },
            { q.length >= 4 && distance(it, q) <= q.length / 4 }
        )
        for (t in tiers) {
            val hits = apps.filter { t(norm(it.label)) }.distinctBy { it.packageName }
            if (hits.isNotEmpty()) return hits
        }
        return emptyList()
    }

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    private fun distance(a: String, b: String): Int {
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            prev = cur
        }
        return prev[b.length]
    }
}
