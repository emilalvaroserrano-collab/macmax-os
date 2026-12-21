package com.maxos.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.maxos.app.service.AndroidReminderClock
import com.maxos.app.skills.MaxNotificationListener
import com.maxos.app.storage.AgentSettings
import com.maxos.app.storage.reminderStore
import com.maxos.app.storage.routineStore

private class Connection(val name: String, val use: String, val permissions: List<String>)

private val CONNECTIONS = buildList {
    add(Connection("Contacts", "Find who you mean by name.", listOf(Manifest.permission.READ_CONTACTS)))
    add(Connection("Calendar", "Read your day and add events.", listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)))
    if (!com.maxos.app.BuildConfig.PHONE_CONTROL) return@buildList
    add(Connection("Phone calls", "\"Max, call Ana.\"", listOf(Manifest.permission.CALL_PHONE)))
    add(Connection("Text messages", "Send SMS. Max can't read your messages with this.", listOf(Manifest.permission.SEND_SMS)))
    add(Connection("Camera", "Show Max something. Only while the camera page is open.", listOf(Manifest.permission.CAMERA)))
    add(Connection("Location", "Remember places such as home.", listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)))
    if (Build.VERSION.SDK_INT >= 29) {
        add(Connection("Location all the time", "Reminders when you arrive or leave. Turn on Location first, then choose \"Allow all the time\".", listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION)))
    }
}

/** Optional access, each with its own switch-on button, plus what has been set up with it. */
@Composable
fun ConnectionsSection(onOpenAppSettings: () -> Unit) {
    val context = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        refresh++
        onPauseOrDispose { }
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        refresh++
        val activity = context as? android.app.Activity
        // Android no longer shows the question, so App info is the only way left.
        if (result.isNotEmpty() && result.none { it.value } && result.keys.none { activity?.shouldShowRequestPermissionRationale(it) == true }) onOpenAppSettings()
    }
    Section("Connections") {
        Note("All optional. Turn on only what you want Max to use.")
        CONNECTIONS.forEach { c ->
            val on = remember(refresh) { c.permissions.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED } }
            ConnectionRow(c.name, c.use, on) { launcher.launch(c.permissions.toTypedArray()) }
        }
        val notes = remember(refresh) { context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context) }
        ConnectionRow("Notification access", "\"Max, what did I miss?\" and replies. Sign-in codes and banking apps are always hidden from Max.", notes) {
            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        if (Build.VERSION.SDK_INT >= 33) {
            Note("If Text messages or Notification access is greyed out or says \"Restricted setting\": open App info, tap ⋮ in the top corner, choose \"Allow restricted settings\", then try again.")
            TextButton(onClick = onOpenAppSettings) { Text("Open App info") }
        }
        if (notes) NotificationApps(refresh)
        GmailSection()
    }

    val routines = remember(refresh) { routineStore(context).all }
    Section("Routines") {
        if (routines.isEmpty()) Note("None yet. Say \"Max, let me teach you a routine\" or describe the steps.")
        routines.forEach { r ->
            ItemRow(r.name, r.steps.joinToString(" → "), "Delete") {
                routineStore(context).remove(r.name)
                refresh++
            }
        }
    }

    val reminders = remember(refresh) { reminderStore(context).all }
    Section("Reminders") {
        if (reminders.isEmpty()) Note("None. Say \"Remind me to pay the bill on Friday at 9.\"")
        reminders.forEach { r ->
            ItemRow(r.text, r.describe().substringAfter(r.text).removePrefix(", "), "Cancel") {
                AndroidReminderClock(context).cancel(r)
                reminderStore(context).replace(r.id, null)
                refresh++
            }
        }
    }
}

@Composable
private fun NotificationApps(refresh: Int) {
    val settings = AgentSettings(LocalContext.current)
    var hidden by remember { mutableStateOf(settings.hiddenApps) }
    val apps = remember(refresh) { runCatching { MaxNotificationListener.instance?.apps() }.getOrNull().orEmpty() }
    if (apps.isEmpty()) return
    Text("Apps Max may read notifications from (shown when they have one)", style = MaterialTheme.typography.titleSmall)
    apps.forEach { (pkg, name) ->
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(name, style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = pkg !in hidden,
                onCheckedChange = { on ->
                    hidden = if (on) hidden - pkg else hidden + pkg
                    settings.hiddenApps = hidden
                },
                modifier = Modifier.semantics { contentDescription = "Notifications from $name" }
            )
        }
    }
}

@Composable
private fun ConnectionRow(name: String, use: String, on: Boolean, onGrant: () -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(if (on) "$name: on" else name, style = MaterialTheme.typography.titleSmall)
            Text(use, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!on) Button(onClick = onGrant, Modifier.semantics { contentDescription = "Turn on $name" }) { Text("Turn on") }
    }
}

@Composable
private fun ItemRow(title: String, detail: String, action: String, onAction: () -> Unit) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onAction) { Text(action) }
    }
}
