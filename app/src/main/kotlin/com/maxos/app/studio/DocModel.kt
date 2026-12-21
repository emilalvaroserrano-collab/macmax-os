package com.maxos.app.studio

import com.maxos.app.studio.StudioValidator.number
import com.maxos.app.studio.StudioValidator.text
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** A cell name such as B12: column and row from 0. Sheets go up to column AX (50) and row 10,000. */
data class CellRef(val col: Int, val row: Int) {
    val name: String get() = column(col) + (row + 1)

    companion object {
        const val MAX_COLS = 50
        const val MAX_ROWS = 10_000
        private val PATTERN = Regex("^\\$?([A-Z]{1,3})\\$?([1-9][0-9]{0,5})$")

        fun parse(ref: String): CellRef? {
            val m = PATTERN.matchEntire(ref.uppercase(Locale.ROOT)) ?: return null
            var col = 0
            for (c in m.groupValues[1]) col = col * 26 + (c - 'A' + 1)
            val row = m.groupValues[2].toInt() - 1
            return CellRef(col - 1, row).takeIf { it.col < MAX_COLS && it.row < MAX_ROWS }
        }

        fun column(index: Int): String {
            val sb = StringBuilder()
            var n = index + 1
            while (n > 0) {
                val r = (n - 1) % 26
                sb.insert(0, ('A' + r))
                n = (n - 1) / 26
            }
            return sb.toString()
        }

        /** "A" -> 0, for widths keyed by column letter. */
        fun columnIndex(letters: String): Int? = parse(letters.uppercase(Locale.ROOT) + "1")?.col
    }
}

/** Limits and allowed fields for documents, sheets and slides (JSON in, text rendered as text). */
object DocValidator {
    private val BLOCKS = setOf("heading", "paragraph", "bullets", "numbered", "table", "image", "quote", "page_break")
    private val BLOCK_FIELDS = setOf("type", "level", "text", "items", "rows", "image_ref", "bold", "italic", "align")
    private val SHEET_FIELDS = setOf("name", "cells", "widths", "number_formats")
    private val LAYOUTS = setOf("title", "bullets", "two_column", "image", "quote")
    private val SLIDE_FIELDS = setOf("layout", "title", "bullets", "left", "right", "image_ref", "notes")
    private val SHEET_NAME = Regex("^[^\\[\\]:*?/\\\\]{1,31}$")

    fun content(kind: String, content: JsonObject): String? = when (kind) {
        StudioKinds.DOC -> doc(content)
        StudioKinds.SHEET -> sheet(content)
        StudioKinds.SLIDES -> slides(content)
        else -> "Use doc, sheet or slides."
    }

