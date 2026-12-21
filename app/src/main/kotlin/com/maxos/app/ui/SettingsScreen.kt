package com.maxos.app.ui

import android.os.Build
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.maxos.app.BuildConfig
import com.maxos.app.R
import com.maxos.app.audio.AudioEngine
import com.maxos.app.storage.AppMapStore
import com.maxos.app.storage.ControlMode
import com.maxos.app.storage.EffectJournal
import com.maxos.app.storage.ThinkingStyle
import com.maxos.app.voice.Voice
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(
    scroll: ScrollState,
    voice: Voice,
    sessionActive: Boolean,
    onVoiceChange: (Voice) -> Unit,
    thinkingStyle: ThinkingStyle,
    onThinkingStyleChange: (ThinkingStyle) -> Unit,
    hasKey: Boolean,
    onOpenNotes: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    controlMode: ControlMode,
    onControlModeChange: (ControlMode) -> Unit,
    wakeWordOn: Boolean,
    onWakeWordChange: (Boolean) -> Unit,
    noteCount: Int,
    voiceGain: Float,
    onVoiceGainChange: (Float) -> Unit,
    hasMic: Boolean,
    hasNotifications: Boolean,
    phoneControlOn: Boolean,
    onRequestPermissions: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenAccessibilitySettings: () -> Unit,
    onOpenUsage: () -> Unit,
    onBack: () -> Unit,
    powerInputOn: Boolean,
    onPowerInputChange: (Boolean) -> Unit,
    diagLowThinkingOn: Boolean,
    onDiagLowThinkingChange: (Boolean) -> Unit,
    actionTrailOn: Boolean = true,
    onActionTrailChange: (Boolean) -> Unit = {},
    actionDelay: Long = 0,
    onActionDelay: (Long) -> Unit = {},
    instructions: String = "",
    onInstructions: (String) -> Boolean = { false },
    autoClearDays: Int = 0,
    onAutoClearDaysChange: (Int) -> Unit = {},
    onClearConversation: () -> Unit = {},
    onOpenBrowser: () -> Unit = {},
    onOpenStudio: () -> Unit = {},
    onOpenVault: () -> Unit = {},
    onOpenBrains: () -> Unit = {},
    onShutdown: () -> Unit = {},
    onOpenObserver: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var confirmShutdown by remember { mutableStateOf(false) }

    if (confirmShutdown) {
        AlertDialog(
            onDismissRequest = { confirmShutdown = false },
            title = { Text("Shut down Max OS?") },
            text = {
                Text(
                    "This stops any running session and turns off \"Hey Max\". The floating orb goes away once " +
                        "you turn off Max's accessibility service on the next screen. You can reopen Max any time."
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmShutdown = false
                        onShutdown()
                    }
                ) { Text("Shut down") }
            },
            dismissButton = {
                TextButton(onClick = { confirmShutdown = false }) { Text("Cancel") }
            }
        )
    }

    Column(
        modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        ScreenHeader("Settings", onBack)

        Section("Voice & language") {
            VoicePicker(voice, sessionActive, onVoiceChange)
            Text("Loudness", style = MaterialTheme.typography.bodyLarge)
            Slider(
                value = voiceGain,
                onValueChange = onVoiceGainChange,
                valueRange = 1f..AudioEngine.MAX_GAIN,
                modifier = Modifier.semantics { contentDescription = "Voice loudness" }
            )
            Note("${(voiceGain * 100).roundToInt()}% of normal, through the loudspeaker or your headset. Very high settings can sound rough.")
            SwitchRow("\"Hey Max\"", wakeWordOn, onWakeWordChange)
            Note(
                "Say \"Hey Max\" or \"Hey Maxie\" to start talking, even from another app. Just \"Max\" works too, at the start of a sentence. " +
                    "The name is recognized on this phone; nothing is sent anywhere until then. It keeps the microphone on and uses some battery. " +
                    "After restarting the phone, open Max once to turn it back on."
            )
        }

        Section("Thinking") { ThinkingPicker(thinkingStyle, onThinkingStyleChange) }

        Section("Working together") {
            var pace by remember { mutableStateOf(actionDelay) }
            Text("Pause before actions")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0L to "Fast", 400L to "Steady", 900L to "Slow").forEach { (ms, label) ->
                    FilterChip(selected = pace == ms, onClick = {
                        pace = ms
                        onActionDelay(ms)
                    }, label = { Text(label) })
                }
            }
            Note("Hold the floating orb to take over. Screen sharing sends changed images and text for up to five minutes. Connected sessions can use quota even during silence.")
            var draft by remember { mutableStateOf(instructions) }
            var saved by remember { mutableStateOf(instructions) }
            var refused by remember { mutableStateOf(false) }
            OutlinedTextField(
                value = draft,
                onValueChange = {
                    draft = it.take(500)
                    refused = false
                },
                label = { Text("Custom instructions") },
                placeholder = { Text("Use Taglish and explain each step.") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 4
            )
            Note(if (refused) "Remove private codes and secrets first." else "Encrypted on this phone and sent when a new session starts unlocked. Clear the field and save to remove.")
            OutlinedButton(onClick = {
                refused = !onInstructions(draft)
                if (!refused) saved = draft
            }, enabled = draft != saved) { Text(if (draft == saved) "Saved" else "Save instructions") }
        }

        Section("Max remembers") {
            LinkRow("Notes", if (noteCount == 0) "None yet" else "$noteCount", onOpenNotes)
        }

        val app = LocalContext.current.applicationContext
        val effects = remember(app) { EffectJournal.open(app) }
        val review by effects.needsReview.collectAsState()
        val scope = rememberCoroutineScope()
        if (review) {
            Section("Interrupted action") {
                Note("A previous action may have gone through. Check the relevant app before trying again. Clearing this warning will not repeat the action.")
                OutlinedButton(onClick = { scope.launch { effects.reviewed() } }) {
                    Text("I checked the result")
                }
            }
        }

        if (com.maxos.app.BuildConfig.PHONE_CONTROL) {
            Section("Control mode") {
                ControlOption(
                    title = "Show me",
                    description = "Read the screen and point out controls. You do the tapping and typing.",
                    selected = controlMode == ControlMode.GUIDE,
                    onClick = { onControlModeChange(ControlMode.GUIDE) }
                )
                ControlOption(
                    title = "Do this",
                    description = "Use individual tools without background jobs or action batches.",
                    selected = controlMode == ControlMode.DIRECT,
                    onClick = { onControlModeChange(ControlMode.DIRECT) }
                )
                ControlOption(
                    title = "Work on this",
                    description = "Let Max plan and carry out several steps across apps.",
                    selected = controlMode == ControlMode.APPROVAL,
                    onClick = { onControlModeChange(ControlMode.APPROVAL) }
                )
                Note("Changing mode stops current work. Calls, sends, account changes, passwords and destructive actions still require approval. Payments require both a spoken yes and an Approve tap.")
            }
        }

        if (com.maxos.app.BuildConfig.PHONE_CONTROL) {
            Section("Phone control") {
                Text(if (phoneControlOn) "On" else "Off", style = MaterialTheme.typography.titleMedium, color = if (phoneControlOn) MaxColors.ember else MaxColors.text)
                SwitchRow("Show what I'm doing", actionTrailOn, onActionTrailChange)
                Note("A soft fingertip and outline show where Max is about to touch, before it happens. Turn it off for a quieter screen; reduced motion shows outlines only.")
                SwitchRow("Power input", powerInputOn, onPowerInputChange)
                Note(
                    "For apps that ignore accessibility actions, Max can tap, swipe and type through a helper " +
                        "the user installs and starts (Shizuku). Off by default."
                )
                if (phoneControlOn) {
                    Note("Max can read the screen and tap, type and scroll while you talk.")
                    OutlinedButton(onClick = onOpenAccessibilitySettings) { Text("Open Accessibility settings") }
                } else {
                    Note("Follow these steps once. This page updates by itself when it's on.")
                    GuideStep(
                        number = 1,
                        text = "Open Accessibility. Find Max OS, usually under \"Downloaded apps\" or \"Installed apps\", and tap it.",
                        button = "Open Accessibility settings",
                        onClick = onOpenAccessibilitySettings
                    )
                    GuideStep(number = 2, text = "Turn the Max OS switch on, then tap Allow. If it worked, you're done.")
                    if (Build.VERSION.SDK_INT >= 33) {
                        GuideStep(
                            number = 3,
                            text = "Only if Android says \"Restricted setting\": close that message, open App info, tap ⋮ in the top corner, " +
                                "choose \"Allow restricted settings\", then repeat steps 1 and 2. The ⋮ option appears only after you've tried step 2.",
                            button = "Open App info",
                            onClick = onOpenAppSettings
                        )
                    }
                }
            }
        }

        Section("Connections") {
            LinkRow("Max Browser", "Websites Max can read and drive") { onOpenBrowser() }
            LinkRow("Max Vault", "Passwords saved on this phone") { onOpenVault() }
            LinkRow("Brains", "Models for Operator, Vision, Studio and Coding") { onOpenBrains() }
        }
        Section("Create") {
            LinkRow("Max Studio", "Draw, 3D, images, documents and code") { onOpenStudio() }
        }
        Section("System") {
            LinkRow("Shut Down App", "Completely disable the voice agent. Orb disappears. Wake word will not work.") { confirmShutdown = true }
        }
        Section("Privacy") {
            Text("Auto-clear conversation", style = MaterialTheme.typography.bodyLarge)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(0 to "Off", 1 to "1 day", 7 to "7 days", 30 to "30 days").forEach { (days, label) ->
                    FilterChip(selected = autoClearDays == days, onClick = { onAutoClearDaysChange(days) }, label = { Text(label) })
                }
            }
            Note("The current conversation is kept on this phone, encrypted, so Max can continue where you left off after a restart. It stays until you clear it; a time limit is optional and off by default.")
            LinkRow("Clear conversation", "Forget history and end the saved voice session", onClearConversation)
            AppMapsRow()
        }

        Section("Permissions") {
            PermissionRow("Microphone", hasMic, "Used during a conversation, and for \"Hey Max\" if that's on.", onRequestPermissions)
            PermissionRow("Notifications", hasNotifications, "Shows when a conversation is running, with a Stop button.", onRequestPermissions)
            if (!hasMic || !hasNotifications) {
                Note("If Android stops asking, open App info and allow them there.")
                OutlinedButton(onClick = onOpenAppSettings) { Text("Open App info") }
            }
        }

        ConnectionsSection(onOpenAppSettings)

        Section("Account") {
            LinkRow("Service key", if (hasKey) "Saved on this phone" else "Not set", onOpenUsage)
            LinkRow("Usage", "", onOpenUsage)
        }

        if (BuildConfig.DIAG) {
            Section("Diagnostics") {
                LinkRow("What Max did last", "", onOpenDiagnostics)
                SwitchRow("LOW thinking", diagLowThinkingOn, onDiagLowThinkingChange)
                Note("Debug builds only: try the live model with LOW thinking instead of minimal.")
            }
        }

        Section("Developer") {
            LinkRow("MAX Capability Observer", "Locked", onOpenObserver)
        }

        Section("About") { LinkRow("About Max OS", "", onOpenAbout) }
    }
}

