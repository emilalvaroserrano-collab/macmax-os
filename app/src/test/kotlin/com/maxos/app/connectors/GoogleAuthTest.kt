package com.maxos.app.connectors

import com.maxos.app.storage.OAuthTokens
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GoogleAuthTest {
    private class FakeTokens : OAuthTokens {
        var access: String? = null
        var refresh: String? = null
        var expiry = 0L
        var email: String? = null
        var pending: Pair<String, String>? = null
        override fun google(): String? = access
        override fun setGoogle(token: String) {
            access = token
        }
        override fun clearGoogle() {
            access = null
            refresh = null
            expiry = 0
            email = null
        }
        override fun googleAccess(): String? = access
        override fun googleRefresh(): String? = refresh
        override fun googleExpiry(): Long = expiry
        override fun googleEmail(): String? = email
        override fun setGoogleTokens(access: String, refresh: String?, expiresAt: Long, email: String?) {
            this.access = access
            if (!refresh.isNullOrBlank()) this.refresh = refresh
            expiry = expiresAt
            if (!email.isNullOrBlank()) this.email = email
        }
        override fun updateGoogleAccess(access: String, expiresAt: Long) {
            this.access = access
            expiry = expiresAt
        }
        override fun setGoogleEmail(email: String?) {
            this.email = email
        }
        override fun saveOAuthPending(verifier: String, state: String) {
            pending = verifier to state
        }
        override fun takeOAuthPending(): Pair<String, String>? = pending.also { pending = null }
        override fun clearOAuthPending() {
            pending = null
        }
    }

    private lateinit var server: MockWebServer
    private lateinit var tokens: FakeTokens
    private var now = 1_000_000L
    private lateinit var auth: GoogleAuth

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
        tokens = FakeTokens()
        auth = GoogleAuth(
            OkHttpClient(),
            tokens,
            clientId = { "client-123" },
            clock = { now },
            authBase = server.url("/auth").toString(),
            tokenEndpoint = server.url("/token").toString(),
            revokeEndpoint = server.url("/revoke").toString(),
            profileEndpoint = server.url("/profile").toString()
        )
    }

    @After fun tearDown() = server.close()

    @Test fun beginBuildsPkceUrlAndStoresVerifier() {
        val req = auth.begin()
        assertTrue(req.url.startsWith(server.url("/auth").toString()))
        assertTrue(req.url.contains("client_id=client-123"))
        assertTrue(req.url.contains("code_challenge_method=S256"))
        assertTrue(req.url.contains("access_type=offline"))
        assertTrue(req.url.contains("state=${req.state}"))
        assertTrue(req.url.contains("redirect_uri=com.maxos.app%3A%2Foauth2redirect"))
        assertEquals(req.verifier, tokens.pending!!.first)
        assertFalse(req.url.contains(req.verifier))
    }

    @Test fun completeExchangesCodeAndFetchesEmail() = runTest {
        val req = auth.begin()
        server.enqueue(MockResponse(body = """{"access_token":"at1","refresh_token":"rt1","expires_in":3600}"""))
        server.enqueue(MockResponse(body = """{"emailAddress":"me@example.com"}"""))
        val email = auth.complete("com.maxos.app:/oauth2redirect?code=abc&state=${req.state}")
        assertEquals("me@example.com", email)
        assertEquals("at1", tokens.access)
        assertEquals("rt1", tokens.refresh)
        assertEquals("me@example.com", tokens.email)
        assertNull(tokens.pending)
        val tokenRequest = server.takeRequest()
        assertEquals("/token", tokenRequest.url.encodedPath)
        val body = tokenRequest.body!!.utf8()
        assertTrue(body.contains("grant_type=authorization_code"))
        assertTrue(body.contains("code_verifier=${req.verifier}"))
        val profileRequest = server.takeRequest()
        assertEquals("Bearer at1", profileRequest.headers["Authorization"])
        assertTrue(auth.status() is GoogleStatus.Connected)
    }

    @Test fun stateMismatchAndDeniedRedirectDoNotExchange() = runTest {
        val req = auth.begin()
        val mismatch = runCatching { auth.complete("com.maxos.app:/oauth2redirect?code=abc&state=wrong") }
        assertTrue(mismatch.isFailure)
        assertEquals(0, server.requestCount)
        val req2 = auth.begin()
        val denied = runCatching { auth.complete("com.maxos.app:/oauth2redirect?error=access_denied&state=${req2.state}") }
        assertTrue(denied.isFailure)
        assertTrue(denied.exceptionOrNull() is OAuthException)
        assertNull(tokens.pending)
        assertTrue(req.state != req2.state)
    }

    @Test fun accessTokenRefreshesExpiredAndClearsOnInvalidGrant() = runTest {
        tokens.access = "old"
        tokens.refresh = "rt"
        tokens.expiry = now + 10 // inside skew
        server.enqueue(MockResponse(body = """{"access_token":"fresh","expires_in":3600}"""))
        assertEquals("fresh", auth.accessToken())
        assertEquals("fresh", tokens.access)
        assertTrue(tokens.expiry > now)
        val form = server.takeRequest().body!!.utf8()
        assertTrue(form.contains("grant_type=refresh_token"))
        assertTrue(form.contains("refresh_token=rt"))
        assertEquals("fresh", auth.accessToken())
        assertEquals(1, server.requestCount)

        now += 5_000_000
        server.enqueue(MockResponse(body = """{"error":"invalid_grant","error_description":"Token has been revoked"}"""))
        val failed = runCatching { auth.accessToken() }
        assertTrue(failed.isFailure)
        assertNull(tokens.access)
        assertNull(tokens.refresh)
    }

    @Test fun revokeClearsLocallyEvenIfServerFails() = runTest {
        tokens.access = "at"
        tokens.refresh = "rt"
        server.enqueue(MockResponse(code = 500, body = "no"))
        assertFalse(auth.revoke())
        assertNull(tokens.access)
        assertNull(tokens.refresh)
        val form = server.takeRequest().body!!.utf8()
        assertTrue(form.contains("token=rt"))
        assertTrue(auth.status() is GoogleStatus.NotConnected)
    }

    @Test fun missingClientIdIsNotConfigured() {
        val unconfigured = GoogleAuth(OkHttpClient(), tokens, { null })
        assertTrue(unconfigured.status() is GoogleStatus.NotConfigured)
        assertTrue(runCatching { unconfigured.begin() }.isFailure)
    }

    @Test fun parsesRedirectQuery() {
        val q = GoogleAuth.parseQuery("com.maxos.app:/oauth2redirect?code=a%2Bb&state=s1")
        assertEquals("a+b", q["code"])
        assertEquals("s1", q["state"])
        assertTrue(GoogleAuth.parseQuery("com.maxos.app:/oauth2redirect").isEmpty())
    }
}
