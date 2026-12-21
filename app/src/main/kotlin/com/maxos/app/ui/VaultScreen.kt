package com.maxos.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.maxos.app.storage.SheetAuthGate
import com.maxos.app.storage.Vault
import com.maxos.app.storage.VaultImporter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** FLAG_SECURE is applied to the activity while this screen is shown by the host. */
@Composable
fun VaultScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val vault = remember { Vault.open(context, SheetAuthGate()) }
    var labels by remember { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(Unit) { labels = withContext(Dispatchers.IO) { vault.labels() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Max Vault", style = MaterialTheme.typography.headlineSmall)
        Text("Saved passwords stay encrypted on this phone. Max never says them or sends them to a model.", style = MaterialTheme.typography.bodyMedium)
        Text("Saved (${labels.size}): ${labels.take(20).joinToString(", ")}", style = MaterialTheme.typography.bodyMedium)
        Note("Import a Chrome, Bitwarden, 1Password, LastPass or Samsung Pass password CSV in Max Vault. Delete the CSV after importing; anyone who opens it can read every password.")
        TextButton(onClick = onBack) { Text("Back") }
    }
}

@Composable
private fun Note(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp))
}

internal fun parseVaultCsv(csv: String) = VaultImporter.parse(csv)
