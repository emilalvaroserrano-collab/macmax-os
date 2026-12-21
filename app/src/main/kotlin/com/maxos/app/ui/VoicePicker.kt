package com.maxos.app.ui

import android.content.Context
import android.media.MediaPlayer
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.maxos.app.R
import com.maxos.app.voice.Voice

/** Plays the bundled sample of a voice, one at a time. */
private class VoicePreview(private val context: Context) {
    var playing by mutableStateOf<Voice?>(null)
        private set
    private var player: MediaPlayer? = null

    fun toggle(voice: Voice) {
        val again = playing == voice
        stop()
        if (again) return
        player = MediaPlayer.create(context, voice.preview)?.apply {
            setOnCompletionListener { this@VoicePreview.stop() }
            start()
            playing = voice
        }
    }

    fun stop() {
        player?.release()
        player = null
        playing = null
    }
}

/** Name of the chosen voice; opens a menu of all five, each with a sample. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoicePicker(selected: Voice, sessionActive: Boolean, onSelect: (Voice) -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val preview = remember { VoicePreview(context) }
    var open by remember { mutableStateOf(false) }
    var changedInSession by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { preview.stop() } }
    val close = {
        open = false
        preview.stop()
    }

    Column(modifier, Arrangement.spacedBy(8.dp)) {
        ExposedDropdownMenuBox(open, { if (it) open = true else close() }) {
            DropdownAnchor("Voice", "${selected.displayName} · ${selected.vibe}", Modifier.menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable))
            ExposedDropdownMenu(open, close, shape = CardShape, containerColor = MaxColors.menu, border = Hairline) {
                VoiceItems(
                    selected,
                    preview.playing,
                    // A sample playing into an open microphone would be taken for speech.
                    canPlay = !sessionActive,
                    onPlay = preview::toggle,
                    onSelect = {
                        if (it != selected) changedInSession = sessionActive
                        onSelect(it)
                        close()
                    }
                )
            }
        }
        if (changedInSession && sessionActive) Note("New voice starts on your next conversation.", color = MaxColors.amber)
    }
}

/** The collapsed row of a dropdown. */
@Composable
fun DropdownAnchor(title: String, value: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaxColors.textSecondary, textAlign = androidx.compose.ui.text.style.TextAlign.End)
        Icon(painterResource(R.drawable.ic_expand), null, Modifier.size(20.dp), tint = MaxColors.textTertiary)
    }
}

@Suppress("UnusedReceiverParameter")
@Composable
private fun ColumnScope.VoiceItems(selected: Voice, playing: Voice?, canPlay: Boolean, onPlay: (Voice) -> Unit, onSelect: (Voice) -> Unit) {
    Voice.entries.forEach { v ->
        DropdownMenuItem(
            text = {
                Column {
                    Text(v.displayName, style = MaterialTheme.typography.titleMedium, color = MaxColors.text)
                    Text(v.vibe, style = MaterialTheme.typography.bodySmall, color = MaxColors.textSecondary)
                }
            },
            onClick = { onSelect(v) },
            modifier = Modifier.heightIn(min = 64.dp).semantics { this.selected = v == selected },
            leadingIcon = { VoiceTile(v) },
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (v == selected) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(20.dp), tint = MaxColors.ember)
                    IconButton(onClick = { onPlay(v) }, Modifier.size(44.dp), enabled = canPlay) {
                        val on = v == playing
                        Icon(
                            painterResource(if (on) R.drawable.ic_stop else R.drawable.ic_play),
                            if (on) "Stop ${v.displayName}'s sample" else "Play ${v.displayName}'s sample",
                            tint = if (on) {
                                MaxColors.ember
                            } else if (canPlay) {
                                MaxColors.text
                            } else {
                                MaxColors.textTertiary
                            }
                        )
                    }
                }
            },
            contentPadding = PaddingValues(start = 12.dp, end = 4.dp)
        )
    }
}

@Composable
private fun VoiceTile(voice: Voice) {
    val ring = Brush.linearGradient(listOf(MaxColors.amber, MaxColors.ember, MaxColors.magenta, MaxColors.violet), Offset.Zero, Offset.Infinite)
    Box(Modifier.size(36.dp).border(2.dp, ring, CircleShape), Alignment.Center) {
        Text(voice.displayName.take(1), style = TextStyle(fontFamily = SpaceGrotesk, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, color = MaxColors.text))
    }
}

@Preview(name = "Voice: collapsed")
@Composable
private fun CollapsedPreview() = MaxTheme { Section("Voice & language") { VoicePicker(Voice.SAPPHIRE, false, {}) } }

// Popups don't render in previews, so these show the menu's content.
@Preview(name = "Voice: expanded")
@Composable
private fun ExpandedPreview() = MaxTheme { Section("Voice & language") { VoiceItems(Voice.KIARA, null, true, {}, {}) } }

@Preview(name = "Voice: playing")
@Composable
private fun PlayingPreview() = MaxTheme { Section("Voice & language") { VoiceItems(Voice.KIARA, Voice.ZEUS, true, {}, {}) } }