@Composable
private fun AppMapsRow() {
    var shown by remember { mutableStateOf(false) }
    LinkRow("Learned app maps", "Review or forget navigation paths") { shown = true }
    if (!shown) return
    val app = LocalContext.current.applicationContext
    var entries by remember { mutableStateOf<List<Pair<String, Int>>?>(null) }
    var forget by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(forget) {
        val remove = forget
        entries = withContext(Dispatchers.IO) {
            val store = AppMapStore.open(app)
            if (remove == "*") {
                store.forgetAll()
            } else if (remove != null) {
                store.forget(remove)
            }
            store.known().map { it.packageName to store.size(it) }
        }
    }
    AlertDialog(
        onDismissRequest = { shown = false },
        title = { Text("Learned app maps") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Note("Max learns paths between common controls on this phone. Private screens and typed values are excluded. Forgotten paths may be learned again.")
                if (entries?.isEmpty() == true) Text("No saved paths.")
                entries.orEmpty().forEach { (pkg, size) ->
                    Text(pkg, modifier = Modifier.padding(top = 12.dp))
                    TextButton(onClick = { forget = pkg }) { Text("Forget · $size bytes") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { shown = false }) { Text("Done") } },
        dismissButton = {
            TextButton(onClick = { forget = "*" }, enabled = !entries.isNullOrEmpty()) { Text("Forget all") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ThinkingPicker(style: ThinkingStyle, onChange: (ThinkingStyle) -> Unit) {
    var open by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(open, { open = it }) {
        DropdownAnchor("Thinking style", style.label, Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable))
        ExposedDropdownMenu(open, { open = false }, shape = CardShape, containerColor = MaxColors.menu, border = Hairline) {
            ThinkingStyle.entries.forEach { t ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(t.label, style = MaterialTheme.typography.titleMedium)
                            Note(t.detail)
                        }
                    },
                    onClick = {
                        onChange(t)
                        open = false
                    },
                    modifier = Modifier.heightIn(min = 64.dp).semantics { selected = t == style },
                    trailingIcon = { if (t == style) Icon(painterResource(R.drawable.ic_check), null, tint = MaxColors.ember) }
                )
            }
        }
    }
    Note("How carefully Max plans longer phone tasks. Talking always stays quick.")
}

@Composable
private fun ControlOption(
    title: String,
    description: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 8.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PermissionRow(
    name: String,
    granted: Boolean,
    detail: String,
    onGrant: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(if (granted) "$name: on" else name, style = MaterialTheme.typography.titleSmall)
            Note(detail)
        }
        if (!granted) {
            Button(onClick = onGrant) { Text("Allow") }
        }
    }
}

