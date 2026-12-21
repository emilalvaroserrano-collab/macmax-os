package com.maxos.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.maxos.app.agent.Usage
import java.util.Locale

@Composable
fun UsageScreen(today: Usage, month: Usage, onRemoveKey: () -> Unit, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ScreenHeader("Service key and usage", onBack)
        UsageBlock("Today", today)
        UsageBlock("This month", month)
        Text(
            "Estimated from voice-session token counts. Background-task planning calls are not included; your provider's bill is the real figure.",
            style = MaterialTheme.typography.bodySmall
        )
        OutlinedButton(onClick = onRemoveKey) { Text("Remove service key") }
    }
}

@Composable
private fun UsageBlock(title: String, u: Usage) {
    Column {
        Text("$title: about ${String.format(Locale.US, "$%.3f", u.estimatedCostUsd)}", style = MaterialTheme.typography.titleMedium)
        Text("Audio in ${u.audioInTokens}, audio out ${u.audioOutTokens}")
        Text("Text in ${u.textInTokens}, text out ${u.textOutTokens}, images ${u.videoInTokens}")
    }
}
