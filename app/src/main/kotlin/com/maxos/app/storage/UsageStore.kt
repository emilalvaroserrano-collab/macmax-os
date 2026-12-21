package com.maxos.app.storage

import android.content.Context
import com.maxos.app.agent.Usage
import java.time.LocalDate

/** Token totals per day. Holds counts only, so plain preferences are fine. */
class UsageStore(context: Context) {
    private val prefs = context.getSharedPreferences("usage", Context.MODE_PRIVATE)

    fun add(u: Usage) {
        val key = LocalDate.now().toString()
        prefs.edit().putString(key, encode(decode(prefs.getString(key, null)) + u)).apply()
    }

    fun today(): Usage = decode(prefs.getString(LocalDate.now().toString(), null))

    fun month(): Usage {
        val prefix = LocalDate.now().toString().take(7)
        return prefs.all.filterKeys { it.startsWith(prefix) }.values.fold(Usage()) { acc, v -> acc + decode(v as? String) }
    }

    private fun encode(u: Usage) = listOf(u.audioInTokens, u.audioOutTokens, u.videoInTokens, u.textInTokens, u.textOutTokens).joinToString(",")

    private fun decode(s: String?): Usage {
        val n = s?.split(",")?.mapNotNull { it.toLongOrNull() }?.takeIf { it.size == 5 } ?: return Usage()
        return Usage(n[0], n[1], n[2], n[3], n[4])
    }
}
