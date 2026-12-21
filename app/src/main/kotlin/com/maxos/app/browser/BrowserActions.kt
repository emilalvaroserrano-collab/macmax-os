package com.maxos.app.browser

import android.content.Context
import android.content.Intent
import android.graphics.Color
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri

/** Launches a secure sign-in page in the system Custom Tabs browser. Max never reads that tab. */
fun openSecureTab(context: Context, url: String): Boolean {
    if (!BrowserRouter.isAllowedUrl(url)) return false
    return runCatching {
        val intent = CustomTabsIntent.Builder()
            .setToolbarColor(Color.parseColor("#0B0C0E"))
            .setShowTitle(true)
            .build()
            .intent
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent.setData(url.toUri()))
        true
    }.getOrDefault(false)
}
