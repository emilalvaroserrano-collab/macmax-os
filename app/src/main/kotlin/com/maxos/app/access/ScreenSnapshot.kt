package com.maxos.app.access

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.view.Display
import androidx.annotation.RequiresApi
import androidx.core.graphics.scale
import com.maxos.app.agent.SensitiveFields
import com.maxos.app.coworkers.UiNode
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface Shot {
    /** [ocr] is the on-device OCR text of the same frame (empty when OCR found nothing or failed). */
    class Taken(val jpeg: ByteArray, val width: Int, val height: Int, val ocr: String = "") : Shot
    data class Refused(val reason: String, val privacy: Boolean) : Shot
}

/** Why a screenshot must not leave the phone, or null if it may (§5.7). */
fun snapshotRefusal(packageName: String?, nodes: Collection<UiNode>, ownPackage: String): String? = when {
    packageName == null -> "This screen is protected; I can't look at it."
    packageName == ownPackage -> "I don't take screenshots of Max OS itself."
    SensitiveApps.isSensitive(packageName) -> "I don't look at banking, wallet or health apps."
    nodes.any { it.password || (it.editable && SensitiveFields.matches(it.hint, it.viewId, it.desc)) } -> "There's a private field on screen, so I won't take a screenshot."
    else -> null
}

/** One on-demand screenshot, at most 1280 px on the long edge. */
class ScreenSnapshot(private val service: AccessibilityService, private val controller: AccessibilityPhoneController) {
    private val gate = Mutex()

    suspend fun take(): Shot = gate.withLock {
        takeFrame()
    }

    private suspend fun takeFrame(): Shot {
        if (Build.VERSION.SDK_INT < 30) return Shot.Refused("Screenshots need Android 11 or newer.", false)
        val lock = service.getSystemService(KeyguardManager::class.java)
        if (lock.isDeviceLocked) return Shot.Refused("Unlock the phone first.", true)
        val read = controller.peekScreen()
        if (read.secure || (read.window != null && read.window.displayId != Display.DEFAULT_DISPLAY)) {
            return Shot.Refused("Screen capture is unavailable on this display.", true)
        }
        snapshotRefusal(read.packageName, read.index.values, service.packageName)?.let { return Shot.Refused(it, true) }
        suspend fun stillVisible(): Boolean {
            val current = controller.peekScreen()
            return !lock.isDeviceLocked && !current.secure && current.packageName == read.packageName &&
                current.window == read.window && snapshotRefusal(current.packageName, current.index.values, service.packageName) == null
        }
        controller.setTrailVisible(false)
        val frame = try {
            capture()
        } finally {
            controller.setTrailVisible(true)
        }
        if (frame !is Shot.Taken) return frame
        val unsafe = Shot.Refused("The screen changed or became private.", true)
        if (!stillVisible()) return unsafe
        val ocr = withContext(Dispatchers.Default) {
            val image = BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size) ?: return@withContext ""
            runCatching { ScreenOcr.text(image) }.getOrDefault("")
        }
        if (!stillVisible()) return unsafe
        return Shot.Taken(frame.jpeg, frame.width, frame.height, ocr)
    }

    @RequiresApi(30)
    private suspend fun capture(): Shot = suspendCancellableCoroutine { cont ->
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            Dispatchers.IO.asExecutor(),
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                    val shot = runCatching {
                        result.hardwareBuffer.use { buffer ->
                            val hw = checkNotNull(Bitmap.wrapHardwareBuffer(buffer, result.colorSpace))
                            val full = hw.copy(Bitmap.Config.ARGB_8888, false)
                            val scale = (MAX_EDGE.toFloat() / maxOf(full.width, full.height)).coerceAtMost(1f)
                            val small = full.scale((full.width * scale).toInt(), (full.height * scale).toInt())
                            controller.shotScale = full.width.toFloat() / small.width
                            val out = ByteArrayOutputStream()
                            small.compress(Bitmap.CompressFormat.JPEG, 80, out)
                            Shot.Taken(out.toByteArray(), small.width, small.height)
                        }
                    }.getOrElse { Shot.Refused("The screenshot failed.", false) }
                    if (cont.isActive) cont.resume(shot)
                }

                override fun onFailure(errorCode: Int) {
                    val secure = Build.VERSION.SDK_INT >= 34 && errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
                    val r = if (secure) {
                        Shot.Refused("This screen is protected; I can't look at it.", true)
                    } else {
                        Shot.Refused("The screenshot failed.", false)
                    }
                    if (cont.isActive) cont.resume(r)
                }
            }
        )
    }

    private companion object {
        const val MAX_EDGE = 1280
    }
}
