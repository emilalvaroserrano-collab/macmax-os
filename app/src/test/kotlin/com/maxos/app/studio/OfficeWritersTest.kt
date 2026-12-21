package com.maxos.app.studio

import com.maxos.app.studio.office.DocxWriter
import com.maxos.app.studio.office.ImageInfo
import com.maxos.app.studio.office.PptxWriter
import com.maxos.app.studio.office.StudioPicture
import com.maxos.app.studio.office.XlsxWriter
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** OOXML writers: every part is well-formed XML, has a content type, and every relationship resolves. */
class OfficeWritersTest {
    private val png = tinyPng(4, 3)
    private val pictures: (String) -> StudioPicture? = { if (it == "img1") StudioPicture.of(png) else null }
    private val clock = { 1_766_300_000_000L }

    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject

    private val doc = obj(
        """{"blocks":[{"type":"heading","level":1,"text":"Plan & <Scope>"},{"type":"paragraph","text":"Line one\nLine two","bold":true,"align":"center"},
        {"type":"bullets","items":["a","b"]},{"type":"numbered","items":["one"]},{"type":"numbered","items":["again"]},
        {"type":"table","rows":[["Name","Cost"],["Design","₱10,000"]]},{"type":"quote","text":"Q"},{"type":"image","image_ref":"img1","text":"cap"},{"type":"page_break"}]}"""
    )
    private val sheet = obj(
        """{"sheets":[{"name":"Budget","cells":{"A1":"Item","B1":"Cost","A2":"Rent","B2":"12000","B3":"=SUM(B2:B2)","C3":"=FOO(1)","D3":"=IF(B3>1,\"ok\",\"no\")","A4":"=1/0","B4":"TRUE"},
        "widths":{"A":14},"number_formats":{"B":"₱#,##0.00","C3":"0.00%"}},{"name":"Two","cells":{"A1":"1"}}]}"""
    )
    private val slides = obj(
        """{"slides":[{"layout":"title","title":"Deck","bullets":["sub"]},{"layout":"bullets","title":"Why","bullets":["a & b"]},{"layout":"two_column","title":"T","left":["l"],"right":"r"},
        {"layout":"image","title":"Pic","image_ref":"img1"},{"layout":"quote","title":"Q","bullets":["By"]}]}"""
    )

    @Test fun docxIsAValidPackage() {
        val parts = unzip(DocxWriter(pictures, clock).write("Proposal", doc))
        checkPackage(parts, "word/document.xml")
        val document = String(parts.getValue("word/document.xml"))
        assertTrue(document.contains("Plan &amp; &lt;Scope&gt;"))
        assertTrue(document.contains("<w:pStyle w:val=\"Heading1\"/>"))
        assertTrue(document.contains("<w:br w:type=\"page\"/>"))
        assertTrue(document.contains("r:embed=\"rIdImg1\""))
        assertTrue(parts.containsKey("word/media/image1.png"))
        golden("document.xml", document)
    }

    @Test fun xlsxKeepsFormulasAndCachedValues() {
        val parts = unzip(XlsxWriter(clock).write("Budget", sheet))
        checkPackage(parts, "xl/workbook.xml")
        val s1 = String(parts.getValue("xl/worksheets/sheet1.xml"))
        assertTrue(s1.contains("<f>SUM(B2:B2)</f><v>12000</v>"))
        assertTrue(s1.contains("t=\"e\"><f>FOO(1)</f><v>#NAME?</v>"))
        assertTrue(s1.contains("t=\"str\"><f>IF(B3&gt;1,&quot;ok&quot;,&quot;no&quot;)</f><v>ok</v>"))
        assertTrue(s1.contains("<c r=\"B4\" s=\"1\" t=\"b\"><v>1</v></c>"))
        assertTrue(String(parts.getValue("xl/workbook.xml")).contains("fullCalcOnLoad=\"1\""))
        assertTrue(String(parts.getValue("xl/styles.xml")).contains("formatCode=\"&quot;₱&quot;#,##0.00\""))
        golden("sheet1.xml", s1)
    }

    @Test fun csvIsSafeToOpen() {
        val csv = String(XlsxWriter(clock).csv(obj("""{"sheets":[{"name":"S","cells":{"A1":"a,b","B1":"=1+1","A2":"=HYPERLINK(\"x\")","B2":"-5","C2":"@cmd"}}]}""")))
        assertEquals("\"a,b\",2,\r\n#NAME?,-5,'@cmd\r\n", csv)
    }

    @Test fun pptxIsAValidPackage() {
        val parts = unzip(PptxWriter(pictures, clock).write("Deck", slides))
        checkPackage(parts, "ppt/presentation.xml")
        assertEquals(5, parts.keys.count { it.matches(Regex("ppt/slides/slide\\d+\\.xml")) })
        assertTrue(String(parts.getValue("ppt/slides/slide2.xml")).contains("a &amp; b"))
        assertTrue(parts.containsKey("ppt/media/image1.png"))
        golden("slide1.xml", String(parts.getValue("ppt/slides/slide1.xml")))
    }