    private fun doc(c: JsonObject): String? {
        val unknown = c.keys - setOf("blocks")
        if (unknown.isNotEmpty()) return "Unknown field ${unknown.first()} in the document."
        val blocks = c["blocks"] as? JsonArray ?: return "A doc needs content.blocks."
        if (blocks.size > 500) return "At most 500 blocks."
        var total = 0
        blocks.forEachIndexed { i, e ->
            val b = e as? JsonObject ?: return "Block $i must be an object."
            val extra = b.keys - BLOCK_FIELDS
            if (extra.isNotEmpty()) return "Unknown field ${extra.first()} on block $i."
            val type = text(b["type"]) ?: return "Block $i has no type."
            if (type !in BLOCKS) return "Unknown block type $type."
            b["level"]?.let { l -> if ((l as? JsonPrimitive)?.intOrNull !in 1..3) return "Heading level must be 1 to 3 on block $i." }
            b["align"]?.let { if (text(it) !in setOf("left", "center", "right")) return "Bad align on block $i." }
            b["image_ref"]?.let { if (text(it)?.let(StudioValidator.ID::matches) != true) return "Bad image_ref on block $i." }
            val t = plain(b["text"])
            if (t != null && t.length > 20_000) return "Block $i is too long."
            total += t?.length ?: 0
            (b["items"])?.let { items ->
                val a = items as? JsonArray ?: return "items must be a list on block $i."
                if (a.size > 200) return "At most 200 items on block $i."
                a.forEach { v ->
                    val s = plain(v) ?: return "items must be text on block $i."
                    if (s.length > 2_000) return "An item is too long on block $i."
                    total += s.length
                }
            }
            (b["rows"])?.let { rows ->
                val a = rows as? JsonArray ?: return "rows must be a list on block $i."
                if (a.size > 200) return "At most 200 table rows on block $i."
                a.forEach { r ->
                    val row = r as? JsonArray ?: return "Each row must be a list on block $i."
                    if (row.size > 20) return "At most 20 columns on block $i."
                    row.forEach { v ->
                        val s = plain(v) ?: return "Table cells must be text or numbers on block $i."
                        if (s.length > 2_000) return "A cell is too long on block $i."
                        total += s.length
                    }
                }
            }
            when (type) {
                "heading", "paragraph", "quote" -> if (t == null) return "Block $i needs text."
                "bullets", "numbered" -> if (b["items"] == null) return "Block $i needs items."
                "table" -> if (b["rows"] == null) return "Block $i needs rows."
                "image" -> if (b["image_ref"] == null) return "Block $i needs image_ref."
            }
        }
        if (total > 300_000) return "The document is too long."
        return null
    }

    private fun sheet(c: JsonObject): String? {
        val unknown = c.keys - setOf("sheets")
        if (unknown.isNotEmpty()) return "Unknown field ${unknown.first()} in the sheet."
        val sheets = c["sheets"] as? JsonArray ?: return "A sheet needs content.sheets."
        if (sheets.isEmpty() || sheets.size > 10) return "Use 1 to 10 sheets."
        var cells = 0
        val names = HashSet<String>()
        sheets.forEachIndexed { i, e ->
            val s = e as? JsonObject ?: return "Sheet $i must be an object."
            val extra = s.keys - SHEET_FIELDS
            if (extra.isNotEmpty()) return "Unknown field ${extra.first()} on sheet $i."
            val name = text(s["name"]) ?: return "Sheet $i needs a name."
            if (!SHEET_NAME.matches(name)) return "Bad sheet name $name."
            if (!names.add(name.lowercase(Locale.ROOT))) return "Two sheets are named $name."
            val map = s["cells"] as? JsonObject ?: return "Sheet $name needs cells."
            map.forEach { (ref, v) ->
                CellRef.parse(ref) ?: return "Bad cell $ref on $name (columns A to AX, rows 1 to 10000)."
                val value = plain(v) ?: return "Cell $ref must be text or a number."
                if (value.length > 2_000) return "Cell $ref is too long."
                cells++
            }
            s["widths"]?.let { w ->
                val o = w as? JsonObject ?: return "widths must map columns to numbers."
                o.forEach { (col, v) ->
                    CellRef.columnIndex(col) ?: return "Bad column $col in widths."
                    if (number(v)?.let { it in 2.0..100.0 } != true) return "Widths must be 2 to 100."
                }
            }
            s["number_formats"]?.let { f ->
                val o = f as? JsonObject ?: return "number_formats must map cells or columns to formats."
                o.forEach { (at, v) ->
                    if (CellRef.parse(at) == null && CellRef.columnIndex(at) == null) return "Bad cell or column $at in number_formats."
                    if (text(v) !in NumberFormats.ALLOWED) return "Use one of ${NumberFormats.ALLOWED.joinToString(", ")}."
                }
            }
        }
        if (cells > 10_000) return "At most 10,000 cells."
        return null
    }

