package com.maxos.app.studio.office

import com.maxos.app.studio.CellRef
import com.maxos.app.studio.CellValue
import com.maxos.app.studio.DocValidator
import com.maxos.app.studio.SheetView
import com.maxos.app.studio.StudioValidator.text
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.util.zip.Deflater
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * A small PDF 1.4 writer for Studio documents, sheets and slides: the standard Helvetica fonts,
 * wrapped text, table lines and JPEG pictures. It runs on the phone with no print service.
 * [toJpeg] turns a picture into JPEG bytes (PNG needs Android to decode); without it, pictures are skipped.
 */
class PdfWriter(
    private val pictures: (String) -> StudioPicture? = { null },
    private val toJpeg: (StudioPicture) -> ByteArray? = { if (it.mime == "image/jpeg") it.bytes else null },
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    fun doc(title: String, content: JsonObject): ByteArray {
        val pdf = Pdf(title, A4_W, A4_H)
        DocLayout(pdf).run(title, (content["blocks"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject })
        return pdf.finish(now())
    }

    fun sheet(title: String, content: JsonObject): ByteArray {
        val pdf = Pdf(title, A4_H, A4_W)
        val sheets = SheetView.compute(content)
        val margin = 36.0
        var page = pdf.page()
        var y = A4_W - margin
        page.text(margin, y - 16, 16.0, Font.BOLD, title)
        y -= 30
        for (s in sheets) {
            val rows = (s.cells.maxOfOrNull { it.ref.row } ?: -1) + 1
            val cols = (s.cells.maxOfOrNull { it.ref.col } ?: -1) + 1
            if (y - 40 < margin) {
                page = pdf.page()
                y = A4_W - margin
            }
            page.text(margin, y - 12, 12.0, Font.BOLD, s.name)
            y -= 22
            if (rows == 0 || cols == 0) continue
            val widths = (0 until cols).map { (s.widths[it] ?: 10.0) * 5.5 + 8 }
            val avail = A4_H - 2 * margin - 24
            val scale = minOf(1.0, avail / widths.sum())
            val size = maxOf(5.0, 9.0 * scale)
            val rowH = size * 1.7
            val numW = 24 * scale
            val at = s.cells.associateBy { it.ref }
            fun header() {
                var x = margin + numW
                for (c in 0 until cols) {
                    val w = widths[c] * scale
                    page.fillGray(x, y - rowH, w, rowH, 0.94)
                    page.rect(x, y - rowH, w, rowH, 0.8)
                    page.text(x + 3, y - rowH + size * 0.5, size, Font.REGULAR, CellRef.column(c), 0.4)
                    x += w
                }
                y -= rowH
            }
            header()
            for (r in 0 until rows) {
                if (y - rowH < margin) {
                    page = pdf.page()
                    y = A4_W - margin
                    header()
                }
                page.rect(margin, y - rowH, numW, rowH, 0.8)
                page.text(margin + 2, y - rowH + size * 0.5, size, Font.REGULAR, (r + 1).toString(), 0.4)
                var x = margin + numW
                for (c in 0 until cols) {
                    val w = widths[c] * scale
                    page.rect(x, y - rowH, w, rowH, 0.85)
                    at[CellRef(c, r)]?.let { cell ->
                        val shown = Fonts.fit(cell.show, Font.REGULAR, size, w - 6)
                        val tx = if (cell.value is CellValue.Num) x + w - 3 - Fonts.width(shown, Font.REGULAR, size) else x + 3
                        page.text(tx, y - rowH + size * 0.5, size, Font.REGULAR, shown)
                    }
                    x += w
                }
                y -= rowH
            }
            y -= 16
        }
        return pdf.finish(now())
    }

    fun slides(title: String, content: JsonObject): ByteArray {
        val pdf = Pdf(title, SLIDE_W, SLIDE_H)
        val slides = (content["slides"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        if (slides.isEmpty()) pdf.page()
        for (s in slides) {
            val page = pdf.page()
            val m = 48.0
            val heading = DocValidator.plain(s["title"]).orEmpty()
            when (text(s["layout"]) ?: "bullets") {
                "title" -> {
                    val lines = Fonts.wrap(heading, Font.BOLD, 40.0, SLIDE_W - 2 * m)
                    var y = SLIDE_H / 2 + lines.size * 24
                    lines.forEach { l ->
                        page.text((SLIDE_W - Fonts.width(l, Font.BOLD, 40.0)) / 2, y, 40.0, Font.BOLD, l)
                        y -= 48
                    }
                    lines(s["bullets"]).firstOrNull()?.let { sub ->
                        Fonts.wrap(sub, Font.REGULAR, 22.0, SLIDE_W - 2 * m).forEach { l ->
                            page.text((SLIDE_W - Fonts.width(l, Font.REGULAR, 22.0)) / 2, y - 6, 22.0, Font.REGULAR, l, 0.35)
                            y -= 30
                        }
                    }
                }

                "quote" -> {
                    var y = SLIDE_H / 2 + 60
                    val top = y + 30
                    Fonts.wrap(heading, Font.ITALIC, 28.0, SLIDE_W - 4 * m).forEach { l ->
                        page.text(2 * m + 20, y, 28.0, Font.ITALIC, l)
                        y -= 38
                    }
                    page.bar(2 * m, y + 20, 4.0, top - y - 20)
                    lines(s["bullets"]).firstOrNull()?.let { page.text(2 * m + 20, y - 10, 18.0, Font.REGULAR, it, 0.35) }
                }

                else -> {
                    var y = SLIDE_H - m - 30
                    Fonts.wrap(heading, Font.BOLD, 30.0, SLIDE_W - 2 * m).take(2).forEach { l ->
                        page.text(m, y, 30.0, Font.BOLD, l)
                        y -= 36
                    }
                    y -= 10
                    when (text(s["layout"])) {
                        "two_column" -> {
                            val colW = (SLIDE_W - 3 * m) / 2
                            bullets(page, lines(s["left"]), m, y, colW, 20.0)
                            bullets(page, lines(s["right"]), 2 * m + colW, y, colW, 20.0)
                        }

                        "image" -> text(s["image_ref"])?.let(pictures)?.let { pic ->
                            val jpeg = toJpeg(pic)
                            if (jpeg != null) {
                                val boxW = SLIDE_W - 2 * m
                                val boxH = y - m
                                val k = minOf(boxW / pic.width, boxH / pic.height)
                                val w = pic.width * k
                                val h = pic.height * k
                                page.image(pdf.picture(jpeg, pic), (SLIDE_W - w) / 2, y - h, w, h)
                            }
                        }

                        else -> bullets(page, lines(s["bullets"]), m, y, SLIDE_W - 2 * m, 20.0)
                    }
                }
            }
        }
        return pdf.finish(now())
    }

    private fun bullets(page: Pdf.Page, items: List<String>, x: Double, top: Double, width: Double, size: Double) {
        var y = top - size
        for (item in items) {
            val lines = Fonts.wrap(item, Font.REGULAR, size, width - size)
            page.text(x, y, size, Font.REGULAR, "•")
            lines.forEach { l ->
                page.text(x + size, y, size, Font.REGULAR, l)
                y -= size * 1.4
            }
            y -= size * 0.3
        }
    }

    private fun lines(v: JsonElement?): List<String> = when (v) {
        null -> emptyList()
        is JsonArray -> v.mapNotNull { DocValidator.plain(it) }
        else -> listOfNotNull(DocValidator.plain(v))
    }

    /** Flows document blocks down A4 pages. */
    private inner class DocLayout(private val pdf: Pdf) {
        private val margin = 56.0
        private val width = A4_W - 2 * margin
        private var page = pdf.page()
        private var y = A4_H - margin

        private fun ensure(h: Double) {
            if (y - h < margin) newPage()
        }

        private fun newPage() {
            page = pdf.page()
            y = A4_H - margin
        }

        fun run(title: String, blocks: List<JsonObject>) {
            write(title, Font.BOLD, 22.0, 28.0, after = 10.0)
            var numbered = 0
            for (b in blocks) {
                val type = text(b["type"])
                if (type != "numbered") numbered = 0
                when (type) {
                    "heading" -> {
                        val level = (b["level"] as? JsonPrimitive)?.intOrNull?.coerceIn(1, 3) ?: 1
                        val (size, lead) = when (level) {
                            1 -> 17.0 to 22.0
                            2 -> 14.0 to 18.0
                            else -> 12.0 to 16.0
                        }
                        y -= 8
                        ensure(lead * 2)
                        write(DocValidator.plain(b["text"]).orEmpty(), Font.BOLD, size, lead, after = 4.0, align = text(b["align"]))
                    }

                    "paragraph" -> write(DocValidator.plain(b["text"]).orEmpty(), font(b), 11.0, 15.0, after = 6.0, align = text(b["align"]))

                    "quote" -> {
                        val top = y
                        write(DocValidator.plain(b["text"]).orEmpty(), Font.ITALIC, 11.0, 15.0, after = 6.0, indent = 18.0, gray = 0.3)
                        if (y < top) page.bar(margin + 4, y + 6, 2.5, top - y - 6)
                    }

                    "bullets", "numbered" -> {
                        val items = (b["items"] as? JsonArray).orEmpty().mapNotNull { DocValidator.plain(it) }
                        items.forEach { item ->
                            val mark = if (type == "bullets") "•" else "${++numbered}."
                            val lines = Fonts.wrap(item, font(b), 11.0, width - 18)
                            ensure(15.0)
                            page.text(margin + 4, y - 11, 11.0, Font.REGULAR, mark)
                            lines.forEach { l ->
                                ensure(15.0)
                                page.text(margin + 18, y - 11, 11.0, font(b), l)
                                y -= 15
                            }
                            y -= 2
                        }
                        y -= 4
                    }

                    "table" -> table(b)

                    "image" -> image(b)

                    "page_break" -> newPage()
                }
            }
            pdf.footers()
        }

        private fun font(b: JsonObject): Font {
            val bold = (b["bold"] as? JsonPrimitive)?.booleanOrNull == true
            val italic = (b["italic"] as? JsonPrimitive)?.booleanOrNull == true
            return when {
                bold -> Font.BOLD
                italic -> Font.ITALIC
                else -> Font.REGULAR
            }
        }

        private fun write(text: String, font: Font, size: Double, lead: Double, after: Double, align: String? = null, indent: Double = 0.0, gray: Double = 0.0) {
            for (l in Fonts.wrap(text, font, size, width - indent)) {
                ensure(lead)
                val w = Fonts.width(l, font, size)
                val x = when (align) {
                    "center" -> margin + (width - w) / 2
                    "right" -> margin + width - w
                    else -> margin + indent
                }
                page.text(x, y - size, size, font, l, gray)
                y -= lead
            }
            y -= after
        }

        private fun table(b: JsonObject) {
            val rows = (b["rows"] as? JsonArray).orEmpty().mapNotNull { r -> (r as? JsonArray)?.map { DocValidator.plain(it).orEmpty() } }
            val cols = rows.maxOfOrNull { it.size }?.coerceAtLeast(1) ?: return
            val colW = width / cols
            rows.forEachIndexed { ri, row ->
                val font = if (ri == 0) Font.BOLD else Font.REGULAR
                val cells = (0 until cols).map { Fonts.wrap(row.getOrNull(it).orEmpty(), font, 9.0, colW - 8) }
                val h = (cells.maxOf { it.size.coerceAtLeast(1) }) * 12.0 + 8
                ensure(h)
                if (ri == 0) page.fillGray(margin, y - h, width, h, 0.95)
                cells.forEachIndexed { c, lines ->
                    val x = margin + c * colW
                    page.rect(x, y - h, colW, h, 0.75)
                    lines.forEachIndexed { li, l -> page.text(x + 4, y - 13 - li * 12, 9.0, font, l) }
                }
                y -= h
            }
            y -= 10
        }

        private fun image(b: JsonObject) {
            val pic = text(b["image_ref"])?.let(pictures)
            val jpeg = pic?.let(toJpeg)
            if (pic == null || jpeg == null) {
                write("[image]", Font.ITALIC, 10.0, 14.0, after = 6.0, gray = 0.5)
                return
            }
            val k = minOf(width / pic.width, 320.0 / pic.height)
            val w = pic.width * k
            val h = pic.height * k
            ensure(h + 8)
            page.image(pdf.picture(jpeg, pic), margin + (width - w) / 2, y - h, w, h)
            y -= h + 8
            DocValidator.plain(b["text"])?.let { write(it, Font.ITALIC, 9.0, 12.0, after = 6.0, align = "center", gray = 0.4) }
        }
    }

    companion object {
        const val A4_W = 595.28
        const val A4_H = 841.89
        const val SLIDE_W = 960.0
        const val SLIDE_H = 540.0
    }
}

enum class Font(val resource: String, val base: String) {
    REGULAR("F1", "Helvetica"),
    BOLD("F2", "Helvetica-Bold"),
    ITALIC("F3", "Helvetica-Oblique")
}

/** Standard 14 Helvetica metrics (1/1000 em) for ASCII; other Latin-1 letters use an average width. */
object Fonts {
    private val REGULAR = intArrayOf(
        278, 278, 355, 556, 556, 889, 667, 191, 333, 333, 389, 584, 278, 333, 278, 278,
        556, 556, 556, 556, 556, 556, 556, 556, 556, 556, 278, 278, 584, 584, 584, 556,
        1015, 667, 667, 722, 722, 667, 611, 778, 722, 278, 500, 667, 556, 833, 722, 778,
        667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611, 278, 278, 278, 469, 556,
        333, 556, 556, 500, 556, 556, 278, 556, 556, 222, 222, 500, 222, 833, 556, 556,
        556, 556, 333, 500, 278, 556, 500, 722, 500, 500, 500, 334, 260, 334, 584
    )
    private val BOLD = intArrayOf(
        278, 333, 474, 556, 556, 889, 722, 238, 333, 333, 389, 584, 278, 333, 278, 278,
        556, 556, 556, 556, 556, 556, 556, 556, 556, 556, 333, 333, 584, 584, 584, 611,
        975, 722, 722, 722, 722, 667, 611, 778, 722, 278, 556, 722, 611, 833, 722, 778,
        667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611, 333, 278, 333, 584, 556,
        333, 556, 611, 556, 611, 556, 333, 611, 611, 278, 278, 556, 278, 889, 611, 611,
        611, 611, 389, 556, 333, 611, 556, 778, 556, 556, 500, 389, 280, 389, 584
    )

    fun char(c: Char, font: Font): Int {
        val table = if (font == Font.BOLD) BOLD else REGULAR
        return when {
            c.code in 32..126 -> table[c.code - 32]
            c == '•' -> 350
            else -> if (font == Font.BOLD) 611 else 556
        }
    }

    fun width(s: String, font: Font, size: Double): Double = PdfText.clean(s).sumOf { char(it, font) } * size / 1000.0

    /** Word-wraps to [max] points; very long words are broken; line breaks in the text are kept. */
    fun wrap(text: String, font: Font, size: Double, max: Double): List<String> {
        val out = ArrayList<String>()
        for (paragraph in PdfText.clean(text).split('\n')) {
            var line = StringBuilder()
            for (word in paragraph.split(' ')) {
                val candidate = if (line.isEmpty()) word else "$line $word"
                if (width(candidate, font, size) <= max) {
                    line = StringBuilder(candidate)
                    continue
                }
                if (line.isNotEmpty()) out += line.toString()
                line = StringBuilder()
                var rest = word
                while (width(rest, font, size) > max && rest.length > 1) {
                    var n = rest.length - 1
                    while (n > 1 && width(rest.substring(0, n), font, size) > max) n--
                    out += rest.substring(0, n)
                    rest = rest.substring(n)
                }
                line.append(rest)
            }
            out += line.toString()
        }
        return out
    }

    /** Cuts text with an ellipsis so it fits a cell. */
    fun fit(text: String, font: Font, size: Double, max: Double): String {
        if (width(text, font, size) <= max) return text
        var n = text.length
        while (n > 0 && width(text.substring(0, n) + "…", font, size) > max) n--
        return if (n == 0) "" else text.substring(0, n) + "…"
    }
}

object PdfText {
    private val WIN_ANSI: Charset = Charset.forName("windows-1252")

    /** Characters the standard fonts can't draw are replaced; the peso sign becomes "PHP ". */
    fun clean(s: String): String = s.replace("₱", "PHP ").replace('\t', ' ').replace("\r", "")

    /** A PDF string literal in WinAnsi bytes, with ( ) \ escaped and other bytes in octal. */
    fun literal(s: String): String {
        val enc = WIN_ANSI.newEncoder().onUnmappableCharacter(CodingErrorAction.REPLACE).onMalformedInput(CodingErrorAction.REPLACE).replaceWith(byteArrayOf('?'.code.toByte()))
        val buf: ByteBuffer = enc.encode(CharBuffer.wrap(clean(s)))
        val sb = StringBuilder("(")
        while (buf.hasRemaining()) {
            val b = buf.get().toInt() and 0xFF
            when {
                b == '('.code || b == ')'.code || b == '\\'.code -> sb.append('\\').append(b.toChar())
                b in 32..126 -> sb.append(b.toChar())
                else -> sb.append('\\').append(String.format(Locale.ROOT, "%03o", b))
            }
        }
        return sb.append(')').toString()
    }
}

/** Objects, pages and the cross-reference table of one PDF file. */
class Pdf(private val title: String, private val pageW: Double, private val pageH: Double) {
    inner class Page {
        val ops = StringBuilder()
        val images = LinkedHashMap<String, Int>()

        fun text(x: Double, y: Double, size: Double, font: Font, s: String, gray: Double = 0.0) {
            if (s.isEmpty()) return
            ops.append("BT ").append(g(gray)).append(" g /").append(font.resource).append(' ').append(n(size)).append(" Tf ")
                .append(n(x)).append(' ').append(n(y)).append(" Td ").append(PdfText.literal(s)).append(" Tj ET\n")
        }

        fun rect(x: Double, y: Double, w: Double, h: Double, gray: Double) {
            ops.append(g(gray)).append(" G 0.5 w ").append(n(x)).append(' ').append(n(y)).append(' ').append(n(w)).append(' ').append(n(h)).append(" re S\n")
        }

        fun fillGray(x: Double, y: Double, w: Double, h: Double, gray: Double) {
            ops.append(g(gray)).append(" g ").append(n(x)).append(' ').append(n(y)).append(' ').append(n(w)).append(' ').append(n(h)).append(" re f 0 g\n")
        }

        /** A solid ember bar (quotes). */
        fun bar(x: Double, y: Double, w: Double, h: Double) {
            if (h <= 0) return
            ops.append("1 0.541 0.239 rg ").append(n(x)).append(' ').append(n(y)).append(' ').append(n(w)).append(' ').append(n(h)).append(" re f 0 g\n")
        }

        fun image(obj: Int, x: Double, y: Double, w: Double, h: Double) {
            val name = images.getOrPut("Im$obj") { obj }.let { "Im$obj" }
            ops.append("q ").append(n(w)).append(" 0 0 ").append(n(h)).append(' ').append(n(x)).append(' ').append(n(y)).append(" cm /").append(name).append(" Do Q\n")
        }
    }

    private val objects = ArrayList<ByteArray?>()
    private val pages = ArrayList<Page>()

    init {
        repeat(FIRST_FREE - 1) { objects += null }
    }

    fun page(): Page = Page().also { pages += it }

    /** Adds a JPEG picture once and returns its object number. */
    fun picture(jpeg: ByteArray, pic: StudioPicture): Int {
        val space = when (ImageInfo.jpegComponents(jpeg)) {
            1 -> "/DeviceGray"
            4 -> "/DeviceCMYK"
            else -> "/DeviceRGB"
        }
        val (w, h) = ImageInfo.jpeg(jpeg) ?: (pic.width to pic.height)
        val head = "<< /Type /XObject /Subtype /Image /Width $w /Height $h /ColorSpace $space /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpeg.size} >>\nstream\n"
        objects += head.toByteArray(Charsets.ISO_8859_1) + jpeg + "\nendstream".toByteArray(Charsets.ISO_8859_1)
        return objects.size
    }

    /** "n / N" at the bottom of every page. */
    fun footers() {
        val total = pages.size
        if (total < 2) return
        pages.forEachIndexed { i, p ->
            val label = "${i + 1} / $total"
            p.text((pageW - Fonts.width(label, Font.REGULAR, 9.0)) / 2, 24.0, 9.0, Font.REGULAR, label, 0.5)
        }
    }

    fun finish(created: Long): ByteArray {
        if (pages.isEmpty()) page()
        val ascii = Charsets.ISO_8859_1
        objects[CATALOG - 1] = "<< /Type /Catalog /Pages $PAGES 0 R >>".toByteArray(ascii)
        objects[F1 - 1] = font(Font.REGULAR)
        objects[F2 - 1] = font(Font.BOLD)
        objects[F3 - 1] = font(Font.ITALIC)
        val date = java.time.format.DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.ofEpochMilli(created))
        objects[INFO - 1] = "<< /Title ${PdfText.literal(title)} /Producer (Max OS Studio) /Creator (Max OS) /CreationDate (D:${date}Z) >>".toByteArray(ascii)
        val kids = ArrayList<Int>()
        for (p in pages) {
            val raw = p.ops.toString().toByteArray(ascii)
            val packed = deflate(raw)
            objects += "<< /Length ${packed.size} /Filter /FlateDecode >>\nstream\n".toByteArray(ascii) + packed + "\nendstream".toByteArray(ascii)
            val content = objects.size
            val xobjects = if (p.images.isEmpty()) "" else " /XObject << " + p.images.entries.joinToString(" ") { "/${it.key} ${it.value} 0 R" } + " >>"
            objects += (
                "<< /Type /Page /Parent $PAGES 0 R /MediaBox [0 0 ${n(pageW)} ${n(pageH)}] " +
                    "/Resources << /Font << /F1 $F1 0 R /F2 $F2 0 R /F3 $F3 0 R >>$xobjects >> /Contents $content 0 R >>"
                ).toByteArray(ascii)
            kids += objects.size
        }
        objects[PAGES - 1] = "<< /Type /Pages /Kids [${kids.joinToString(" ") { "$it 0 R" }}] /Count ${kids.size} >>".toByteArray(ascii)

        val out = ByteArrayOutputStream()
        out.write("%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n".toByteArray(ascii))
        val offsets = IntArray(objects.size)
        objects.forEachIndexed { i, body ->
            offsets[i] = out.size()
            out.write("${i + 1} 0 obj\n".toByteArray(ascii))
            out.write(body ?: "null".toByteArray(ascii))
            out.write("\nendobj\n".toByteArray(ascii))
        }
        val xref = out.size()
        val sb = StringBuilder("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { sb.append(String.format(Locale.ROOT, "%010d 00000 n \n", it)) }
        sb.append("trailer\n<< /Size ${objects.size + 1} /Root $CATALOG 0 R /Info $INFO 0 R >>\nstartxref\n$xref\n%%EOF\n")
        out.write(sb.toString().toByteArray(ascii))
        return out.toByteArray()
    }

    private fun font(f: Font) = "<< /Type /Font /Subtype /Type1 /BaseFont /${f.base} /Encoding /WinAnsiEncoding >>".toByteArray(Charsets.ISO_8859_1)

    private fun deflate(b: ByteArray): ByteArray {
        val d = Deflater(Deflater.BEST_COMPRESSION)
        d.setInput(b)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }

    private fun n(v: Double): String = String.format(Locale.ROOT, "%.2f", v).trimEnd('0').trimEnd('.')

    private fun g(v: Double): String = n(v.coerceIn(0.0, 1.0))

    private companion object {
        const val CATALOG = 1
        const val PAGES = 2
        const val F1 = 3
        const val F2 = 4
        const val F3 = 5
        const val INFO = 6
        const val FIRST_FREE = 7
    }
}
