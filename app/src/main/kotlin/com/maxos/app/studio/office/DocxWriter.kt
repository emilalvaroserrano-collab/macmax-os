package com.maxos.app.studio.office

import com.maxos.app.studio.DocValidator
import com.maxos.app.studio.StudioValidator.text
import com.maxos.app.studio.office.Xml.esc
import java.time.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** Writes a Studio document as WordprocessingML (.docx), on the phone, with no library. */
class DocxWriter(private val pictures: (String) -> StudioPicture? = { null }, private val now: () -> Long = { System.currentTimeMillis() }) {
    private class Media(val id: String, val path: String, val picture: StudioPicture)

    fun write(title: String, content: JsonObject): ByteArray {
        val blocks = (content["blocks"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        val media = ArrayList<Media>()
        val numbered = ArrayList<Int>()
        val body = StringBuilder()
        body.append(paragraph(title, style = "Title"))
        var drawingId = 1
        for (b in blocks) {
            when (text(b["type"])) {
                "heading" -> {
                    val level = (b["level"] as? JsonPrimitive)?.intOrNull?.coerceIn(1, 3) ?: 1
                    body.append(paragraph(DocValidator.plain(b["text"]).orEmpty(), style = "Heading$level", block = b))
                }

                "paragraph" -> body.append(paragraph(DocValidator.plain(b["text"]).orEmpty(), block = b))

                "quote" -> body.append(paragraph(DocValidator.plain(b["text"]).orEmpty(), style = "Quote", block = b))

                "bullets" -> items(b).forEach { body.append(paragraph(it, style = "ListParagraph", numId = 1, block = b)) }

                "numbered" -> {
                    val numId = 2 + numbered.size
                    numbered += numId
                    items(b).forEach { body.append(paragraph(it, style = "ListParagraph", numId = numId, block = b)) }
                }

                "table" -> {
                    body.append(table(b))
                    body.append("<w:p/>")
                }

                "image" -> {
                    val ref = text(b["image_ref"])
                    val pic = ref?.let(pictures)
                    if (pic == null) {
                        body.append(paragraph("[image not found]"))
                    } else {
                        val m = Media("rIdImg${media.size + 1}", "media/image${media.size + 1}.${pic.extension}", pic)
                        media += m
                        body.append(image(m, drawingId++))
                        DocValidator.plain(b["text"])?.let { body.append(paragraph(it, style = "Caption")) }
                    }
                }

                "page_break" -> body.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>")
            }
        }
        val document = "<w:document $NS><w:body>$body" +
            "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/><w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/></w:sectPr>" +
            "</w:body></w:document>"
        val parts = ArrayList<Pair<String, ByteArray>>()
        parts += "[Content_Types].xml" to Xml.bytes(contentTypes(media))
        parts += "_rels/.rels" to Xml.bytes(ROOT_RELS)
        parts += "docProps/core.xml" to Xml.bytes(OfficeProps.core(title, now()))
        parts += "docProps/app.xml" to Xml.bytes(OfficeProps.app())
        parts += "word/document.xml" to Xml.bytes(document)
        parts += "word/styles.xml" to Xml.bytes(STYLES)
        parts += "word/numbering.xml" to Xml.bytes(numbering(numbered))
        parts += "word/_rels/document.xml.rels" to Xml.bytes(documentRels(media))
        media.forEach { parts += "word/${it.path}" to it.picture.bytes }
        return OfficeZip.zip(parts)
    }

    private fun items(b: JsonObject): List<String> = (b["items"] as? JsonArray).orEmpty().mapNotNull { DocValidator.plain(it) }

    private fun runProps(b: JsonObject?): String {
        val bold = (b?.get("bold") as? JsonPrimitive)?.booleanOrNull == true
        val italic = (b?.get("italic") as? JsonPrimitive)?.booleanOrNull == true
        if (!bold && !italic) return ""
        return "<w:rPr>" + (if (bold) "<w:b/>" else "") + (if (italic) "<w:i/>" else "") + "</w:rPr>"
    }

    private fun runs(text: String, rPr: String): String = text.split('\n').joinToString("<w:r><w:br/></w:r>") {
        "<w:r>$rPr<w:t xml:space=\"preserve\">${esc(it)}</w:t></w:r>"
    }

    private fun paragraph(text: String, style: String? = null, numId: Int? = null, block: JsonObject? = null): String {
        val align = text(block?.get("align"))?.let { mapOf("left" to "left", "center" to "center", "right" to "right")[it] }
        val pPr = buildString {
            if (style != null) append("<w:pStyle w:val=\"$style\"/>")
            if (numId != null) append("<w:numPr><w:ilvl w:val=\"0\"/><w:numId w:val=\"$numId\"/></w:numPr>")
            if (align != null) append("<w:jc w:val=\"$align\"/>")
        }
        return "<w:p>" + (if (pPr.isNotEmpty()) "<w:pPr>$pPr</w:pPr>" else "") + runs(text, runProps(block)) + "</w:p>"
    }

    private fun table(b: JsonObject): String {
        val rows = (b["rows"] as? JsonArray).orEmpty().mapNotNull { r -> (r as? JsonArray)?.map { DocValidator.plain(it).orEmpty() } }
        val cols = rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: 1
        val width = 9026 / cols
        val sb = StringBuilder("<w:tbl><w:tblPr><w:tblStyle w:val=\"TableGrid\"/><w:tblW w:w=\"5000\" w:type=\"pct\"/></w:tblPr><w:tblGrid>")
        repeat(cols) { sb.append("<w:gridCol w:w=\"$width\"/>") }
        sb.append("</w:tblGrid>")
        rows.forEachIndexed { ri, row ->
            sb.append("<w:tr>")
            for (c in 0 until cols) {
                val cell = row.getOrNull(c).orEmpty()
                val rPr = if (ri == 0) "<w:rPr><w:b/></w:rPr>" else ""
                sb.append("<w:tc><w:tcPr><w:tcW w:w=\"$width\" w:type=\"dxa\"/></w:tcPr><w:p>${runs(cell, rPr)}</w:p></w:tc>")
            }
            sb.append("</w:tr>")
        }
        sb.append("</w:tbl>")
        return sb.toString()
    }

    private fun image(m: Media, id: Int): String {
        val maxCx = 5_486_400L
        val ratio = m.picture.height.toDouble() / m.picture.width.coerceAtLeast(1)
        var cx = maxCx
        var cy = (cx * ratio).toLong()
        val maxCy = 7_315_200L
        if (cy > maxCy) {
            cy = maxCy
            cx = (cy / ratio).toLong()
        }
        return "<w:p><w:pPr><w:jc w:val=\"center\"/></w:pPr><w:r><w:drawing><wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\">" +
            "<wp:extent cx=\"$cx\" cy=\"$cy\"/><wp:docPr id=\"$id\" name=\"Picture $id\"/>" +
            "<wp:cNvGraphicFramePr><a:graphicFrameLocks noChangeAspect=\"1\"/></wp:cNvGraphicFramePr>" +
            "<a:graphic><a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\"><pic:pic>" +
            "<pic:nvPicPr><pic:cNvPr id=\"$id\" name=\"image$id.${m.picture.extension}\"/><pic:cNvPicPr/></pic:nvPicPr>" +
            "<pic:blipFill><a:blip r:embed=\"${m.id}\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>" +
            "<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr>" +
            "</pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r></w:p>"
    }

    private fun contentTypes(media: List<Media>): String {
        val defaults = StringBuilder(
            "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
        )
        media.map { it.picture.extension to it.picture.mime }.distinct().forEach { (ext, mime) -> defaults.append("<Default Extension=\"$ext\" ContentType=\"$mime\"/>") }
        return "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">$defaults" +
            "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
            "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>" +
            "<Override PartName=\"/word/numbering.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.numbering+xml\"/>" +
            OfficeProps.OVERRIDES +
            "</Types>"
    }

    private fun documentRels(media: List<Media>): String {
        val sb = StringBuilder("<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">")
        sb.append("<Relationship Id=\"rIdStyles\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>")
        sb.append("<Relationship Id=\"rIdNumbering\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/numbering\" Target=\"numbering.xml\"/>")
        media.forEach { sb.append("<Relationship Id=\"${it.id}\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/image\" Target=\"${it.path}\"/>") }
        sb.append("</Relationships>")
        return sb.toString()
    }

    private fun numbering(numbered: List<Int>): String {
        val sb = StringBuilder("<w:numbering $NS>")
        sb.append(
            "<w:abstractNum w:abstractNumId=\"0\"><w:multiLevelType w:val=\"singleLevel\"/><w:lvl w:ilvl=\"0\"><w:start w:val=\"1\"/><w:numFmt w:val=\"bullet\"/>" +
                "<w:lvlText w:val=\"•\"/><w:lvlJc w:val=\"left\"/><w:pPr><w:ind w:left=\"720\" w:hanging=\"360\"/></w:pPr></w:lvl></w:abstractNum>"
        )
        sb.append(
            "<w:abstractNum w:abstractNumId=\"1\"><w:multiLevelType w:val=\"singleLevel\"/><w:lvl w:ilvl=\"0\"><w:start w:val=\"1\"/><w:numFmt w:val=\"decimal\"/>" +
                "<w:lvlText w:val=\"%1.\"/><w:lvlJc w:val=\"left\"/><w:pPr><w:ind w:left=\"720\" w:hanging=\"360\"/></w:pPr></w:lvl></w:abstractNum>"
        )
        sb.append("<w:num w:numId=\"1\"><w:abstractNumId w:val=\"0\"/></w:num>")
        numbered.forEach {
            sb.append("<w:num w:numId=\"$it\"><w:abstractNumId w:val=\"1\"/><w:lvlOverride w:ilvl=\"0\"><w:startOverride w:val=\"1\"/></w:lvlOverride></w:num>")
        }
        sb.append("</w:numbering>")
        return sb.toString()
    }

    private companion object {
        const val NS = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" " +
            "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\" " +
            "xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\" " +
            "xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\" " +
            "xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\""

        const val ROOT_RELS = "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
            "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/>" +
            "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties\" Target=\"docProps/core.xml\"/>" +
            "<Relationship Id=\"rId3\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/extended-properties\" Target=\"docProps/app.xml\"/>" +
            "</Relationships>"

        private const val FONT = "<w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:eastAsia=\"Calibri\" w:cs=\"Calibri\"/>"

        const val STYLES = "<w:styles xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\">" +
            "<w:docDefaults><w:rPrDefault><w:rPr>$FONT<w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/><w:lang w:val=\"en-US\"/></w:rPr></w:rPrDefault>" +
            "<w:pPrDefault><w:pPr><w:spacing w:after=\"160\" w:line=\"276\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault></w:docDefaults>" +
            "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/><w:qFormat/></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Title\"><w:name w:val=\"Title\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:qFormat/>" +
            "<w:pPr><w:spacing w:after=\"240\"/></w:pPr><w:rPr><w:b/><w:sz w:val=\"48\"/><w:szCs w:val=\"48\"/></w:rPr></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Heading1\"><w:name w:val=\"heading 1\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:qFormat/>" +
            "<w:pPr><w:keepNext/><w:spacing w:before=\"360\" w:after=\"120\"/><w:outlineLvl w:val=\"0\"/></w:pPr><w:rPr><w:b/><w:sz w:val=\"36\"/><w:szCs w:val=\"36\"/></w:rPr></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Heading2\"><w:name w:val=\"heading 2\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:qFormat/>" +
            "<w:pPr><w:keepNext/><w:spacing w:before=\"240\" w:after=\"80\"/><w:outlineLvl w:val=\"1\"/></w:pPr><w:rPr><w:b/><w:sz w:val=\"30\"/><w:szCs w:val=\"30\"/></w:rPr></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Heading3\"><w:name w:val=\"heading 3\"/><w:basedOn w:val=\"Normal\"/><w:next w:val=\"Normal\"/><w:qFormat/>" +
            "<w:pPr><w:keepNext/><w:spacing w:before=\"200\" w:after=\"60\"/><w:outlineLvl w:val=\"2\"/></w:pPr><w:rPr><w:b/><w:sz w:val=\"26\"/><w:szCs w:val=\"26\"/></w:rPr></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Quote\"><w:name w:val=\"Quote\"/><w:basedOn w:val=\"Normal\"/><w:qFormat/>" +
            "<w:pPr><w:ind w:left=\"720\" w:right=\"720\"/></w:pPr><w:rPr><w:i/><w:color w:val=\"555555\"/></w:rPr></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Caption\"><w:name w:val=\"caption\"/><w:basedOn w:val=\"Normal\"/><w:qFormat/>" +
            "<w:pPr><w:jc w:val=\"center\"/></w:pPr><w:rPr><w:i/><w:sz w:val=\"18\"/><w:szCs w:val=\"18\"/></w:rPr></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"ListParagraph\"><w:name w:val=\"List Paragraph\"/><w:basedOn w:val=\"Normal\"/><w:qFormat/>" +
            "<w:pPr><w:spacing w:after=\"60\"/><w:ind w:left=\"720\"/><w:contextualSpacing/></w:pPr></w:style>" +
            "<w:style w:type=\"table\" w:default=\"1\" w:styleId=\"TableNormal\"><w:name w:val=\"Normal Table\"/><w:uiPriority w:val=\"99\"/><w:semiHidden/>" +
            "<w:tblPr><w:tblInd w:w=\"0\" w:type=\"dxa\"/><w:tblCellMar><w:top w:w=\"0\" w:type=\"dxa\"/><w:left w:w=\"108\" w:type=\"dxa\"/>" +
            "<w:bottom w:w=\"0\" w:type=\"dxa\"/><w:right w:w=\"108\" w:type=\"dxa\"/></w:tblCellMar></w:tblPr></w:style>" +
            "<w:style w:type=\"table\" w:styleId=\"TableGrid\"><w:name w:val=\"Table Grid\"/><w:basedOn w:val=\"TableNormal\"/>" +
            "<w:pPr><w:spacing w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"/></w:pPr><w:tblPr><w:tblBorders>" +
            "<w:top w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\"/><w:left w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\"/>" +
            "<w:bottom w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\"/><w:right w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\"/>" +
            "<w:insideH w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\"/><w:insideV w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\"/>" +
            "</w:tblBorders></w:tblPr></w:style>" +
            "</w:styles>"
    }
}

/** docProps parts shared by the three Office writers. */
object OfficeProps {
    const val OVERRIDES = "<Override PartName=\"/docProps/core.xml\" ContentType=\"application/vnd.openxmlformats-package.core-properties+xml\"/>" +
        "<Override PartName=\"/docProps/app.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.extended-properties+xml\"/>"

    fun core(title: String, now: Long): String {
        val stamp = Instant.ofEpochMilli(now).toString().substringBefore('.').removeSuffix("Z") + "Z"
        return "<cp:coreProperties xmlns:cp=\"http://schemas.openxmlformats.org/package/2006/metadata/core-properties\" " +
            "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:dcterms=\"http://purl.org/dc/terms/\" " +
            "xmlns:dcmitype=\"http://purl.org/dc/dcmitype/\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\">" +
            "<dc:title>${esc(title)}</dc:title><dc:creator>Max OS</dc:creator>" +
            "<dcterms:created xsi:type=\"dcterms:W3CDTF\">$stamp</dcterms:created>" +
            "<dcterms:modified xsi:type=\"dcterms:W3CDTF\">$stamp</dcterms:modified>" +
            "</cp:coreProperties>"
    }

    fun app(): String = "<Properties xmlns=\"http://schemas.openxmlformats.org/officeDocument/2006/extended-properties\" " +
        "xmlns:vt=\"http://schemas.openxmlformats.org/officeDocument/2006/docPropsVTypes\"><Application>Max OS Studio</Application></Properties>"
}
