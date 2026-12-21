package com.maxos.app.connectors

import com.maxos.app.storage.OAuthTokens
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.Base64
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

class OAuthException(message: String, val code: String = "") : IOException(message)
class OAuthNotConnectedException : IOException("Gmail account isn't connected. Open Settings › Connections.")

/** Result of the OAuth consent step. The verifier and state are kept encrypted until the redirect returns. */
data class AuthRequest(val url: String, val state: String, val verifier: String)

sealed interface GoogleStatus {
    data object NotConfigured : GoogleStatus
    data object NotConnected : GoogleStatus
    data class Connected(val email: String?, val expiresAt: Long) : GoogleStatus
    data class Error(val message: String) : GoogleStatus
}

/**
 * Installed-app OAuth 2.0 with PKCE. The client ID is supplied by the user/build config;
 * no client secret exists in the app. Tokens stay in [TokenStore] (Keystore-sealed).
 */
class GoogleAuth(
    private val client: OkHttpClient,
    private val tokens: OAuthTokens,
    private val clientId: () -> String?,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val authBase: String = "https://accounts.google.com/o/oauth2/v2/auth",
    private val tokenEndpoint: String = "https://oauth2.googleapis.com/token",
    private val revokeEndpoint: String = "https://oauth2.googleapis.com/revoke",
    private val profileEndpoint: String = "https://gmail.googleapis.com/gmail/v1/users/me/profile",
    private val redirectUri: String = REDIRECT_URI
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()

    fun configured(): Boolean = !clientId().isNullOrBlank()

    fun begin(): AuthRequest {
        val id = clientId()?.trim().orEmpty()
        if (id.isEmpty()) failOAuth("Add an OAuth client ID in Connections first.", "not_configured")
        val verifier = randomUrlSafe(64)
        val challenge = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        val state = randomUrlSafe(24)
        tokens.saveOAuthPending(verifier, state)
        val url = buildString {
            append(authBase).append("?client_id=").append(enc(id))
            append("&redirect_uri=").append(enc(redirectUri))
            append("&response_type=code&scope=").append(enc(SCOPES))
            append("&access_type=offline&prompt=consent&include_granted_scopes=true")
            append("&code_challenge=").append(enc(challenge)).append("&code_challenge_method=S256")
            append("&state=").append(enc(state))
        }
        return AuthRequest(url, state, verifier)
    }

    /** Handles the redirect URI from MainActivity. Returns the connected email, if available. */
    suspend fun complete(callbackUri: String): String? {
        val q = parseQuery(callbackUri)
        val error = q["error"]
        if (error != null) {
            tokens.clearOAuthPending()
            failOAuth("Sign-in was cancelled or refused ($error).", error)
        }
        val expected = tokens.takeOAuthPending() ?: failOAuth("There is no sign-in waiting to finish.", "no_pending")
        val (verifier, state) = expected
        if (q["state"] != state) failOAuth("Sign-in answer didn't match this request.", "state")
        val code = q["code"] ?: failOAuth("Sign-in didn't return a code.", "no_code")
        val id = clientId()?.trim().orEmpty()
        if (id.isEmpty()) failOAuth("Add an OAuth client ID in Connections first.", "not_configured")
        val form = FormBody.Builder()
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("client_id", id)
            .add("redirect_uri", redirectUri)
            .add("code_verifier", verifier)
            .build()
        val obj = postForm(tokenEndpoint, form)
        val access = obj.str("access_token") ?: failOAuth("Sign-in didn't return an access token.", "token")
        val refresh = obj.str("refresh_token") ?: tokens.googleRefresh()
        val expiresAt = clock() + (obj.str("expires_in")?.toLongOrNull() ?: 3600L) * 1000L
        tokens.setGoogleTokens(access, refresh, expiresAt)
        val email = fetchEmail(access)
        if (email != null) tokens.setGoogleEmail(email)
        return email
    }

    suspend fun accessToken(): String? = mutex.withLock {
        val access = tokens.googleAccess()
        val expiry = tokens.googleExpiry()
        if (access != null && expiry > clock() + SKEW_MS) return@withLock access
        val refresh = tokens.googleRefresh()
        if (refresh == null && access == null) return@withLock null
        if (refresh == null) return@withLock access
        refreshLocked(refresh)
    }

    suspend fun forceRefresh(): String? = mutex.withLock {
        val refresh = tokens.googleRefresh() ?: run {
            tokens.clearGoogle()
            return@withLock null
        }
        refreshLocked(refresh)
    }

    private suspend fun refreshLocked(refresh: String): String? {
        val id = clientId()?.trim().orEmpty()
        if (id.isEmpty()) return null
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", refresh)
            .add("client_id", id)
            .build()
        return try {
            val obj = postForm(tokenEndpoint, form)
            val access = obj.str("access_token") ?: return null
            val expiresAt = clock() + (obj.str("expires_in")?.toLongOrNull() ?: 3600L) * 1000L
            tokens.updateGoogleAccess(access, expiresAt)
            access
        } catch (e: OAuthException) {
            if (e.code == "invalid_grant") tokens.clearGoogle()
            throw e
        }
    }

    /** Best-effort server revocation, always removes local tokens. */
    suspend fun revoke(): Boolean {
        val token = tokens.googleRefresh() ?: tokens.googleAccess()
        tokens.clearGoogle()
        tokens.clearOAuthPending()
        if (token == null) return false
        return runCatching {
            val req = Request.Builder()
                .url(revokeEndpoint)
                .post(FormBody.Builder().add("token", token).build())
                .build()
            client.newBuilder().callTimeout(Duration.ofSeconds(15)).build().newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }

    fun status(): GoogleStatus = when {
        !configured() -> GoogleStatus.NotConfigured

        tokens.googleAccess() == null && tokens.googleRefresh() == null -> GoogleStatus.NotConnected

        else -> runCatching { GoogleStatus.Connected(tokens.googleEmail(), tokens.googleExpiry()) }
            .getOrElse { GoogleStatus.Error(it.message ?: "Connection problem") }
    }

    private suspend fun fetchEmail(access: String): String? = runCatching {
        val req = Request.Builder().url(profileEndpoint).header("Authorization", "Bearer $access").build()
        val obj = parseObject(client.newCall(req).await())
        obj.str("emailAddress")
    }.getOrNull()

    private suspend fun postForm(url: String, form: FormBody): JsonObject {
        val req = Request.Builder().url(url).post(form).build()
        val text = client.newBuilder().callTimeout(Duration.ofSeconds(30)).build().newCall(req).awaitAllowError()
        val obj = parseObject(text)
        if (text.contains("\"error\"") && obj.str("access_token") == null) {
            val code = obj.str("error") ?: "oauth"
            val desc = obj.str("error_description") ?: "Sign-in failed."
            failOAuth(desc.take(200), code)
        }
        return obj
    }

    private fun parseObject(text: String): JsonObject = runCatching { json.parseToJsonElement(text) as JsonObject }.getOrElse { JsonObject(emptyMap()) }

    private suspend fun Call.await(): String = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                val r = runCatching {
                    response.use {
                        if (!it.isSuccessful) failOAuth("Sign-in failed (${it.code}).", "http_${it.code}")
                        it.body.string()
                    }
                }
                r.fold(cont::resume, cont::resumeWithException)
            }
        })
    }

    private suspend fun Call.awaitAllowError(): String = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = cont.resumeWithException(e)
            override fun onResponse(call: Call, response: Response) {
                val r = runCatching { response.use { it.body.string() } }
                r.fold(cont::resume, cont::resumeWithException)
            }
        })
    }

    private fun failOAuth(message: String, code: String): Nothing = throw OAuthException(message, code)

    private fun JsonObject.str(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull

    companion object {
        const val REDIRECT_URI = "com.maxos.app:/oauth2redirect"
        const val SCOPES = "openid email https://www.googleapis.com/auth/gmail.modify " +
            "https://www.googleapis.com/auth/gmail.send https://www.googleapis.com/auth/drive.file"
        private const val SKEW_MS = 60_000L

        fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
        private fun randomUrlSafe(bytes: Int): String {
            val buf = ByteArray(bytes)
            SecureRandom().nextBytes(buf)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(buf)
        }

        fun parseQuery(uri: String): Map<String, String> {
            val q = uri.substringAfter('?', "").substringBefore('#')
            if (q.isEmpty()) return emptyMap()
            return q.split('&').mapNotNull { part ->
                val i = part.indexOf('=')
                if (i <= 0) {
                    null
                } else {
                    val k = java.net.URLDecoder.decode(part.substring(0, i), "UTF-8")
                    val v = java.net.URLDecoder.decode(part.substring(i + 1), "UTF-8")
                    k to v
                }
            }.toMap()
        }
    }
}
