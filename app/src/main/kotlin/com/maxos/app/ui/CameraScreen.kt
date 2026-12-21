package com.maxos.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.view.CameraController
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.graphics.scale
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.maxos.app.skills.CameraFeed
import com.maxos.app.skills.WatchSkill
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlinx.coroutines.delay

/** What Max sees while the camera is on. Pictures go out only while this page is visible. */
@Composable
fun CameraScreen(name: String, caption: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var allowed by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) allowed = true else onClose() }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    LaunchedEffect(Unit) {
        delay(WatchSkill.MAX_MS) // also when opened by hand
        onClose()
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (allowed) {
            val worker = remember { Executors.newSingleThreadExecutor() }
            val controller = remember {
                LifecycleCameraController(context).apply {
                    setEnabledUseCases(CameraController.IMAGE_ANALYSIS)
                    imageAnalysisBackpressureStrategy = ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST
                    var sentAt = 0L
                    setImageAnalysisAnalyzer(worker) { image ->
                        image.use {
                            val now = SystemClock.elapsedRealtime()
                            if (now - sentAt >= FRAME_MS) {
                                sentAt = now
                                CameraFeed.sink?.invoke(it.toJpeg())
                            }
                        }
                    }
                }
            }
            DisposableEffect(owner) {
                controller.bindToLifecycle(owner)
                onDispose {
                    controller.unbind()
                    worker.shutdown()
                }
            }
            AndroidView({ PreviewView(it).apply { this.controller = controller } }, Modifier.fillMaxSize())
            Button(
                onClick = {
                    val back = controller.cameraSelector == CameraSelector.DEFAULT_BACK_CAMERA
                    val other = if (back) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
                    if (controller.hasCamera(other)) controller.cameraSelector = other
                },
                modifier = Modifier.align(Alignment.TopEnd).padding(16.dp)
            ) { Text("Flip") }
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.5f)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(caption.ifBlank { "$name can see this. Ask away." }, Modifier.fillMaxWidth(), color = Color.White, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Row(Modifier.fillMaxWidth(), Arrangement.Center) { Button(onClick = onClose) { Text("Close camera") } }
        }
    }
}

private fun ImageProxy.toJpeg(): ByteArray {
    val raw = toBitmap()
    val turned = if (imageInfo.rotationDegrees == 0) raw else Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(imageInfo.rotationDegrees.toFloat()) }, true)
    val scale = (1_024f / maxOf(turned.width, turned.height)).coerceAtMost(1f)
    val small = turned.scale((turned.width * scale).toInt(), (turned.height * scale).toInt())
    return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 75, it) }.toByteArray()
}

private const val FRAME_MS = 1_000L
