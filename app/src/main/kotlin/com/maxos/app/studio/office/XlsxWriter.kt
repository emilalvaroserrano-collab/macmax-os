package com.maxos.app.studio.office

import com.maxos.app.studio.CellRef
import com.maxos.app.studio.CellValue
import com.maxos.app.studio.ComputedSheet
import com.maxos.app.studio.NumberFormats
import com.maxos.app.studio.SheetView
import com.maxos.app.studio.office.Xml.esc
import kotlinx.serialization.json.JsonObject

/**
 * Writes SpreadsheetML (.xlsx). Formulas are kept as written with the value Studio computed, and the
 * workbook asks Excel/Sheets to recalculate on open, so functions Studio doesn't know still work.
 */
class XlsxWriter(private val now: () -> Long = { System.currentTimeMillis() }) {
    fun write(title: String, content: JsonObject): ByteArray {
        val sheets = SheetView.compute(content)
        val formats = sheets.flatMap { s -> s.cells.mapNotNull { it.format } }.distinct()
        val styleOf = formats.withIndex().associate { (i, f) -> f to i + 1 }
        val parts = ArrayList<Pair<String, ByteArray>>()
        parts += "[Content_Types].xml" to Xml.bytes(contentTypes(sheets.size))
        parts += "_rels/.rels" to Xml.bytes(ROOT_RELS)
        parts += "docProps/core.xml" to Xml.bytes(OfficeProps.core(title, now()))
        parts += "docProps/app.xml" to Xml.bytes(OfficeProps.app())
        parts += "xl/workbook.xml" to Xml.bytes(workbook(sheets))
        parts += "xl/_rels/workbook.xml.rels" to Xml.bytes(workbookRels(sheets.size))
        parts += "xl/styles.xml" to Xml.bytes(styles(formats))
        sheets.forEachIndexed { i, s -> parts += "xl/worksheets/sheet${i + 1}.xml" to Xml.bytes(sheet(s, styleOf)) }
        return OfficeZip.zip(parts)
    }

    private fun workbook(sheets: List<ComputedSheet>): String {
        val sb = StringBuilder("<workbook xmlns=\"$MAIN\" xmlns:r=\"$REL\"><bookViews><workbookView/></bookViews><sheets>")
        sheets.forEachIndexed { i, s -> sb.append("<sheet name=\"${esc(s.name)}\" sheetId=\"${i + 1}\" r:id=\"rId${i + 1}\"/>") }
        sb.append("</sheets><calcPr calcId=\"191029\" fullCalcOnLoad=\"1\"/></workbook>")
        return sb.toString()
    }

