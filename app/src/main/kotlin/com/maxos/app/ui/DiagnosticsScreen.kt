package com.maxos.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maxos.app.core.DiagLog
import com.maxos.app.core.SpeedLog

/** Debug and staging builds: what the model and the phone did last. */
@Composable
fun DiagnosticsScreen(onBack: () -> Unit) {
    val lines by DiagLog.recent.collectAsStateWithLifecycle()
    val samples by SpeedLog.samples.collectAsStateWithLifecycle()
    val speed = remember(samples) { SpeedLog.stats() }
    val context = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(12.dp)) {
        ScreenHeader("Diagnostics", onBack)
        Note("Names, lengths and outcomes only: no speech, screen text or typed text.")
        if (speed.isNotEmpty()) {
            Text("Speed", style = MaterialTheme.typography.titleLarge)
            Note("Last ${samples.size} actions, p50 / p90 / p95 in milliseconds.")
            speed.forEach { (tool, s) ->
                Text(
                    "$tool · ${s.count}× · ${s.p50} / ${s.p90} / ${s.p95} ms",
                    style = TextStyle(fontFamily = JetBrainsMono, fontSize = 12.sp, color = MaxColors.textSecondary)
                )
            }
        }
        Button(
            onClick = { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Max diagnostics", lines.joinToString("\n"))) },
            enabled = lines.isNotEmpty()
        ) { Text("Copy") }
        if (lines.isEmpty()) Note("Nothing yet.")
        lines.asReversed().forEach { Text(it, style = TextStyle(fontFamily = JetBrainsMono, fontSize = 12.sp, color = MaxColors.textSecondary)) }
    }
}
