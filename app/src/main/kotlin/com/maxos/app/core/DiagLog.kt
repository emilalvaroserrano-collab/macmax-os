package com.maxos.app.core

import android.util.Log
import com.maxos.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Diagnostics for debug and staging builds; release builds log nothing.
 * Never pass it the service key, the instruction, transcripts, screen text or typed text:
 * only names, lengths and outcomes.
 */
object DiagLog {
    const val TAG = "MaxDiag"
    private const val KEEP = 30
    private val QUOTED = Regex("\"[^\"]*\"?")
    private val _recent = MutableStateFlow<List<String>>(emptyList())

    /** The last [KEEP] entries, oldest first. */
    val recent: StateFlow<List<String>> = _recent

    /** [line] is only built when logging is on. */
    inline fun log(line: () -> String) {
        if (BuildConfig.DIAG) write(line())
    }

    @PublishedApi
    internal fun write(line: String) {
        Log.i(TAG, line)
        _recent.update { (it + line).takeLast(KEEP) }
    }

    /** Labels and typed text are quoted in summaries; keep only their length. */
    fun mask(summary: String): String = summary.replace(QUOTED) { "<${it.value.trim('"').length}>" }.take(120)
}
