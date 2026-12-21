package com.maxos.app.connectors

import kotlinx.coroutines.flow.MutableSharedFlow

/** Carries the OAuth redirect URI from MainActivity to whichever connection screen is open. */
object OAuthRouter {
    private val _callbacks = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 4)
    val callbacks = _callbacks

    @Volatile private var pending: String? = null

    fun handle(uri: String?) {
        if (uri.isNullOrBlank() || !uri.startsWith(GoogleAuth.REDIRECT_URI)) return
        pending = uri
        _callbacks.tryEmit(uri)
    }

    fun take(): String? = pending.also { pending = null }
}
