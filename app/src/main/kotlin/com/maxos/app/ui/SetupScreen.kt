package com.maxos.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.maxos.app.voice.Voice

@Composable
private fun Page(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(16.dp)) {
        Wordmark()
        Text(title, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.headlineMedium)
        content()
    }
}

@Composable
fun DisclosureScreen(onContinue: () -> Unit) = Page("Before we start") {
    Disclosure()
    Button(onClick = onContinue, Modifier.fillMaxWidth()) { Text("I understand") }
}

@Composable
fun PickVoiceScreen(voice: Voice, sessionActive: Boolean, onSelect: (Voice) -> Unit, onContinue: () -> Unit) = Page("Pick your Max voice") {
    Text("This is who you'll be talking to. Play a sample, and change it any time in Settings.", style = MaterialTheme.typography.bodyLarge, color = MaxColors.textSecondary)
    Section("Voice") { VoicePicker(voice, sessionActive, onSelect) }
    Button(onClick = onContinue, Modifier.fillMaxWidth()) { Text("Continue with ${voice.displayName}") }
}

@Composable
fun SetupScreen(
    hasKey: Boolean,
    hasMic: Boolean,
    hasNotifications: Boolean,
    onSaveKey: (String) -> Unit,
    onRequestPermissions: () -> Unit,
    onOpenSettings: () -> Unit
) = Page("Almost there") {
    var key by remember { mutableStateOf("") }
    Section("Service key") {
        if (hasKey) {
            Text("Saved on this phone", style = MaterialTheme.typography.bodyLarge)
        } else {
            OutlinedTextField(
                value = key,
                onValueChange = { key = it },
                label = { Text("Service key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth()
            )
            Note("Stored encrypted on this phone. Settings › About › Privacy & legal says where to get one.")
            Button(onClick = { onSaveKey(key) }, enabled = key.isNotBlank()) { Text("Save key") }
        }
    }
    Section("Optional voice controls") {
        if (hasMic && hasNotifications) {
            Text("All set", style = MaterialTheme.typography.bodyLarge)
        } else {
            Text("Microphone: ${if (hasMic) "on" else "off"}\nNotifications: ${if (hasNotifications) "on" else "off"}", style = MaterialTheme.typography.bodyLarge)
            Note("Type with just a service key. The microphone is used during voice conversations, with a visible notification, and for \"Hey Max\" if you turn that on.")
            Button(onClick = onRequestPermissions) { Text("Allow") }
        }
    }
    TextButton(onClick = onOpenSettings) { Text("Settings and phone control") }
}

@Preview
@Composable
private fun DisclosurePreview() = MaxTheme { DisclosureScreen {} }

@Preview
@Composable
private fun PickVoicePreview() = MaxTheme { PickVoiceScreen(Voice.KIARA, false, {}, {}) }
