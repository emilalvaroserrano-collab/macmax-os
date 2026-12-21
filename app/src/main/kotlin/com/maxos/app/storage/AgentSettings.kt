package com.maxos.app.storage

import android.content.Context
import com.maxos.app.BuildConfig
import com.maxos.app.audio.AudioEngine

/** Legacy AUTONOMOUS preferences fall back to APPROVAL on upgrade. */
enum class ControlMode(val instruction: String) {
    APPROVAL("Work on this. You may plan and run tasks. Always wait for required approvals."),
    DIRECT("Do this. Use individual tools only. No background tasks, learned navigation or batches."),
    GUIDE("Show me. Read and annotate only. Explain how to use controls without touching them.")
}

/** How hard the planner thinks about each step of a longer phone task. */
enum class ThinkingStyle(val label: String, val detail: String, val level: String, val stepMs: Long) {
    QUICK("Quick", "Fastest. Good for everyday tasks.", "low", 12_000),
    BALANCED("Balanced", "A little slower, better with tricky screens.", "medium", 20_000),
    DEEP("Deep", "Slowest and most careful. Uses more quota.", "high", 35_000)
}

/** User-facing agent configuration. Plain preferences: no secrets are stored here. */
class AgentSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    var controlMode: ControlMode
        get() = ControlMode.entries.firstOrNull { it.name == prefs.getString(KEY_MODE, null) } ?: ControlMode.APPROVAL
        set(value) {
            prefs.edit().putString(KEY_MODE, value.name).apply()
        }

    var actionDelayMs: Long
        get() = prefs.getLong("action_delay_ms", 0L).coerceIn(0L, 1000L)
        set(value) {
            prefs.edit().putLong("action_delay_ms", value.coerceIn(0L, 1000L)).apply()
        }

    var thinkingStyle: ThinkingStyle
        get() = ThinkingStyle.entries.firstOrNull { it.name == prefs.getString(KEY_THINKING, null) } ?: ThinkingStyle.QUICK
        set(value) {
            prefs.edit().putString(KEY_THINKING, value.name).apply()
        }

    /** The user has read the privacy disclosure and picked a voice. */
    var onboarded: Boolean
        get() = prefs.getBoolean(KEY_ONBOARDED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ONBOARDED, value).apply()
        }

    /** Let Max use Shizuku for apps that ignore accessibility actions. */
    var powerInput: Boolean
        get() = prefs.getBoolean(KEY_POWER, false)
        set(value) {
            prefs.edit().putBoolean(KEY_POWER, value).apply()
        }

    /** Debug and staging builds only: try the live model with LOW thinking. */
    var diagLowThinking: Boolean
        get() = BuildConfig.DIAG && prefs.getBoolean(KEY_LOW, false)
        set(value) {
            prefs.edit().putBoolean(KEY_LOW, value).apply()
        }

    /** Listen for "Hey Max" while no session is running. Off until the user turns it on. */
    var wakeWord: Boolean
        get() = prefs.getBoolean(KEY_WAKE, false)
        set(value) {
            prefs.edit().putBoolean(KEY_WAKE, value).apply()
        }

    /** Packages whose notifications Max must not read. */
    var hiddenApps: Set<String>
        get() = prefs.getStringSet(KEY_HIDDEN, null).orEmpty().toSet()
        set(value) {
            prefs.edit().putStringSet(KEY_HIDDEN, value).apply()
        }

    /** Playback boost: 1 is the model's original level. Applies immediately, also mid-session. */
    var voiceGain: Float
        get() = prefs.getFloat(KEY_GAIN, AudioEngine.DEFAULT_GAIN).coerceIn(1f, AudioEngine.MAX_GAIN)
        set(value) {
            prefs.edit().putFloat(KEY_GAIN, value).apply()
        }

    /** The ghost finger and outlines while Max works (A3). On by default. */
    var actionTrail: Boolean
        get() = prefs.getBoolean(KEY_TRAIL, true)
        set(value) {
            prefs.edit().putBoolean(KEY_TRAIL, value).apply()
        }

    /** The user's own limit for the conversation store; 0 (off) unless they set one. */
    var autoClearDays: Int
        get() = prefs.getInt(KEY_AUTO_CLEAR, 0)
        set(value) {
            prefs.edit().putInt(KEY_AUTO_CLEAR, value).apply()
        }

    /** Installed-app OAuth client id for Gmail. Not a secret; entered once in Connections. */
    var oauthClientId: String
        get() = prefs.getString(KEY_OAUTH, "").orEmpty().trim()
        set(value) {
            prefs.edit().putString(KEY_OAUTH, value.trim()).apply()
        }

    private companion object {
        const val FILE = "agent_settings"
        const val KEY_THINKING = "thinking_style"
        const val KEY_ONBOARDED = "onboarded"
        const val KEY_POWER = "power_input"
        const val KEY_LOW = "diag_low_thinking"
        const val KEY_WAKE = "wake_word"
        const val KEY_HIDDEN = "hidden_apps"
        const val KEY_GAIN = "voice_gain"
        const val KEY_MODE = "control_mode"
        const val KEY_TRAIL = "action_trail"
        const val KEY_AUTO_CLEAR = "auto_clear_days"
        const val KEY_OAUTH = "oauth_client_id"
    }
}