    @Test fun svgEscapesText() {
        val svg = SvgWriter.write(obj("""{"elements":[{"type":"text","x":1,"y":2,"text":"<script>alert(1)</script>"}]}"""))
        assertTrue(svg.contains("&lt;script&gt;"))
        assertTrue(!svg.contains("<script>"))
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(svg.toByteArray()))
    }

    @Test fun pictureSizesAndAiTag() {
        assertEquals(4 to 3, ImageInfo.png(png))
        val tagged = ImageInfo.pngWithText(png, "Comment", "Made with AI")
        assertEquals(4 to 3, ImageInfo.png(tagged))
        assertTrue(String(tagged, Charsets.ISO_8859_1).contains("tEXtComment\u0000Made with AI"))
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xC0.toByte(), 0, 17, 8, 0, 10, 0, 20, 3, 1, 0x22, 0, 2, 0x11, 1, 3, 0x11, 1)
        assertEquals(20 to 10, ImageInfo.jpeg(jpeg))
        assertEquals(3, ImageInfo.jpegComponents(jpeg))
    }

    private fun unzip(bytes: ByteArray): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                out[e.name] = z.readBytes()
            }
        }
        return out
    }

    private fun checkPackage(parts: Map<String, ByteArray>, main: String) {
        assertEquals("[Content_Types].xml", parts.keys.first())
        val builder = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
        val xml = parts.filterKeys { it.endsWith(".xml") || it.endsWith(".rels") }
        xml.forEach { (name, b) -> runCatching { builder.parse(ByteArrayInputStream(b)) }.onFailure { fail("$name is not well-formed: ${it.message}") } }
        val types = String(parts.getValue("[Content_Types].xml"))
        val overrides = Regex("PartName=\"/([^\"]+)\"").findAll(types).map { it.groupValues[1] }.toSet()
        val defaults = Regex("Extension=\"([^\"]+)\"").findAll(types).map { it.groupValues[1] }.toSet()
        assertTrue("$main has a content type", main in overrides)
        overrides.forEach { assertTrue("override for missing $it", it in parts) }
        parts.keys.filter { it != "[Content_Types].xml" && !it.endsWith(".rels") }.forEach { name ->
            assertTrue("no content type for $name", name in overrides || name.substringAfterLast('.') in defaults)
        }
        parts.filterKeys { it.endsWith(".rels") }.forEach { (rels, b) ->
            val base = rels.substringBefore("_rels/").trimEnd('/')
            val ids = HashSet<String>()
            Regex("Id=\"([^\"]+)\"[^>]*Target=\"([^\"]+)\"").findAll(String(b)).forEach { m ->
                assertTrue("duplicate id in $rels", ids.add(m.groupValues[1]))
                val target = File("/" + (if (base.isEmpty()) "" else "$base/") + m.groupValues[2]).normalize().path.removePrefix("/")
                assertTrue("$rels points at missing $target", target in parts)
            }
            val source = (if (base.isEmpty()) "" else "$base/") + rels.substringAfterLast('/').removeSuffix(".rels")
            parts[source]?.let { src ->
                Regex("r:(?:id|embed)=\"([^\"]+)\"").findAll(String(src)).forEach { assertTrue("$source uses undefined ${it.groupValues[1]}", it.groupValues[1] in ids) }
            }
        }
    }

    /**
     * Golden files live in src/test/resources/studio/golden; a changed writer must update them on purpose,
     * by running the tests once with STUDIO_UPDATE_GOLDEN=1 and reviewing the diff.
     */
    private fun golden(name: String, actual: String) {
        val file = File("src/test/resources/studio/golden/$name")
        if (System.getenv("STUDIO_UPDATE_GOLDEN") == "1") {
            file.parentFile.mkdirs()
            file.writeText(actual.trim() + "\n")
        }
        if (!file.exists()) fail("Missing golden file ${file.path}")
        assertEquals("golden $name", file.readText().trim(), actual.trim())
    }

    companion object {
        fun tinyPng(w: Int, h: Int): ByteArray {
            fun chunk(type: String, data: ByteArray): ByteArray {
                val t = type.toByteArray()
                val crc = CRC32().apply {
                    update(t)
                    update(data)
                }.value.toInt()
                return be(data.size) + t + data + be(crc)
            }
            val raw = ByteArray(h * (1 + w * 3)) { i ->
                if (i % (1 + w * 3) == 0) {
                    0
                } else if (i % 3 == 1) {
                    -1
                } else {
                    0
                }
            }
            val d = Deflater().apply {
                setInput(raw)
                finish()
            }
            val buf = ByteArray(1024)
            val idat = buf.copyOf(d.deflate(buf))
            val ihdr = be(w) + be(h) + byteArrayOf(8, 2, 0, 0, 0)
            return byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + chunk("IHDR", ihdr) + chunk("IDAT", idat) + chunk("IEND", ByteArray(0))
        }

        private fun be(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    }
}
