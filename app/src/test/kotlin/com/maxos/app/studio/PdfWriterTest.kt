package com.maxos.app.studio

import com.maxos.app.studio.office.Font
import com.maxos.app.studio.office.Fonts
import com.maxos.app.studio.office.PdfText
import com.maxos.app.studio.office.PdfWriter
import java.util.zip.Inflater
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfWriterTest {
    private fun obj(s: String) = Json.parseToJsonElement(s) as JsonObject
    private val clock = { 1_766_300_000_000L }

    @Test fun docHasValidXrefAndPages() {
        val long = (1..400).joinToString(" ") { "word$it" }
        val pdf = PdfWriter(now = clock).doc("Report (draft)", obj("""{"blocks":[{"type":"heading","text":"A (b) \\ c"},{"type":"paragraph","text":"$long"},{"type":"page_break"},{"type":"bullets","items":["x"]}]}"""))
        checkStructure(pdf)
        val text = String(pdf, Charsets.ISO_8859_1)
        assertTrue(Regex("/Count (\\d+)").find(text)!!.groupValues[1].toInt() >= 2)
        val streams = contents(pdf).joinToString("\n")
        assertTrue(streams.contains("(A \\(b\\) \\\\ c) Tj"))
        assertTrue(streams.contains("(\\225) Tj"))
        assertTrue(text.contains("/Title (Report \\(draft\\))"))
    }

    @Test fun sheetsAndSlidesRender() {
        val sheet = PdfWriter(now = clock).sheet("Budget", obj("""{"sheets":[{"name":"S","cells":{"A1":"Total","B1":"=2*21"}}]}"""))
        checkStructure(sheet)
        assertTrue(contents(sheet).joinToString().contains("(42) Tj"))
        val deck = PdfWriter(now = clock).slides("Deck", obj("""{"slides":[{"layout":"title","title":"Hello"},{"layout":"bullets","title":"Two","bullets":["a"]}]}"""))
        checkStructure(deck)
        assertTrue(String(deck, Charsets.ISO_8859_1).contains("/MediaBox [0 0 960 540]"))
        assertEquals("2", Regex("/Count (\\d+)").find(String(deck, Charsets.ISO_8859_1))!!.groupValues[1])
    }

    @Test fun textIsWinAnsiAndWraps() {
        assertEquals("(caf\\351 PHP 5)", PdfText.literal("café ₱5"))
        assertEquals("(\\(\\)\\\\)", PdfText.literal("()\\"))
        assertEquals("(?)", PdfText.literal("你"))
        val lines = Fonts.wrap("the quick brown fox jumps over the lazy dog", Font.REGULAR, 12.0, 100.0)
        assertTrue(lines.size > 1)
        lines.forEach { assertTrue(Fonts.width(it, Font.REGULAR, 12.0) <= 100.0) }
        assertEquals(listOf("a", "b"), Fonts.wrap("a\nb", Font.REGULAR, 12.0, 100.0))
        assertTrue(Fonts.fit("a very long cell value indeed", Font.REGULAR, 9.0, 40.0).endsWith("…"))
    }

    private fun checkStructure(pdf: ByteArray) {
        val s = String(pdf, Charsets.ISO_8859_1)
        assertTrue(s.startsWith("%PDF-1.4"))
        assertTrue(s.endsWith("%%EOF\n"))
        val startxref = Regex("startxref\n(\\d+)\n%%EOF\n$").find(s)!!.groupValues[1].toInt()
        assertTrue(s.startsWith("xref", startxref))
        val count = Regex("xref\n0 (\\d+)\n").find(s, startxref)!!.groupValues[1].toInt()
        val table = s.substring(startxref).lines().drop(3).take(count - 1)
        table.forEachIndexed { i, line ->
            val offset = line.substring(0, 10).toInt()
            assertTrue("object ${i + 1} at $offset", s.startsWith("${i + 1} 0 obj", offset))
        }
    }

    private fun contents(pdf: ByteArray): List<String> {
        val s = String(pdf, Charsets.ISO_8859_1)
        return Regex("/Length (\\d+) /Filter /FlateDecode >>\nstream\n").findAll(s).map { m ->
            val len = m.groupValues[1].toInt()
            val data = pdf.copyOfRange(m.range.last + 1, m.range.last + 1 + len)
            val inf = Inflater().apply { setInput(data) }
            val out = ByteArray(1 shl 20)
            String(out, 0, inf.inflate(out), Charsets.ISO_8859_1)
        }.toList()
    }
}
