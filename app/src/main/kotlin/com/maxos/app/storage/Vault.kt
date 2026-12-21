package com.maxos.app.storage

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class VaultEntry(
    val label: String,
    val username: String = "",
    val appOrSite: String = "",
    val secret: String,
    val updatedAt: Long = 0
)

/** Values never leave the encrypted store except to app code after authentication. */
interface AuthGate {
    suspend fun authenticate(): Boolean
}

/** Seals a value before it reaches storage. Production uses the Android Keystore. */
interface SecretBox {
    fun seal(plain: String): String
    fun open(sealed: String): String?
}

/** AES/GCM with a non-exportable Android Keystore key. Each value carries its own IV. */
class KeystoreSecretBox(private val alias: String = KEY_ALIAS) : SecretBox {
    override fun seal(plain: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv, Base64.NO_WRAP) + ":" + Base64.encodeToString(data, Base64.NO_WRAP)
    }

    override fun open(sealed: String): String? = runCatching {
        val parts = sealed.split(':', limit = 2)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
        String(cipher.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8)
    }.getOrNull()

    private fun key(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "maxos_vault_key"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

/**
 * Passwords the user asked Max to keep. Values are sealed with [SecretBox] before storage and
 * never appear in logs, notes, the ledger, conversation history or model requests.
 */
class Vault(
    private val load: (String) -> String?,
    private val save: (String, String?) -> Unit,
    private val auth: AuthGate,
    private val box: SecretBox,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    private val json = Json { ignoreUnknownKeys = true }

    private fun entries(): List<VaultEntry> = load(KEY)?.let { runCatching { json.decodeFromString<List<VaultEntry>>(it) }.getOrNull() }.orEmpty()
    private fun write(list: List<VaultEntry>) = save(KEY, json.encodeToString(list))

    fun labels(): List<String> = entries().map { it.label }
    fun count(): Int = entries().size

    suspend fun saveEntry(entry: VaultEntry): Boolean {
        if (!auth.authenticate()) return false
        val stored = entry.copy(secret = box.seal(entry.secret), updatedAt = clock())
        val list = entries().filterNot { it.label.equals(entry.label, true) } + stored
        write(list.takeLast(MAX))
        return true
    }

    /** Only app code sees the value; callers must never send it to a model. */
    suspend fun reveal(label: String): String? {
        if (!auth.authenticate()) return null
        val stored = entries().firstOrNull { it.label.equals(label, true) } ?: return null
        return box.open(stored.secret)
    }

    suspend fun fill(label: String, target: String, typer: suspend (String, String) -> Boolean): Boolean {
        val value = reveal(label) ?: return false
        return typer(target, value)
    }

    suspend fun delete(label: String): Boolean {
        if (!auth.authenticate()) return false
        val list = entries().filterNot { it.label.equals(label, true) }
        if (list.size == entries().size) return false
        write(list)
        return true
    }

    suspend fun import(list: List<VaultEntry>): Int {
        if (!auth.authenticate()) return 0
        val sealed = list.map { it.copy(secret = box.seal(it.secret), updatedAt = it.updatedAt.takeIf { t -> t > 0 } ?: clock()) }
        val merged = (entries() + sealed).distinctBy { it.label.lowercase() to it.username.lowercase() }.takeLast(MAX)
        write(merged)
        return merged.size
    }

    /** Encrypted export: stored values stay sealed. */
    fun export(): String = json.encodeToString(entries())

    companion object {
        const val KEY = "vault_entries"
        const val MAX = 500
        fun open(context: Context, auth: AuthGate): Vault {
            val prefs = securePrefs(context.applicationContext, "maxos_vault")
            return Vault(
                { prefs.getString(KEY, null) },
                { k, v -> prefs.edit().putString(k, v).apply() },
                auth,
                KeystoreSecretBox()
            )
        }
    }
}
