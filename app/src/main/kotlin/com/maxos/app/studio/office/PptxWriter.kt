package com.maxos.app.studio.office

import com.maxos.app.studio.DocValidator
import com.maxos.app.studio.StudioValidator.text
import com.maxos.app.studio.office.Xml.esc
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** Writes PresentationML (.pptx): one blank layout, text boxes and pictures per Studio slide layout. */
class PptxWriter(private val pictures: (String) -> StudioPicture? = { null }, private val now: () -> Long = { System.currentTimeMillis() }) {
    private class Shape(val xml: String)

    fun write(title: String, content: JsonObject): ByteArray {
        val slides = (content["slides"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.take(MAX_SLIDES).ifEmpty { listOf(JsonObject(emptyMap())) }
        val parts = ArrayList<Pair<String, ByteArray>>()
        val media = ArrayList<Pair<String, StudioPicture>>()
        val slideXml = ArrayList<Pair<String, String>>()
        slides.forEach { s ->
            val rels = StringBuilder(
                "<Relationships xmlns=\"$PKG_REL\"><Relationship Id=\"rId1\" Type=\"$REL/slideLayout\" Target=\"../slideLayouts/slideLayout1.xml\"/>"
            )
            var picRel: String? = null
            var pic: StudioPicture? = null
            if (text(s["layout"]) == "image") {
                pic = text(s["image_ref"])?.let(pictures)
                if (pic != null) {
                    val name = "image${media.size + 1}.${pic.extension}"
                    media += name to pic
                    picRel = "rId2"
                    rels.append("<Relationship Id=\"rId2\" Type=\"$REL/image\" Target=\"../media/$name\"/>")
                }
            }
            rels.append("</Relationships>")
            slideXml += slide(s, picRel, pic) to rels.toString()
        }
        parts += "[Content_Types].xml" to Xml.bytes(contentTypes(slideXml.size, media.map { it.second }))
        parts += "_rels/.rels" to Xml.bytes(ROOT_RELS)
        parts += "docProps/core.xml" to Xml.bytes(OfficeProps.core(title, now()))
        parts += "docProps/app.xml" to Xml.bytes(OfficeProps.app())
        parts += "ppt/presentation.xml" to Xml.bytes(presentation(slideXml.size))
        parts += "ppt/_rels/presentation.xml.rels" to Xml.bytes(presentationRels(slideXml.size))
        parts += "ppt/presProps.xml" to Xml.bytes("<p:presentationPr $NS/>")
        parts += "ppt/viewProps.xml" to Xml.bytes("<p:viewPr $NS><p:gridSpacing cx=\"76200\" cy=\"76200\"/></p:viewPr>")
        parts += "ppt/tableStyles.xml" to Xml.bytes("<a:tblStyleLst xmlns:a=\"$A\" def=\"{5C22544A-7EE6-4342-B048-85BDC9FD1C3A}\"/>")
        parts += "ppt/theme/theme1.xml" to Xml.bytes(THEME)
        parts += "ppt/slideMasters/slideMaster1.xml" to Xml.bytes(MASTER)
        parts += "ppt/slideMasters/_rels/slideMaster1.xml.rels" to Xml.bytes(
            "<Relationships xmlns=\"$PKG_REL\"><Relationship Id=\"rId1\" Type=\"$REL/slideLayout\" Target=\"../slideLayouts/slideLayout1.xml\"/>" +
                "<Relationship Id=\"rId2\" Type=\"$REL/theme\" Target=\"../theme/theme1.xml\"/></Relationships>"
        )
        parts += "ppt/slideLayouts/slideLayout1.xml" to Xml.bytes(LAYOUT)
        parts += "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to Xml.bytes(
            "<Relationships xmlns=\"$PKG_REL\"><Relationship Id=\"rId1\" Type=\"$REL/slideMaster\" Target=\"../slideMasters/slideMaster1.xml\"/></Relationships>"
        )
        slideXml.forEachIndexed { i, (xml, rels) ->
            parts += "ppt/slides/slide${i + 1}.xml" to Xml.bytes(xml)
            parts += "ppt/slides/_rels/slide${i + 1}.xml.rels" to Xml.bytes(rels)
        }
        media.forEach { (name, pic) -> parts += "ppt/media/$name" to pic.bytes }
        return OfficeZip.zip(parts)
    }

    private fun lines(v: kotlinx.serialization.json.JsonElement?): List<String> = when (v) {
        null -> emptyList()
        is JsonArray -> v.mapNotNull { DocValidator.plain(it) }
        else -> listOfNotNull(DocValidator.plain(v))
    }

    private fun slide(s: JsonObject, picRel: String?, pic: StudioPicture?): String {
        val shapes = ArrayList<Shape>()
        var id = 2
        val title = DocValidator.plain(s["title"]).orEmpty()
        val bodyY = 1_714_500L
        val bodyH = 4_572_000L
        val fullW = W - 2 * MARGIN
        when (text(s["layout"]) ?: "bullets") {
            "title" -> {
                shapes += textBox(id++, "Title", MARGIN, 2_286_000, fullW, 1_371_600, listOf(para(title, 4400, bold = true, center = true)))
                lines(s["bullets"]).firstOrNull()?.let { shapes += textBox(id++, "Subtitle", MARGIN, 3_810_000, fullW, 914_400, listOf(para(it, 2400, center = true, color = "555555"))) }
            }

            "quote" -> {
                shapes += textBox(id++, "Quote", MARGIN * 2, 2_057_400, fullW - 2 * MARGIN, 2_286_000, listOf(para(title, 3200, italic = true)))
                lines(s["bullets"]).firstOrNull()?.let { shapes += textBox(id++, "By", MARGIN * 2, 4_572_000, fullW - 2 * MARGIN, 609_600, listOf(para(it, 1800, color = "555555"))) }
            }

            "two_column" -> {
                shapes += textBox(id++, "Title", MARGIN, 457_200, fullW, 1_143_000, listOf(para(title, 3200, bold = true)))
                val colW = (W - 3 * MARGIN) / 2
                shapes += textBox(id++, "Left", MARGIN, bodyY, colW, bodyH, lines(s["left"]).map { bullet(it) })
                shapes += textBox(id++, "Right", MARGIN * 2 + colW, bodyY, colW, bodyH, lines(s["right"]).map { bullet(it) })
            }

            "image" -> {
                shapes += textBox(id++, "Title", MARGIN, 457_200, fullW, 1_143_000, listOf(para(title, 3200, bold = true)))
                if (picRel != null && pic != null) {
                    val ratio = pic.width.toDouble() / pic.height.coerceAtLeast(1)
                    var cx = fullW
                    var cy = (cx / ratio).toLong()
                    if (cy > bodyH) {
                        cy = bodyH
                        cx = (cy * ratio).toLong()
                    }
                    shapes += picture(id++, picRel, (W - cx) / 2, bodyY + (bodyH - cy) / 2, cx, cy)
                }
            }

            else -> {
                shapes += textBox(id++, "Title", MARGIN, 457_200, fullW, 1_143_000, listOf(para(title, 3200, bold = true)))
                shapes += textBox(id++, "Body", MARGIN, bodyY, fullW, bodyH, lines(s["bullets"]).map { bullet(it) })
            }
        }
        return "<p:sld $NS><p:cSld><p:spTree>$GROUP${shapes.joinToString("") { it.xml }}</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>"
    }

    private fun para(text: String, size: Int, bold: Boolean = false, italic: Boolean = false, center: Boolean = false, color: String? = null): String {
        val pPr = if (center) "<a:pPr algn=\"ctr\"/>" else ""
        val attrs = "lang=\"en-US\" sz=\"$size\"" + (if (bold) " b=\"1\"" else "") + (if (italic) " i=\"1\"" else "") + " dirty=\"0\""
        val fill = color?.let { "<a:solidFill><a:srgbClr val=\"$it\"/></a:solidFill>" }.orEmpty()
        val rPr = if (fill.isEmpty()) "<a:rPr $attrs/>" else "<a:rPr $attrs>$fill</a:rPr>"
        return "<a:p>$pPr<a:r>$rPr<a:t>${esc(text)}</a:t></a:r></a:p>"
    }

    private fun bullet(text: String): String = "<a:p><a:pPr marL=\"342900\" indent=\"-342900\"><a:buFont typeface=\"Arial\"/><a:buChar char=\"•\"/></a:pPr>" +
        "<a:r><a:rPr lang=\"en-US\" sz=\"2000\" dirty=\"0\"/><a:t>${esc(text)}</a:t></a:r></a:p>"

    private fun textBox(id: Int, name: String, x: Long, y: Long, cx: Long, cy: Long, paragraphs: List<String>): Shape {
        val body = paragraphs.ifEmpty { listOf("<a:p><a:endParaRPr lang=\"en-US\" dirty=\"0\"/></a:p>") }.joinToString("")
        return Shape(
            "<p:sp><p:nvSpPr><p:cNvPr id=\"$id\" name=\"${esc(name)} $id\"/><p:cNvSpPr txBox=\"1\"/><p:nvPr/></p:nvSpPr>" +
                "<p:spPr><a:xfrm><a:off x=\"$x\" y=\"$y\"/><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom><a:noFill/></p:spPr>" +
                "<p:txBody><a:bodyPr wrap=\"square\" rtlCol=\"0\"><a:normAutofit/></a:bodyPr><a:lstStyle/>$body</p:txBody></p:sp>"
        )
    }

    private fun picture(id: Int, rel: String, x: Long, y: Long, cx: Long, cy: Long) = Shape(
        "<p:pic><p:nvPicPr><p:cNvPr id=\"$id\" name=\"Picture $id\"/><p:cNvPicPr><a:picLocks noChangeAspect=\"1\"/></p:cNvPicPr><p:nvPr/></p:nvPicPr>" +
            "<p:blipFill><a:blip r:embed=\"$rel\"/><a:stretch><a:fillRect/></a:stretch></p:blipFill>" +
            "<p:spPr><a:xfrm><a:off x=\"$x\" y=\"$y\"/><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></p:spPr></p:pic>"
    )

    private fun presentation(count: Int): String {
        val ids = (1..count).joinToString("") { "<p:sldId id=\"${255 + it}\" r:id=\"rId${it + 1}\"/>" }
        return "<p:presentation $NS saveSubsetFonts=\"1\"><p:sldMasterIdLst><p:sldMasterId id=\"2147483648\" r:id=\"rId1\"/></p:sldMasterIdLst>" +
            "<p:sldIdLst>$ids</p:sldIdLst><p:sldSz cx=\"$W\" cy=\"$H\"/><p:notesSz cx=\"6858000\" cy=\"9144000\"/></p:presentation>"
    }

    private fun presentationRels(count: Int): String {
        val sb = StringBuilder("<Relationships xmlns=\"$PKG_REL\"><Relationship Id=\"rId1\" Type=\"$REL/slideMaster\" Target=\"slideMasters/slideMaster1.xml\"/>")
        for (i in 1..count) sb.append("<Relationship Id=\"rId${i + 1}\" Type=\"$REL/slide\" Target=\"slides/slide$i.xml\"/>")
        val n = count + 2
        sb.append("<Relationship Id=\"rId$n\" Type=\"$REL/presProps\" Target=\"presProps.xml\"/>")
        sb.append("<Relationship Id=\"rId${n + 1}\" Type=\"$REL/viewProps\" Target=\"viewProps.xml\"/>")
        sb.append("<Relationship Id=\"rId${n + 2}\" Type=\"$REL/theme\" Target=\"theme/theme1.xml\"/>")
        sb.append("<Relationship Id=\"rId${n + 3}\" Type=\"$REL/tableStyles\" Target=\"tableStyles.xml\"/>")
        sb.append("</Relationships>")
        return sb.toString()
    }

    private fun contentTypes(count: Int, media: List<StudioPicture>): String {
        val sb = StringBuilder(
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
        )
        media.map { it.extension to it.mime }.distinct().forEach { (ext, mime) -> sb.append("<Default Extension=\"$ext\" ContentType=\"$mime\"/>") }
        val pml = "application/vnd.openxmlformats-officedocument.presentationml"
        sb.append("<Override PartName=\"/ppt/presentation.xml\" ContentType=\"$pml.presentation.main+xml\"/>")
        sb.append("<Override PartName=\"/ppt/slideMasters/slideMaster1.xml\" ContentType=\"$pml.slideMaster+xml\"/>")
        sb.append("<Override PartName=\"/ppt/slideLayouts/slideLayout1.xml\" ContentType=\"$pml.slideLayout+xml\"/>")
        for (i in 1..count) sb.append("<Override PartName=\"/ppt/slides/slide$i.xml\" ContentType=\"$pml.slide+xml\"/>")
        sb.append("<Override PartName=\"/ppt/presProps.xml\" ContentType=\"$pml.presProps+xml\"/>")
        sb.append("<Override PartName=\"/ppt/viewProps.xml\" ContentType=\"$pml.viewProps+xml\"/>")
        sb.append("<Override PartName=\"/ppt/tableStyles.xml\" ContentType=\"$pml.tableStyles+xml\"/>")
        sb.append("<Override PartName=\"/ppt/theme/theme1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.theme+xml\"/>")
        sb.append(OfficeProps.OVERRIDES).append("</Types>")
        return sb.toString()
    }

    private companion object {
        const val W = 12_192_000L
        const val H = 6_858_000L
        const val MARGIN = 609_600L
        const val MAX_SLIDES = 50
        const val A = "http://schemas.openxmlformats.org/drawingml/2006/main"
        const val REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        const val PKG_REL = "http://schemas.openxmlformats.org/package/2006/relationships"
        const val NS = "xmlns:a=\"$A\" xmlns:r=\"$REL\" xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\""
        const val GROUP = "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>" +
            "<p:grpSpPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/><a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"0\" cy=\"0\"/></a:xfrm></p:grpSpPr>"

        const val ROOT_RELS = "<Relationships xmlns=\"$PKG_REL\">" +
            "<Relationship Id=\"rId1\" Type=\"$REL/officeDocument\" Target=\"ppt/presentation.xml\"/>" +
            "<Relationship Id=\"rId2\" Type=\"$PKG_REL/metadata/core-properties\" Target=\"docProps/core.xml\"/>" +
            "<Relationship Id=\"rId3\" Type=\"$REL/extended-properties\" Target=\"docProps/app.xml\"/>" +
            "</Relationships>"

        const val MASTER = "<p:sldMaster $NS><p:cSld><p:bg><p:bgRef idx=\"1001\"><a:schemeClr val=\"bg1\"/></p:bgRef></p:bg><p:spTree>$GROUP</p:spTree></p:cSld>" +
            "<p:clrMap bg1=\"lt1\" tx1=\"dk1\" bg2=\"lt2\" tx2=\"dk2\" accent1=\"accent1\" accent2=\"accent2\" accent3=\"accent3\" accent4=\"accent4\" " +
            "accent5=\"accent5\" accent6=\"accent6\" hlink=\"hlink\" folHlink=\"folHlink\"/>" +
            "<p:sldLayoutIdLst><p:sldLayoutId id=\"2147483649\" r:id=\"rId1\"/></p:sldLayoutIdLst>" +
            "<p:txStyles><p:titleStyle><a:lvl1pPr><a:defRPr sz=\"4400\"><a:solidFill><a:schemeClr val=\"tx1\"/></a:solidFill><a:latin typeface=\"+mj-lt\"/></a:defRPr></a:lvl1pPr></p:titleStyle>" +
            "<p:bodyStyle><a:lvl1pPr><a:defRPr sz=\"2000\"><a:solidFill><a:schemeClr val=\"tx1\"/></a:solidFill><a:latin typeface=\"+mn-lt\"/></a:defRPr></a:lvl1pPr></p:bodyStyle>" +
            "<p:otherStyle><a:lvl1pPr><a:defRPr sz=\"1800\"><a:solidFill><a:schemeClr val=\"tx1\"/></a:solidFill><a:latin typeface=\"+mn-lt\"/></a:defRPr></a:lvl1pPr></p:otherStyle></p:txStyles>" +
            "</p:sldMaster>"

        const val LAYOUT = "<p:sldLayout $NS type=\"blank\" preserve=\"1\"><p:cSld name=\"Blank\"><p:spTree>$GROUP</p:spTree></p:cSld>" +
            "<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>"

        private const val FILL = "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>"
        private const val LINE = "<a:ln w=\"6350\" cap=\"flat\" cmpd=\"sng\" algn=\"ctr\">$FILL<a:prstDash val=\"solid\"/><a:miter lim=\"800000\"/></a:ln>"

        const val THEME = "<a:theme xmlns:a=\"$A\" name=\"Max Studio\"><a:themeElements>" +
            "<a:clrScheme name=\"Max Studio\"><a:dk1><a:srgbClr val=\"1B1C1F\"/></a:dk1><a:lt1><a:srgbClr val=\"FFFFFF\"/></a:lt1>" +
            "<a:dk2><a:srgbClr val=\"2A2D33\"/></a:dk2><a:lt2><a:srgbClr val=\"F3F4F6\"/></a:lt2>" +
            "<a:accent1><a:srgbClr val=\"FF8A3D\"/></a:accent1><a:accent2><a:srgbClr val=\"4C7DFF\"/></a:accent2>" +
            "<a:accent3><a:srgbClr val=\"2BB673\"/></a:accent3><a:accent4><a:srgbClr val=\"F2C94C\"/></a:accent4>" +
            "<a:accent5><a:srgbClr val=\"9B51E0\"/></a:accent5><a:accent6><a:srgbClr val=\"EB5757\"/></a:accent6>" +
            "<a:hlink><a:srgbClr val=\"4C7DFF\"/></a:hlink><a:folHlink><a:srgbClr val=\"9B51E0\"/></a:folHlink></a:clrScheme>" +
            "<a:fontScheme name=\"Max Studio\"><a:majorFont><a:latin typeface=\"Calibri\"/><a:ea typeface=\"\"/><a:cs typeface=\"\"/></a:majorFont>" +
            "<a:minorFont><a:latin typeface=\"Calibri\"/><a:ea typeface=\"\"/><a:cs typeface=\"\"/></a:minorFont></a:fontScheme>" +
            "<a:fmtScheme name=\"Max Studio\"><a:fillStyleLst>$FILL$FILL$FILL</a:fillStyleLst>" +
            "<a:lnStyleLst>$LINE$LINE$LINE</a:lnStyleLst>" +
            "<a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst>" +
            "<a:bgFillStyleLst>$FILL$FILL$FILL</a:bgFillStyleLst></a:fmtScheme>" +
            "</a:themeElements><a:objectDefaults/><a:extraClrSchemeLst/></a:theme>"
    }
}
