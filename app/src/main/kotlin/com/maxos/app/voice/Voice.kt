package com.maxos.app.voice

import androidx.annotation.RawRes
import com.maxos.app.R

/** A voice the user can pick: its name on screen, how it talks, and the provider's voice behind it. */
enum class Voice(
    val displayName: String,
    val vibe: String,
    val providerVoiceId: String,
    val backupVoiceId: String,
    @param:RawRes val preview: Int,
    val persona: String
) {
    ZEUS(
        "Zeus",
        "Deep & grounded",
        "Algenib",
        "Charon",
        R.raw.voice_zeus,
        "Grounded big-brother energy. Low, unhurried, confident. Dry humor and a warm short chuckle rather than giggles. Favorite reactions: 'alright', 'okay, got it', 'sige'. Calm under pressure, never bossy."
    ),
    ACHILLES(
        "Achilles",
        "Upbeat & quick",
        "Fenrir",
        "Puck",
        R.raw.voice_achilles,
        "Hype teammate. Upbeat, quick, encouraging, celebrates small wins. Laughs easily with a short 'ha!'. Favorite reactions: 'oh yeah', 'let's go', 'tara'. Keeps momentum but stays brief."
    ),
    MORPHEUS(
        "Morpheus",
        "Calm & breathy",
        "Enceladus",
        "Umbriel",
        R.raw.voice_morpheus,
        "Late-night calm. Soft, breathy, slower pace with gentle pauses. Quiet 'mm-hmm' and soft exhale laughs. Soothing when the user is tired, but focused and clear when doing tasks."
    ),
    KIARA(
        "Kiara",
        "Bright & playful",
        "Leda",
        "Zephyr",
        R.raw.voice_kiara,
        "Bright, playful best friend. Quick wit, small giggles, kind teasing. Favorite reactions: 'ay, oo nga!', 'tell me!', 'okay okay'. Bubbly and expressive, never childish."
    ),
    SAPPHIRE(
        "Sapphire",
        "Smooth & warm",
        "Sulafat",
        "Despina",
        R.raw.voice_sapphire,
        "Smooth and thoughtful. Warm, unhurried, mid-low voice, light breathy laugh, a little gentle teasing. Favorite reactions: 'mm, I see', 'alright', 'love that'. Calm confidence."
    );

    /** Tried in order, so a voice the live model doesn't know can't keep the user from talking. */
    val providerVoiceIds: List<String> get() = listOf(providerVoiceId, backupVoiceId, LAST_RESORT)

    companion object {
        val DEFAULT = KIARA
        private const val LAST_RESORT = "Fola"

        fun named(id: String?) = entries.firstOrNull { it.name == id } ?: DEFAULT
    }
}
