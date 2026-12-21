package com.maxos.app.storage

import android.content.Context

/**
 * Plain preferences whose every value is sealed with a non-exportable Android Keystore AES/GCM key.
 * Replaces the deprecated EncryptedSharedPreferences while keeping the small get/put API the stores use.
 */
class SecretPrefs(context: Context, fileName: String) {
    private val raw = context.applicationContext.getSharedPreferences(fileName, Context.MODE_PRIVATE)
    private val box = KeystoreSecretBox("maxos_prefs_${fileName.replace(Regex("[^A-Za-z0-9_]"), "_")}")

    fun getString(key: String, def: String?): String? {
        val sealed = raw.getString(key, null) ?: return def
        return box.open(sealed) ?: def
    }

    fun all(): Map<String, String> = raw.all.mapNotNull { (k, v) ->
        val plain = (v as? String)?.let(box::open) ?: return@mapNotNull null
        k to plain
    }.toMap()

    internal fun contains(key: String) = raw.contains(key)

    fun edit(): Editor = Editor()

    inner class Editor {
        private val puts = LinkedHashMap<String, String?>()
        fun putString(key: String, value: String?): Editor {
            puts[key] = value
            return this
        }

        fun remove(key: String): Editor {
            puts[key] = null
            return this
        }

        fun apply() = prepared().apply()

        internal fun commit() = prepared().commit()

        private fun prepared(): android.content.SharedPreferences.Editor {
            val editor = raw.edit()
            puts.forEach { (k, v) -> if (v == null) editor.remove(k) else editor.putString(k, box.seal(v)) }
            return editor
        }
    }
}

internal fun securePrefs(context: Context, file: String): SecretPrefs = SecretPrefs(context, file)

interface ApiKeyStore {
    fun get(): String?
    fun set(key: String)
    fun clear()
}

/** API key encrypted with an Android Keystore-backed key (D7). Never logged. */
class SecureApiKeyStore(context: Context) : ApiKeyStore {
    private val prefs = securePrefs(context, FILE)

    override fun get(): String? = prefs.getString(KEY, null)?.takeIf { it.isNotBlank() }
    override fun set(key: String) = prefs.edit().putString(KEY, key.trim()).apply()
    override fun clear() = prefs.edit().remove(KEY).apply()

    private companion object {
        const val FILE = "maxos_secure"
        const val KEY = "gemini_api_key"
    }
}
