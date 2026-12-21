package com.maxos.app.storage

/** Parses exported password CSVs. Contents are read by app code only: never logged, never sent to a model. */
object VaultImporter {
    private val HEADERS = mapOf(
        "name" to "label", "title" to "label", "url" to "appOrSite", "site" to "appOrSite",
        "username" to "username", "user" to "username", "email" to "username",
        "password" to "secret", "note" to "note"
    )
    private val REQUIRED = setOf("appOrSite", "username", "secret")

    data class Result(val entries: List<VaultEntry>, val duplicates: Int, val skipped: Int)

    fun parse(csv: String): Result {
        val rows = parseCsv(csv)
        if (rows.isEmpty()) return Result(emptyList(), 0, 0)
        val header = rows.first().map { it.trim().lowercase() }
        val columns = header.mapNotNull { HEADERS[it] }
        if (!REQUIRED.all { it in columns }) return Result(emptyList(), 0, rows.size - 1)
        val seen = HashSet<String>()
        val out = ArrayList<VaultEntry>()
        var duplicates = 0
        var skipped = 0
        rows.drop(1).forEach { row ->
            val fields = HashMap<String, String>()
            columns.forEachIndexed { i, key -> if (i < row.size) fields[key] = row[i] }
            val label = fields["label"]?.takeIf { it.isNotBlank() } ?: fields["appOrSite"].orEmpty()
            val site = fields["appOrSite"].orEmpty()
            val user = fields["username"].orEmpty()
            val secret = fields["secret"].orEmpty()
            if (site.isBlank() || user.isBlank() || secret.isBlank()) {
                skipped++
                return@forEach
            }
            if (!seen.add("$site|$user")) {
                duplicates++
                return@forEach
            }
            out += VaultEntry(label, user, site, secret)
        }
        return Result(out, duplicates, skipped)
    }

    /** RFC-4180 style: quoted fields, embedded commas and escaped quotes. */
    private fun parseCsv(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        val row = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (quoted) {
                if (c == '"' && i + 1 < text.length && text[i + 1] == '"') {
                    field.append('"')
                    i++
                } else if (c == '"') {
                    quoted = false
                } else {
                    field.append(c)
                }
            } else {
                when (c) {
                    '"' -> quoted = true

                    ',' -> {
                        row += field.toString()
                        field.setLength(0)
                    }

                    '\n' -> {
                        row += field.toString().trimEnd('\r')
                        rows += row.toList()
                        row.clear()
                        field.setLength(0)
                    }

                    else -> field.append(c)
                }
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) {
            row += field.toString()
            rows += row.toList()
        }
        return rows
    }
}
