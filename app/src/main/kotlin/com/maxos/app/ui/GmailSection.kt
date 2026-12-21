package com.maxos.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.maxos.app.connectors.AttachmentStore
import com.maxos.app.connectors.GmailClient
import com.maxos.app.connectors.GoogleAuth
import com.maxos.app.connectors.GoogleStatus
import com.maxos.app.connectors.OAuthRouter
import com.maxos.app.connectors.stagePickedFile
import com.maxos.app.storage.AgentSettings
import com.maxos.app.storage.TokenStore
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/** Gmail account connection, diagnostics and the outbox for draft attachments. */
@Composable
fun GmailSection() {
    val context = LocalContext.current
    val settings = remember { AgentSettings(context) }
    val tokens = remember { TokenStore(context) }
    val http = remember { OkHttpClient() }
    val auth = remember { GoogleAuth(http, tokens, { settings.oauthClientId.takeIf { it.isNotBlank() } }) }
    val outbox = remember { AttachmentStore(context) }
    val scope = rememberCoroutineScope()
    var clientId by remember { mutableStateOf(settings.oauthClientId) }
    var statusText by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var version by remember { mutableIntStateOf(0) }
    val status = remember(version) { auth.status() }
    val staged = remember(version) { outbox.list() }

    suspend fun finishSignIn(uri: String) {
        busy = true
        runCatching { auth.complete(uri) }.fold(
            { email -> statusText = if (email != null) "Connected as $email." else "Connected." },
            { statusText = it.message ?: "Sign-in failed." }
        )
        busy = false
        version++
    }

    LaunchedEffect(Unit) {
        OAuthRouter.take()?.let { finishSignIn(it) }
        OAuthRouter.callbacks.collect { finishSignIn(it) }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                busy = true
                runCatching { stagePickedFile(context, uri, outbox) }.fold(
                    { name -> statusText = "Attached \"$name\"." },
                    { statusText = it.message ?: "Couldn't attach that file." }
                )
                busy = false
                version++
            }
        }
    }

    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Gmail", style = MaterialTheme.typography.titleSmall)
        when (status) {
            GoogleStatus.NotConfigured -> Text(
                "Add an OAuth client ID to connect Gmail. Read and draft emails, and send only after you say yes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            GoogleStatus.NotConnected -> Text(
                "Gmail account: off. Read and draft emails, and send only after you say yes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            is GoogleStatus.Connected -> Text(
                "Gmail account: on" + (status.email?.let { " ($it)" } ?: ""),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            is GoogleStatus.Error -> Text(
                "Gmail account: ${status.message}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error
            )
        }
        if (!auth.configured()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextField(
                    value = clientId,
                    onValueChange = { clientId = it },
                    singleLine = true,
                    label = { Text("OAuth client ID") },
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = {
                    settings.oauthClientId = clientId
                    version++
                }) { Text("Save") }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (status !is GoogleStatus.Connected) {
                Button(
                    enabled = !busy && auth.configured(),
                    onClick = {
                        runCatching { auth.begin() }.fold(
                            { req ->
                                runCatching {
                                    CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(context, req.url.toUri())
                                }.onFailure { statusText = "No browser is available for sign-in." }
                                statusText = "Finish signing in in the browser tab, then come back."
                            },
                            { statusText = it.message ?: "Couldn't start sign-in." }
                        )
                    }
                ) { Text("Connect Gmail") }
            } else {
                TextButton(enabled = !busy, onClick = {
                    scope.launch {
                        busy = true
                        val client = GmailClient(http, { auth.accessToken() }, refresh = { auth.forceRefresh() })
                        runCatching { client.profile() }.fold(
                            { mail -> statusText = if (mail.isNullOrBlank()) "Gmail connection works." else "Gmail connection works: $mail" },
                            { statusText = it.message ?: "Gmail connection failed." }
                        )
                        busy = false
                        version++
                    }
                }) { Text("Check") }
                TextButton(enabled = !busy, onClick = {
                    scope.launch {
                        busy = true
                        runCatching { auth.revoke() }
                        statusText = "Disconnected. Local Gmail tokens were removed."
                        busy = false
                        version++
                    }
                }) { Text("Disconnect") }
            }
        }
        Text("Draft attachments", style = MaterialTheme.typography.titleSmall)
        if (staged.isEmpty()) {
            Text(
                "No files attached. Pick up to 5 files to add to a Gmail draft by name.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        staged.forEach { (name, size) ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("$name (${size / 1024} KB)", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    outbox.remove(name)
                    version++
                }) { Text("Remove") }
            }
        }
        TextButton(enabled = !busy, onClick = { picker.launch(arrayOf("*/*")) }) { Text("Attach file") }
        statusText?.let { Note(it) }
    }
}
