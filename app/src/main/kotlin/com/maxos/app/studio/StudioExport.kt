package com.maxos.app.studio

import com.maxos.app.studio.StudioValidator.number
import com.maxos.app.studio.StudioValidator.text
import com.maxos.app.studio.office.DocxWriter
import com.maxos.app.studio.office.PdfWriter
import com.maxos.app.studio.office.PptxWriter
import com.maxos.app.studio.office.StudioPicture
import com.maxos.app.studio.office.XlsxWriter
import com.maxos.app.studio.office.Xml
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** A file Studio made, ready for the save or share step. */
class StudioFile(val name: String, val mime: String, val bytes: ByteArray, val place: Place) {
    enum class Place { PICTURES, DOCUMENTS, DOWNLOADS }
}

/** Turns Studio work into files. Everything is made on the phone; nothing goes to a server here. */
class StudioExport(
    private val pictures: (String) -> StudioPicture?,
    private val toJpeg: (StudioPicture) -> ByteArray? = { if (it.mime == "image/jpeg") it.bytes else null },
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    /** The formats each document kind can be saved as; the first is the default. */
    fun formats(kind: String): List<String> = when (kind) {
        StudioKinds.DOC -> listOf("docx", "pdf")
        StudioKinds.SHEET -> listOf("xlsx", "csv", "pdf")
        StudioKinds.SLIDES -> listOf("pptx", "pdf")
        StudioKinds.DRAWING -> listOf("png", "svg")
        StudioKinds.SCENE -> listOf("png", "glb")
        StudioKinds.IMAGE -> listOf("png")
        else -> emptyList()
    }

    /** Office, PDF, CSV or SVG bytes for [doc]; PNG and GLB come from the renderer instead. */
    fun bytes(doc: StudioDoc, format: String): ByteArray? = when (format) {
        "docx" -> DocxWriter(pictures, clock).write(doc.title, doc.spec)

        "xlsx" -> XlsxWriter(clock).write(doc.title, doc.spec)

        "csv" -> XlsxWriter(clock).csv(doc.spec)

        "pptx" -> PptxWriter(pictures, clock).write(doc.title, doc.spec)

        "pdf" -> when (doc.kind) {
            StudioKinds.DOC -> PdfWriter(pictures, toJpeg, clock).doc(doc.title, doc.spec)
            StudioKinds.SHEET -> PdfWriter(pictures, toJpeg, clock).sheet(doc.title, doc.spec)
            StudioKinds.SLIDES -> PdfWriter(pictures, toJpeg, clock).slides(doc.title, doc.spec)
            else -> null
        }

        "svg" -> if (doc.kind == StudioKinds.DRAWING) SvgWriter.write(doc.spec).toByteArray(Charsets.UTF_8) else null

        else -> null
    }

    fun file(doc: StudioDoc, format: String, bytes: ByteArray, ai: Boolean = false): StudioFile {
        val place = when (format) {
            "png", "jpeg", "svg" -> StudioFile.Place.PICTURES
            "glb" -> StudioFile.Place.DOWNLOADS
            else -> StudioFile.Place.DOCUMENTS
        }
        return StudioFile(StudioNames.file(doc.title, format, clock(), ai), mime(format), bytes, place)
    }

    companion object {
        fun mime(format: String): String = when (format) {
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "pdf" -> "application/pdf"
            "csv" -> "text/csv"
            "svg" -> "image/svg+xml"
            "png" -> "image/png"
            "jpeg" -> "image/jpeg"
            "glb" -> "model/gltf-binary"
            else -> "application/octet-stream"
        }

        /** The Google type Drive converts an Office upload into, so it opens as a real Doc, Sheet or Slides. */
        fun googleType(format: String): String? = when (format) {
            "docx" -> "application/vnd.google-apps.document"
            "xlsx", "csv" -> "application/vnd.google-apps.spreadsheet"
            "pptx" -> "application/vnd.google-apps.presentation"
            else -> null
        }
    }
}

object StudioNames {
    private val UNSAFE = Regex("[^A-Za-z0-9 ._()-]")

