package com.maxos.app.access

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine

/** On-device OCR text formatting: one line per recognised line, capped so a dense screen stays cheap. */
object OcrText {
    const val MAX_CHARS = 2_000

    fun format(lines: List<String>): String = lines.map { it.trim() }.filter { it.isNotEmpty() }
        .joinToString("\n").take(MAX_CHARS)
}

/** Realtime on-device OCR (ML Kit, bundled models, no network). Used on snapshots and screen share. */
object ScreenOcr {
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    suspend fun text(bitmap: Bitmap): String = suspendCancellableCoroutine { cont ->
        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { result ->
                if (cont.isActive) cont.resume(OcrText.format(result.textBlocks.flatMap { block -> block.lines.map { it.text } }))
            }
            .addOnFailureListener { if (cont.isActive) cont.resume("") }
    }
}
