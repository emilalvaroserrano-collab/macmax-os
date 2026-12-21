package com.maxos.app.studio.office

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Office Open XML packages are zips of XML parts; entries keep their order and a fixed date. */
object OfficeZip {
    private const val FIXED_TIME = 315_532_800_000L // 1980-01-01, the earliest zip date

    fun zip(parts: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, bytes) in parts) {
                val e = ZipEntry(name)
                e.time = FIXED_TIME
                z.putNextEntry(e)
                z.write(bytes)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }
}

object Xml {
    const val HEADER = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"

    /** Escapes text and drops characters XML 1.0 cannot hold. */
    fun esc(s: String): String {
        val sb = StringBuilder(s.length + 16)
        for (c in s) {
            when {
                c == '&' -> sb.append("&amp;")
                c == '<' -> sb.append("&lt;")
                c == '>' -> sb.append("&gt;")
                c == '"' -> sb.append("&quot;")
                c == '\'' -> sb.append("&apos;")
                c == '\t' || c == '\n' || c == '\r' -> sb.append(c)
                c < ' ' || c == '\uFFFE' || c == '\uFFFF' -> Unit
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    fun bytes(xml: String): ByteArray = (HEADER + xml).toByteArray(Charsets.UTF_8)
}

/** Picture data with its size in pixels, read from the PNG or JPEG header. */
class StudioPicture(val bytes: ByteArray, val mime: String, val width: Int, val height: Int) {
    val extension: String get() = if (mime == "image/jpeg") "jpeg" else "png"

    companion object {
        fun of(bytes: ByteArray): StudioPicture? {
            ImageInfo.png(bytes)?.let { (w, h) -> return StudioPicture(bytes, "image/png", w, h) }
            ImageInfo.jpeg(bytes)?.let { (w, h) -> return StudioPicture(bytes, "image/jpeg", w, h) }
            return null
        }
    }
}

object ImageInfo {
    private val PNG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    fun png(b: ByteArray): Pair<Int, Int>? {
        if (b.size < 24 || !b.copyOfRange(0, 8).contentEquals(PNG)) return null
        val w = int32(b, 16)
        val h = int32(b, 20)
        return if (w > 0 && h > 0) w to h else null
    }

    fun jpeg(b: ByteArray): Pair<Int, Int>? {
        if (b.size < 4 || (b[0].toInt() and 0xFF) != 0xFF || (b[1].toInt() and 0xFF) != 0xD8) return null
        var i = 2
        while (i + 9 < b.size) {
            if ((b[i].toInt() and 0xFF) != 0xFF) return null
            val marker = b[i + 1].toInt() and 0xFF
            if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) {
                i += 2
                continue
            }
            val len = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                val h = ((b[i + 5].toInt() and 0xFF) shl 8) or (b[i + 6].toInt() and 0xFF)
                val w = ((b[i + 7].toInt() and 0xFF) shl 8) or (b[i + 8].toInt() and 0xFF)
                return if (w > 0 && h > 0) w to h else null
            }
            i += 2 + len
        }
        return null
    }

    /** Number of colour components of a JPEG (1 grey, 3 colour, 4 CMYK), for PDF embedding. */
    fun jpegComponents(b: ByteArray): Int {
        var i = 2
        while (i + 9 < b.size) {
            val marker = b[i + 1].toInt() and 0xFF
            if (marker == 0xD8 || marker == 0x01 || marker in 0xD0..0xD7) {
                i += 2
                continue
            }
            val len = ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) return b[i + 9].toInt() and 0xFF
            i += 2 + len
        }
        return 3
    }

    /** Adds a tEXt chunk after IHDR, so a saved PNG says it was made with AI. */
    fun pngWithText(b: ByteArray, keyword: String, text: String): ByteArray {
        if (png(b) == null) return b
        val ihdrEnd = 8 + 8 + int32(b, 8) + 4
        if (ihdrEnd > b.size) return b
        val data = (keyword + "\u0000" + text).toByteArray(Charsets.ISO_8859_1)
        val type = "tEXt".toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply {
            update(type)
            update(data)
        }.value
        val out = ByteArrayOutputStream()
        out.write(b, 0, ihdrEnd)
        out.write(be32(data.size))
        out.write(type)
        out.write(data)
        out.write(be32(crc.toInt()))
        out.write(b, ihdrEnd, b.size - ihdrEnd)
        return out.toByteArray()
    }

    private fun int32(b: ByteArray, at: Int) = ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or
        ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)

    private fun be32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
}
