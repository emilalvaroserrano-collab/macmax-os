package com.maxos.app.storage

import android.content.Context

/** Storage contract for OAuth tokens, implemented by Keystore-sealed [TokenStore] and in-memory test fakes. */
interface OAuthTokens {
    fun google(): String?
    fun setGoogle(token: String)
    fun clearGoogle()
    fun googleAccess(): String?
    fun googleRefresh(): String?
    fun googleExpiry(): Long
    fun googleEmail(): String?
    fun setGoogleTokens(access: String, refresh: String?, expiresAt: Long, email: String? = googleEmail())
    fun updateGoogleAccess(access: String, expiresAt: Long)
    fun setGoogleEmail(email: String?)
    fun saveOAuthPending(verifier: String, state: String)
    fun takeOAuthPending(): Pair<String, String>?
    fun clearOAuthPending()
}

/** Connector tokens are Keystore-encrypted. Only counts and lengths are logged. */
class TokenStore(context: Context) : OAuthTokens {
    private val prefs = securePrefs(context.applicationContext, "maxos_connectors")

    override fun google(): String? = prefs.getString("google_token", null)?.takeIf { it.isNotBlank() }
    override fun setGoogle(token: String) = prefs.edit().putString("google_token", token.trim()).apply()
    override fun clearGoogle() {
        prefs.edit()
            .remove("google_token")
            .remove("google_access")
            .remove("google_refresh")
            .remove("google_expiry")
            .remove("google_email")
            .remove("google_scope")
            .apply()
    }

    override fun googleAccess(): String? = prefs.getString("google_access", null)?.takeIf { it.isNotBlank() } ?: google()
    override fun googleRefresh(): String? = prefs.getString("google_refresh", null)?.takeIf { it.isNotBlank() }
    override fun googleExpiry(): Long = prefs.getString("google_expiry", null)?.toLongOrNull() ?: 0L
    override fun googleEmail(): String? = prefs.getString("google_email", null)?.takeIf { it.isNotBlank() }

    override fun setGoogleTokens(access: String, refresh: String?, expiresAt: Long, email: String?) {
        val editor = prefs.edit()
            .putString("google_access", access.trim())
            .putString("google_expiry", expiresAt.toString())
            .putString("google_token", access.trim())
        if (!refresh.isNullOrBlank()) editor.putString("google_refresh", refresh.trim())
        if (!email.isNullOrBlank()) editor.putString("google_email", email.trim())
        editor.apply()
    }

    override fun updateGoogleAccess(access: String, expiresAt: Long) {
        prefs.edit()
            .putString("google_access", access.trim())
            .putString("google_expiry", expiresAt.toString())
            .putString("google_token", access.trim())
            .apply()
    }

    override fun setGoogleEmail(email: String?) {
        prefs.edit().putString("google_email", email?.trim()).apply()
    }

    override fun saveOAuthPending(verifier: String, state: String) {
        prefs.edit().putString("oauth_verifier", verifier).putString("oauth_state", state).apply()
    }

    /** One-time use: clears the pending verifier and state. */
    override fun takeOAuthPending(): Pair<String, String>? {
        val v = prefs.getString("oauth_verifier", null) ?: return null
        val s = prefs.getString("oauth_state", null) ?: return null
        prefs.edit().remove("oauth_verifier").remove("oauth_state").apply()
        return v to s
    }

    override fun clearOAuthPending() {
        prefs.edit().remove("oauth_verifier").remove("oauth_state").apply()
    }

    fun openCode(): String? = prefs.getString("opencode_password", null)?.takeIf { it.isNotBlank() }
    fun setOpenCode(password: String) = prefs.edit().putString("opencode_password", password.trim()).apply()
    fun clearOpenCode() = prefs.edit().remove("opencode_password").apply()

    /** Sealed model catalog and pricing fetched from the local gateway. */
    fun setOpenCodeCache(json: String?) {
        if (json == null) prefs.edit().remove("opencode_cache").apply() else prefs.edit().putString("opencode_cache", json).apply()
    }
    fun openCodeCache(): String? = prefs.getString("opencode_cache", null)
}
