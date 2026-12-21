package com.maxos.app.studio

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.FileProvider
import com.maxos.app.studio.office.StudioPicture
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The phone side of Studio: the screen, MediaStore saves and the share sheet. */
class AndroidStudioPlatform(private val context: Context) : StudioPlatform {
    override fun open() = com.maxos.app.ui.MainActivity.showStudio(context)

    override suspend fun snapshot(size: Int, jpeg: Boolean): ByteArray? = StudioHost.awaitView()?.snapshot(size, jpeg)

    override suspend fun exportGlb(): ByteArray? = StudioHost.awaitView()?.exportGlb()

    override suspend fun save(file: StudioFile): String? = withContext(Dispatchers.IO) { StudioFiles.save(context, file) }

    override suspend fun share(file: StudioFile): Boolean = withContext(Dispatchers.IO) { StudioFiles.share(context, file) }
}

object StudioFiles {
    private const val FOLDER = "Max Studio"

    /** Pictures/Max Studio, Documents/Max Studio or Download/Max Studio; before Android 10, the app's own folders. */
    fun save(context: Context, file: StudioFile): String? = runCatching {
        val type = when (file.place) {
            StudioFile.Place.PICTURES -> Environment.DIRECTORY_PICTURES
            StudioFile.Place.DOCUMENTS -> Environment.DIRECTORY_DOCUMENTS
            StudioFile.Place.DOWNLOADS -> Environment.DIRECTORY_DOWNLOADS
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = when {
                file.place == StudioFile.Place.PICTURES && file.mime.startsWith("image/") && file.mime != "image/svg+xml" ->
                    MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

                file.place == StudioFile.Place.DOWNLOADS -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

                else -> MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, file.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$type/$FOLDER")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(collection, values) ?: return@runCatching null
            resolver.openOutputStream(uri)?.use { it.write(file.bytes) } ?: return@runCatching null
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            "$type/$FOLDER"
        } else {
            val dir = File(context.getExternalFilesDir(type) ?: context.filesDir, FOLDER).apply { mkdirs() }
            File(dir, file.name).writeBytes(file.bytes)
            "Max OS's $type folder"
        }
    }.getOrNull()

    fun share(context: Context, file: StudioFile): Boolean = runCatching {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val out = File(dir, file.name)
        out.writeBytes(file.bytes)
        val uri = FileProvider.getUriForFile(context, context.packageName + ".files", out)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = file.mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_TITLE, file.name)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(send, file.name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        true
    }.getOrDefault(false)

    /** PDF pictures must be JPEG; transparent PNGs go on white. */
    fun toJpeg(picture: StudioPicture): ByteArray? {
        if (picture.mime == "image/jpeg") return picture.bytes
        return runCatching {
            val bmp = BitmapFactory.decodeByteArray(picture.bytes, 0, picture.bytes.size) ?: return@runCatching null
            val flat = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
            Canvas(flat).apply {
                drawColor(Color.WHITE)
                drawBitmap(bmp, 0f, 0f, null)
            }
            ByteArrayOutputStream().use { out ->
                flat.compress(Bitmap.CompressFormat.JPEG, 90, out)
                out.toByteArray()
            }
        }.getOrNull()
    }

    /** A picked photo as PNG or JPEG bytes (other formats such as HEIC are re-encoded), at most 4096 px. */
    fun normalizePhoto(bytes: ByteArray): Pair<ByteArray, String>? {
        StudioPicture.of(bytes)?.let { p -> if (maxOf(p.width, p.height) <= 4096) return p.bytes to p.mime }
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 4096) sample *= 2
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return@runCatching null
            ByteArrayOutputStream().use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
                out.toByteArray() to "image/jpeg"
            }
        }.getOrNull()
    }

    /** The system "remove animations" setting; the renderer then draws at once. */
    fun reducedMotion(context: Context): Boolean = runCatching {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }.getOrDefault(false)
}