    private fun slides(c: JsonObject): String? {
        val unknown = c.keys - setOf("slides")
        if (unknown.isNotEmpty()) return "Unknown field ${unknown.first()} in the deck."
        val slides = c["slides"] as? JsonArray ?: return "A deck needs content.slides."
        if (slides.size > 50) return "At most 50 slides."
        slides.forEachIndexed { i, e ->
            val s = e as? JsonObject ?: return "Slide $i must be an object."
            val extra = s.keys - SLIDE_FIELDS
            if (extra.isNotEmpty()) return "Unknown field ${extra.first()} on slide $i."
            val layout = text(s["layout"]) ?: "bullets"
            if (layout !in LAYOUTS) return "Unknown layout $layout. Use ${LAYOUTS.joinToString("|")}."
            if ((plain(s["title"])?.length ?: 0) > 300) return "Title too long on slide $i."
            if ((plain(s["notes"])?.length ?: 0) > 4_000) return "Notes too long on slide $i."
            s["image_ref"]?.let { if (text(it)?.let(StudioValidator.ID::matches) != true) return "Bad image_ref on slide $i." }
            for (k in listOf("bullets", "left", "right")) {
                val v = s[k] ?: continue
                val items = if (v is JsonArray) v else JsonArray(listOf(v))
                if (items.size > 12) return "At most 12 $k on slide $i."
                items.forEach { item ->
                    val t = plain(item) ?: return "$k must be text on slide $i."
                    if (t.length > 300) return "A $k line is too long on slide $i."
                }
            }
        }
        return null
    }

    /** Text or a number written as text; anything structured is refused. */
    fun plain(e: JsonElement?): String? {
        val p = e as? JsonPrimitive ?: return null
        if (p is JsonNull) return null
        return p.contentOrNull
    }
}

/** What the renderer and the writers get for a sheet: raw input, the computed value and how it shows. */
data class ComputedCell(val ref: CellRef, val raw: String, val value: CellValue, val show: String, val format: String?)

data class ComputedSheet(val name: String, val cells: List<ComputedCell>, val widths: Map<Int, Double>)

object SheetView {
    fun compute(content: JsonObject): List<ComputedSheet> {
        val sheets = (content["sheets"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val book = Workbook(
            sheets.map { s ->
                val cells = (s["cells"] as? JsonObject).orEmpty().mapNotNull { (ref, v) -> CellRef.parse(ref)?.let { it to DocValidator.plain(v).orEmpty() } }.toMap()
                (text(s["name"]) ?: "Sheet") to cells
            }
        )
        val eval = FormulaEvaluator(book)
        return sheets.mapIndexed { si, s ->
            val formats = (s["number_formats"] as? JsonObject).orEmpty().mapValues { text(it.value) }
            val widths = (s["widths"] as? JsonObject).orEmpty().mapNotNull { (col, v) -> CellRef.columnIndex(col)?.let { c -> number(v)?.let { c to it } } }.toMap()
            val cells = book.sheets[si].second.entries.sortedWith(compareBy({ it.key.row }, { it.key.col })).map { (ref, raw) ->
                val value = eval.value(si, ref)
                val format = formats[ref.name] ?: formats[CellRef.column(ref.col)]
                ComputedCell(ref, raw, value, NumberFormats.show(value, format), format)
            }
            ComputedSheet(book.sheets[si].first, cells, widths)
        }
    }

    /** The renderer's sheet JSON: cells keyed by name with raw, shown text and whether it is a number. */
    fun render(content: JsonObject): JsonObject = buildJsonObject {
        putJsonArray("sheets") {
            compute(content).forEach { s ->
                add(
                    buildJsonObject {
                        put("name", s.name)
                        putJsonObject("cells") {
                            s.cells.forEach { c ->
                                putJsonObject(c.ref.name) {
                                    put("raw", c.raw)
                                    put("show", c.show)
                                    put("num", c.value is CellValue.Num)
                                }
                            }
                        }
                        putJsonObject("widths") { s.widths.forEach { (c, w) -> put(CellRef.column(c), w) } }
                    }
                )
            }
        }
    }
}
