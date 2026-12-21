package com.maxos.app.coworkers

/** Result of reading the screen (§5.1). [index] is valid until the next read. */
data class ScreenRead(
    val text: String,
    val index: Map<String, UiNode>,
    val hash: Int,
    val secure: Boolean,
    val packageName: String?,
    val mapId: String? = null,
    val navigationHint: String? = null,
    val window: WindowContext? = null
) {
    fun withHints(): String = navigationHint?.let { "$text\n$it" } ?: text

    companion object {
        val SECURE = ScreenRead("""{"secure":true}""", emptyMap(), 0, true, null)
    }
}

sealed interface Resolution {
    data class Found(val id: String, val node: UiNode) : Resolution
    data class Ambiguous(val candidates: List<String>) : Resolution
    data object NotFound : Resolution
}

object ScreenFormatter {
    private const val MAX_TEXT = 60

    /** System bars. Only in the system's own window: apps use such names for their content too. */
    private const val SYSTEM_UI = "com.android.systemui"
    private val NOISE = Regex("status_bar|statusbar|navigation_bar|navigationbar|system_icons|battery|clock")

    fun format(root: UiNode, activity: String? = null, interactiveOnly: Boolean = false, maxNodes: Int = 300): ScreenRead {
        val index = LinkedHashMap<String, UiNode>()
        var n = 0

        fun walk(node: UiNode, rowLabel: String) {
            if (!node.visible) return
            if (node.packageName == SYSTEM_UI && node.viewId?.let { NOISE.containsMatchIn(it) } == true) return
            if (index.size < maxNodes) {
                // A button already shows its child's text; listing both makes every label ambiguous.
                val keep = node.interactive || (!interactiveOnly && node.label.isNotEmpty() && node.label != rowLabel)
                if (keep && node.area > 0) {
                    val id = "n${++n}"
                    index[id] = node
                }
            }
            node.children.forEach { walk(it, if (node.clickable) node.label else rowLabel) }
        }
        walk(root, "")

        val pkg = root.packageName.ifBlank { null }
        val header = "APP ${root.packageName}" + (activity?.let { "/$it" } ?: "")
        val lines = index.map { (id, node) ->
            // An empty box says nothing; name it after the label beside it.
            line(id, node, if (node.editable && (node.label.isEmpty() || node.password)) FieldFinder.labelFor(node, index.values) else null)
        }
        val body = lines.ifEmpty { listOf("(no labelled elements; use look_at_screen)") }
        val text = (listOf(header) + body).joinToString("\n")
        return ScreenRead(text, index, text.hashCode(), false, pkg)
    }

    private fun line(id: String, n: UiNode, name: String?): String {
        val kind = when {
            n.editable -> "input"
            n.clickable || n.longClickable -> "btn"
            n.scrollable -> "list"
            else -> "txt"
        }
        val flags = buildList {
            if (n.clickable) add("clk")
            if (n.editable) add("edit")
            if (n.focused) add("foc")
            if (n.password) add("pwd")
            if (n.scrollable) add("scr")
            if (n.checked) add("chk")
        }
        val label = if (n.password) {
            ""
        } else {
            n.label.replace('\n', ' ').let {
                if (it.length > MAX_TEXT) it.take(MAX_TEXT - 1) + "…" else it
            }
        }
        return buildString {
            append(id).append(' ').append(kind)
            if (label.isNotEmpty()) append(" \"").append(label.replace("\"", "'")).append('"')
            if (name != null) append(" for \"").append(name.take(MAX_TEXT).replace("\"", "'")).append('"')
            if (flags.isNotEmpty()) append(' ').append(flags.joinToString(" "))
        }
    }

    /** Resolve an id like n12 or visible text against [index]. */
    fun resolve(target: String, index: Map<String, UiNode>): Resolution {
        val t = target.trim()
        index[t.lowercase()]?.let { return Resolution.Found(t.lowercase(), it) }
        for (match in listOf<(String) -> Boolean>({ it.equals(t, true) }, { it.contains(t, true) })) {
            val hits = index.filter { (_, v) -> v.label.isNotEmpty() && match(v.label) }
            val one = hits.entries.singleOrNull() ?: hits.entries.singleOrNull { it.value.interactive }
            if (one != null) return Resolution.Found(one.key, one.value)
            if (hits.size > 1) return Resolution.Ambiguous(hits.keys.take(5).map { "$it \"${index.getValue(it).label.take(30)}\"" })
        }
        return Resolution.NotFound
    }
}
