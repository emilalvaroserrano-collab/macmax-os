package com.maxos.app.code

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Saves and shares project zips; file names come only from sanitised project names. */
object CodeExports {
    fun safeZipName(project: CodeProject): String = CodeProjectStore.sanitizeName(project.name).replace(' ', '-') + ".zip"

    suspend fun save(context: Context, project: CodeProject): String? = withContext(Dispatchers.IO) {
        runCatching {
            val base = context.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
            val dir = File(base, "Code").apply { mkdirs() }
            val file = File(dir, safeZipName(project))
            file.writeBytes(CodeZip.zip(project))
            file.absolutePath
        }.getOrNull()
    }

    suspend fun share(context: Context, project: CodeProject): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "share").apply { mkdirs() }
            val file = File(dir, safeZipName(project))
            file.writeBytes(CodeZip.zip(project))
            val uri = FileProvider.getUriForFile(context, context.packageName + ".files", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/zip"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, project.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(send, "Share ${project.name}").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }
}
