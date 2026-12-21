package com.maxos.app.connectors

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Files the user explicitly picked to attach later. They stay in app-private storage and are
 * only read back by name for an outgoing draft; a model can never name an arbitrary path.
 */
class AttachmentStore(context: Context) {
    private val dir = File(context.applicationContext.filesDir, "outbox")

    fun list(): List<Pair<String, Long>> {
        val files = dir.listFiles()?.filter { it.isFile && it.name.endsWith(SUFFIX) }.orEmpty()
        return files.map { it.name.removeSuffix(SUFFIX) to it.length() }.sortedBy { it.first }
    }

    fun stage(name: String, mimeType: String, bytes: ByteArray): String {
        if (bytes.size > MAX_BYTES) throw IOException("Attachment is larger than ${MAX_BYTES / 1_000_000} MB.")
        val safe = safeName(name)
        if (list().size >= MAX_FILES && list().none { it.first == safe }) throw IOException("At most $MAX_FILES staged files.")
        dir.mkdirs()
        val meta = safe + SUFFIX
        File(dir, safe).writeBytes(bytes)
        File(dir, meta).writeText(mimeType.take(100))
        return safe
    }

    fun resolve(name: String): OutgoingAttachment? {
        val safe = safeName(name)
        val data = File(dir, safe)
        if (!data.isFile) return null
        if (data.length() > MAX_BYTES) return null
        val mime = runCatching { File(dir, safe + SUFFIX).readText() }.getOrDefault("").ifBlank { guessMime(safe) }
        return OutgoingAttachment(safe, mime, data.readBytes())
    }

    fun remove(name: String): Boolean {
        val safe = safeName(name)
        val a = File(dir, safe).delete()
        File(dir, safe + SUFFIX).delete()
        return a
    }

    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    companion object {
        const val MAX_BYTES = 8 * 1024 * 1024
        const val MAX_FILES = 5
        private const val SUFFIX = ".meta"

        fun safeName(name: String): String = name.substringAfterLast('/').replace(Regex("[\\\\/:*?\"<>|\\p{C}]"), "_").trim('.').take(100).ifBlank { "file" }

        fun guessMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
            "pdf" -> "application/pdf"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "txt" -> "text/plain"
            "csv" -> "text/csv"
            "doc" -> "application/msword"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "zip" -> "application/zip"
            else -> "application/octet-stream"
        }
    }
}

/** Reads a picked document into the staging store, bounded in size and on IO threads. */
suspend fun stagePickedFile(context: Context, uri: Uri, store: AttachmentStore): String = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    var name = "file"
    var mime = "application/octet-stream"
    var size = -1L
    runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                if (nameIdx >= 0) c.getString(nameIdx)?.let { name = it }
                if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
            }
        }
    }
    resolver.getType(uri)?.let { mime = it }
    if (size > AttachmentStore.MAX_BYTES) throw IOException("Attachment is larger than ${AttachmentStore.MAX_BYTES / 1_000_000} MB.")
    val bytes = resolver.openInputStream(uri)?.use { input ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > AttachmentStore.MAX_BYTES) throw IOException("Attachment is larger than ${AttachmentStore.MAX_BYTES / 1_000_000} MB.")
            out.write(buf, 0, n)
        }
        out.toByteArray()
    } ?: throw IOException("Couldn't open that file.")
    store.stage(name, mime, bytes)
}