@Composable
private fun GuideStep(number: Int, text: String, button: String? = null, onClick: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth()) {
        Text("$number", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
        Column(Modifier.padding(start = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            if (button != null) Button(onClick = onClick) { Text(button) }
        }
    }
}

@Preview(heightDp = 1800)
@Composable
private fun SettingsPreview() = MaxTheme {
    SettingsScreen(
        scroll = ScrollState(0),
        voice = Voice.SAPPHIRE,
        sessionActive = false,
        onVoiceChange = {},
        thinkingStyle = ThinkingStyle.QUICK,
        onThinkingStyleChange = {},
        hasKey = true,
        onOpenNotes = {},
        onOpenAbout = {},
        onOpenDiagnostics = {},
        controlMode = ControlMode.APPROVAL,
        onControlModeChange = {},
        wakeWordOn = true,
        onWakeWordChange = {},
        noteCount = 3,
        voiceGain = 1.5f,
        onVoiceGainChange = {},
        hasMic = true,
        hasNotifications = true,
        phoneControlOn = true,
        onRequestPermissions = {},
        onOpenAppSettings = {},
        onOpenAccessibilitySettings = {},
        onOpenUsage = {},
        onBack = {},
        powerInputOn = false,
        onPowerInputChange = {},
        diagLowThinkingOn = false,
        onDiagLowThinkingChange = {}
    )
}