    private fun workbookRels(count: Int): String {
        val sb = StringBuilder("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">")
        for (i in 1..count) sb.append("<Relationship Id=\"rId$i\" Type=\"$REL/worksheet\" Target=\"worksheets/sheet$i.xml\"/>")
        sb.append("<Relationship Id=\"rId${count + 1}\" Type=\"$REL/styles\" Target=\"styles.xml\"/>")
        sb.append("</Relationships>")
        return sb.toString()
    }

    private fun sheet(s: ComputedSheet, styleOf: Map<String, Int>): String {
        val sb = StringBuilder("<worksheet xmlns=\"$MAIN\" xmlns:r=\"$REL\">")
        if (s.widths.isNotEmpty()) {
            sb.append("<cols>")
            s.widths.toSortedMap().forEach { (c, w) -> sb.append("<col min=\"${c + 1}\" max=\"${c + 1}\" width=\"$w\" customWidth=\"1\"/>") }
            sb.append("</cols>")
        }
        sb.append("<sheetData>")
        s.cells.groupBy { it.ref.row }.toSortedMap().forEach { (row, cells) ->
            sb.append("<row r=\"${row + 1}\">")
            cells.sortedBy { it.ref.col }.forEach { c ->
                val style = c.format?.let { styleOf[it] }?.let { " s=\"$it\"" }.orEmpty()
                val r = c.ref.name
                if (c.raw.startsWith("=") && c.raw.length > 1) {
                    val f = "<f>${esc(c.raw.substring(1))}</f>"
                    sb.append(
                        when (val v = c.value) {
                            is CellValue.Num -> "<c r=\"$r\"$style>$f<v>${NumberFormats.plain(v.v)}</v></c>"
                            is CellValue.Bool -> "<c r=\"$r\"$style t=\"b\">$f<v>${if (v.b) 1 else 0}</v></c>"
                            is CellValue.Err -> "<c r=\"$r\"$style t=\"e\">$f<v>${esc(v.code)}</v></c>"
                            is CellValue.Text -> "<c r=\"$r\"$style t=\"str\">$f<v>${esc(v.s)}</v></c>"
                            CellValue.Empty -> "<c r=\"$r\"$style>$f</c>"
                        }
                    )
                } else {
                    sb.append(
                        when (val v = c.value) {
                            is CellValue.Num -> "<c r=\"$r\"$style><v>${NumberFormats.plain(v.v)}</v></c>"
                            is CellValue.Bool -> "<c r=\"$r\"$style t=\"b\"><v>${if (v.b) 1 else 0}</v></c>"
                            CellValue.Empty -> ""
                            else -> "<c r=\"$r\"$style t=\"inlineStr\"><is><t xml:space=\"preserve\">${esc(c.raw)}</t></is></c>"
                        }
                    )
                }
            }
            sb.append("</row>")
        }
        sb.append("</sheetData></worksheet>")
        return sb.toString()
    }

    private fun styles(formats: List<String>): String {
        val custom = formats.filter { it !in NumberFormats.BUILT_IN }.withIndex().associate { (i, f) -> f to 164 + i }
        val sb = StringBuilder("<styleSheet xmlns=\"$MAIN\">")
        if (custom.isNotEmpty()) {
            sb.append("<numFmts count=\"${custom.size}\">")
            custom.forEach { (f, id) -> sb.append("<numFmt numFmtId=\"$id\" formatCode=\"${esc(NumberFormats.excelCode(f))}\"/>") }
            sb.append("</numFmts>")
        }
        sb.append("<fonts count=\"1\"><font><sz val=\"11\"/><name val=\"Calibri\"/><family val=\"2\"/></font></fonts>")
        sb.append("<fills count=\"2\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill></fills>")
        sb.append("<borders count=\"1\"><border><left/><right/><top/><bottom/><diagonal/></border></borders>")
        sb.append("<cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>")
        sb.append("<cellXfs count=\"${formats.size + 1}\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>")
        formats.forEach { f ->
            val id = NumberFormats.BUILT_IN[f] ?: custom.getValue(f)
            sb.append("<xf numFmtId=\"$id\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\" applyNumberFormat=\"1\"/>")
        }
        sb.append("</cellXfs><cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>")
        return sb.toString()
    }

    private fun contentTypes(count: Int): String {
        val sb = StringBuilder(
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>" +
                "<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>"
        )
        for (i in 1..count) sb.append("<Override PartName=\"/xl/worksheets/sheet$i.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>")
        sb.append(OfficeProps.OVERRIDES).append("</Types>")
        return sb.toString()
    }

    /** The first sheet's computed values as CSV (RFC 4180). Text that a spreadsheet would run as a formula is quoted safe. */
    fun csv(content: JsonObject, sheetName: String? = null): ByteArray {
        val sheets = SheetView.compute(content)
        val s = sheets.firstOrNull { sheetName != null && it.name.equals(sheetName, true) } ?: sheets.firstOrNull() ?: return ByteArray(0)
        val rows = (s.cells.maxOfOrNull { it.ref.row } ?: -1) + 1
        val cols = (s.cells.maxOfOrNull { it.ref.col } ?: -1) + 1
        val at = s.cells.associateBy { it.ref }
        val sb = StringBuilder()
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                if (c > 0) sb.append(',')
                val cell = at[CellRef(c, r)] ?: continue
                sb.append(csvField(cell.value))
            }
            sb.append("\r\n")
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun csvField(v: CellValue): String {
        val text = when (v) {
            is CellValue.Num -> return NumberFormats.plain(v.v)
            is CellValue.Bool -> if (v.b) "TRUE" else "FALSE"
            is CellValue.Err -> v.code
            is CellValue.Text -> if (v.s.isNotEmpty() && v.s[0] in "=+-@\t\r") "'" + v.s else v.s
            CellValue.Empty -> ""
        }
        return if (text.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + text.replace("\"", "\"\"") + "\"" else text
    }

    private companion object {
        const val MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        const val REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        const val ROOT_RELS = "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/>" +
            "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties\" Target=\"docProps/core.xml\"/>" +
            "<Relationship Id=\"rId3\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties\" Target=\"docProps/app.xml\"/>" +
            "</Relationships>"
    }
}