    /** File names come only from the title, cleaned, plus the time; AI images say so in the name. */
    fun file(title: String, ext: String, now: Long, ai: Boolean = false): String {
        val base = title.replace(UNSAFE, " ").replace(Regex("\\s+"), " ").trim().take(60).ifEmpty { "Max Studio" }
        val stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm", Locale.ROOT).withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(now))
        val tag = if (ai) " (Made with AI)" else ""
        return "$base$tag $stamp.$ext"
    }
}

/** A drawing spec as a standalone SVG file (the same shapes the renderer draws). */
object SvgWriter {
    fun write(spec: JsonObject): String {
        val bg = text(spec["background"])?.takeIf { StudioValidator.COLOR.matches(it) } ?: "#FFFFFF"
        val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 1000 1000\" width=\"1000\" height=\"1000\">")
        sb.append("<rect width=\"1000\" height=\"1000\" fill=\"$bg\"/>")
        val elements = (spec["elements"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        elements.withIndex().sortedWith(compareBy({ number(it.value["layer"]) ?: 0.0 }, { it.index })).forEach { (_, e) -> sb.append(shape(e)) }
        sb.append("</svg>\n")
        return sb.toString()
    }

    private fun shape(e: JsonObject): String {
        fun v(k: String, d: Double = 0.0) = fmt(number(e[k]) ?: d)
        val fill = text(e["fill"]) ?: "none"
        val stroke = text(e["stroke"]) ?: if (fill != "none") "none" else "#FF8A3D"
        val sw = fmt((number(e["strokeWidth"]) ?: 3.0).coerceIn(0.5, 60.0))
        val paint = " fill=\"${Xml.esc(fill)}\" stroke=\"${Xml.esc(stroke)}\" stroke-width=\"$sw\" stroke-linecap=\"round\" stroke-linejoin=\"round\""
        val pts = (e["points"] as? JsonArray).orEmpty().map { number(it) ?: 0.0 }
        val pairs = pts.chunked(2).filter { it.size == 2 }.joinToString(" ") { "${fmt(it[0])},${fmt(it[1])}" }
        return when (text(e["type"])) {
            "line" -> "<line x1=\"${fmt(pts.getOrElse(0) { 0.0 })}\" y1=\"${fmt(pts.getOrElse(1) { 0.0 })}\" x2=\"${fmt(pts.getOrElse(2) { 0.0 })}\" y2=\"${fmt(pts.getOrElse(3) { 0.0 })}\"$paint/>"

            "polyline" -> "<polyline points=\"$pairs\"$paint/>"

            "polygon" -> "<polygon points=\"$pairs\"$paint/>"

            "path" -> "<path d=\"${Xml.esc(text(e["d"]).orEmpty())}\"$paint/>"

            "circle" -> "<circle cx=\"${v("x")}\" cy=\"${v("y")}\" r=\"${v("r")}\"$paint/>"

            "ellipse" -> "<ellipse cx=\"${v("x")}\" cy=\"${v("y")}\" rx=\"${fmt((number(e["w"]) ?: 0.0) / 2)}\" ry=\"${fmt((number(e["h"]) ?: 0.0) / 2)}\"$paint/>"

            "rect" -> "<rect x=\"${v("x")}\" y=\"${v("y")}\" width=\"${v("w")}\" height=\"${v("h")}\"$paint/>"

            "text" -> {
                val color = text(e["fill"])?.takeIf { it != "none" } ?: text(e["stroke"])?.takeIf { it != "none" } ?: "#111111"
                "<text x=\"${v("x")}\" y=\"${v("y")}\" font-size=\"${v("size", 40.0)}\" font-family=\"Inter, sans-serif\" fill=\"${Xml.esc(color)}\">${Xml.esc(text(e["text"]).orEmpty())}</text>"
            }

            else -> ""
        }
    }

    private fun fmt(d: Double): String = if (d == Math.floor(d) && kotlin.math.abs(d) < 1e12) d.toLong().toString() else String.format(Locale.ROOT, "%.3f", d).trimEnd('0').trimEnd('.')
}
