package com.maxos.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.maxos.app.storage.MemoryStore

/** "Max remembers": every note, with a way to add and delete them. */
@Composable
fun NotesScreen(memory: MemoryStore, onBack: () -> Unit) {
    var on by remember { mutableStateOf(memory.enabled) }
    var notes by remember { mutableStateOf(memory.facts) }
    var draft by rememberSaveable { mutableStateOf("") }
    var refused by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), Arrangement.spacedBy(16.dp)) {
        ScreenHeader("Max remembers", onBack)
        Note("Max saves a note only when you say \"remember that…\" or type one here. Notes stay encrypted on this phone and are shared with your assistant when a conversation starts, unless the phone is locked.")
        Section("Add a note") {
            OutlinedTextField(
                draft,
                {
                    draft = it
                    refused = false
                },
                Modifier.fillMaxWidth(),
                placeholder = { Text("Kim is my wife") },
                isError = refused,
                supportingText = if (refused) ({ Text("That looks like a password, code, card or account number. Max never keeps those.") }) else null
            )
            Button(
                onClick = {
                    refused = !memory.remember(draft)
                    if (!refused) draft = ""
                    notes = memory.facts
                },
                enabled = draft.isNotBlank()
            ) { Text("Save note") }
        }
        Section("Notes") {
            SwitchRow("Use notes in conversations", on) {
                memory.enabled = it
                on = it
            }
            if (notes.isEmpty()) Text("Nothing yet.", style = MaterialTheme.typography.bodyMedium, color = MaxColors.textSecondary)
            notes.asReversed().forEach { n ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(n.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                    TextButton(
                        onClick = {
                            memory.forget(n.id)
                            notes = memory.facts
                        },
                        Modifier.semantics { contentDescription = "Delete note: ${n.text}" }
                    ) { Text("Delete") }
                }
            }
            if (notes.size > 20) Note("A conversation starts with your 20 newest notes.")
            if (notes.isNotEmpty()) TextButton(onClick = { confirmClear = true }) { Text("Delete all notes") }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Delete all notes?") },
            text = { Text("This can't be undone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        memory.forgetEverything()
                        notes = memory.facts
                        confirmClear = false
                    }
                ) { Text("Delete all") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Keep") } }
        )
    }
}

@Preview
@Composable
private fun NotesPreview() {
    val disk = HashMap<String, String?>()
    val memory = MemoryStore(disk::get, disk::set)
    listOf("Work starts 9 AM", "I prefer Taglish", "Kim is my wife").forEach(memory::remember)
    MaxTheme { NotesScreen(memory) {} }
}
