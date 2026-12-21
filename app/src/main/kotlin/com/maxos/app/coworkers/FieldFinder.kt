package com.maxos.app.coworkers

/** What a form control needs done to it. */
enum class FieldKind { TEXT, TOGGLE, CHOICE, PICKER, OTHER }

/** Matches the words people use for a field ("To", "First name") to the control on screen. */
object FieldFinder {
    private const val NEAR_PX = 240
    private val DATE_TIME = Regex("\\b(date|time|birthday|birth date|month|year)\\b|DatePicker|TimePicker", RegexOption.IGNORE_CASE)

    fun kind(n: UiNode): FieldKind = when {
        n.className.endsWith("Spinner") -> if (DATE_TIME.containsMatchIn(n.hint.orEmpty())) FieldKind.PICKER else FieldKind.CHOICE
        n.editable -> FieldKind.TEXT
        n.checkable -> FieldKind.TOGGLE
        DATE_TIME.containsMatchIn("${n.label} ${n.hint.orEmpty()} ${n.className}") -> FieldKind.PICKER
        n.clickable -> FieldKind.CHOICE
        else -> FieldKind.OTHER
    }

    /** The text that names [field]: on its row to the left, or just above it. */
    fun labelFor(field: UiNode, nodes: Collection<UiNode>): String? {
        val texts = nodes.filter { it !== field && it.label.isNotEmpty() && !it.interactive && !it.encloses(field) }
        val beside = texts.filter { it.sameRow(field) && it.right <= field.left + field.height / 2 && it.left < field.left }.maxByOrNull { it.right }
        val above = texts.filter { it.bottom <= field.top + it.height / 2 && field.top - it.bottom <= NEAR_PX && it.left < field.right && it.right > field.left }.maxByOrNull { it.bottom }
        return (beside ?: above)?.label
    }

    /** Finds the control called [target]. With [textOnly], only places to type into count. */
    fun resolve(target: String, index: Map<String, UiNode>, textOnly: Boolean): Resolution {
        index[target.trim().lowercase()]?.let { n ->
            val id = target.trim().lowercase()
            if (!textOnly || n.editable) return Resolution.Found(id, n)
            // An id of a wrapper or a label: use the field inside it or next to it.
            index.entries.singleOrNull { it.value.editable && n.encloses(it.value) }?.let { return Resolution.Found(it.key, it.value) }
            if (n.label.isEmpty()) return Resolution.NotFound
            return resolve(n.label, index - id, true)
        }
        val want = norm(target)
        if (want.isEmpty()) return Resolution.NotFound
        val fields = index.filter { (_, n) -> n.editable || (!textOnly && (n.checkable || n.className.endsWith("Spinner"))) }
        val buttons = if (textOnly) emptyMap() else index.filter { (_, n) -> n.clickable && !n.editable && !n.checkable }
        fun names(n: UiNode) = listOfNotNull(n.label.takeUnless { n.password }, n.hint, n.viewId?.substringAfter('/')?.replace('_', ' ')).map(::norm)
        val steps = listOf<() -> Map<String, UiNode>>(
            { fields.filter { want in names(it.value) } },
            { fields.filter { e -> labelFor(e.value, index.values)?.let(::norm) == want } },
            { fields.filter { e -> e.value.checkable && index.values.any { norm(it.label) == want && it.sameRow(e.value) } } },
            { fields.filter { e -> names(e.value).any { want in it } } },
            { fields.filter { e -> labelFor(e.value, index.values)?.let(::norm)?.contains(want) == true } },
            { fields.filter { e -> e.value.checkable && index.values.any { want in norm(it.label) && it.sameRow(e.value) } } },
            { buttons.filter { want in names(it.value) } },
            { buttons.filter { e -> labelFor(e.value, index.values)?.let(::norm) == want } }
        )
        for (s in steps) {
            val hits = s()
            if (hits.size == 1) return hits.entries.single().let { Resolution.Found(it.key, it.value) }
            if (hits.size > 1) return Resolution.Ambiguous(hits.keys.take(5).map { it.describe(index) })
        }
        return Resolution.NotFound
    }

    /** The one text field the user's own [words] point to, or null. */
    fun fromWords(words: String, index: Map<String, UiNode>): Pair<String, UiNode>? {
        val said = words(words)
        val scored = index.entries.filter { it.value.editable }.map { e ->
            val name = words("${labelFor(e.value, index.values).orEmpty()} ${e.value.hint.orEmpty()}")
            e to name.count { it in said }
        }
        val best = scored.maxOfOrNull { it.second }?.takeIf { it > 0 } ?: return null
        return scored.filter { it.second == best }.singleOrNull()?.first?.toPair()
    }

    /** Ids of the places to type into, for the model to choose from. */
    fun textFields(index: Map<String, UiNode>): List<String> = index.filter { it.value.editable }.keys.take(8).map { it.describe(index) }

    private fun String.describe(index: Map<String, UiNode>): String {
        val n = index.getValue(this)
        val name = n.hint ?: labelFor(n, index.values) ?: n.label.takeUnless { n.password }.orEmpty()
        return "$this \"${name.take(30)}\""
    }

    private fun words(s: String) = Regex("[\\p{L}\\d]{2,}").findAll(s.lowercase()).map { it.value }.toSet()
    private fun norm(s: String) = s.lowercase().trim { !it.isLetterOrDigit() }.replace(Regex("\\s+"), " ")
    private val UiNode.height get() = bottom - top
    private fun UiNode.sameRow(o: UiNode) = minOf(bottom, o.bottom) - maxOf(top, o.top) >= minOf(height, o.height) / 2 && minOf(height, o.height) > 0
    private fun UiNode.encloses(o: UiNode) = this !== o && left <= o.left && top <= o.top && right >= o.right && bottom >= o.bottom
}
