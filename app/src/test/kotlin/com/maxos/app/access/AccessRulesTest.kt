package com.maxos.app.access

import com.maxos.app.coworkers.UiNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccessRulesTest {
    private val apps = listOf(
        LaunchableApp("YouTube", "yt"),
        LaunchableApp("YouTube Music", "ytm"),
        LaunchableApp("Google Maps", "maps"),
        LaunchableApp("Google Photos", "photos"),
        LaunchableApp("WhatsApp", "wa")
    )
    private fun match(q: String) = AppMatcher.match(q, apps).map { it.packageName }

    @Test fun appMatching() {
        assertEquals(listOf("yt"), match("youtube"))
        assertEquals(listOf("maps"), match("maps"))
        assertEquals(listOf("wa"), match("Whats app"))
        assertEquals(listOf("wa"), match("watsapp"))
        assertEquals(listOf("maps", "photos"), match("google"))
        assertEquals(emptyList<String>(), match("netflix"))
    }

    @Test fun sensitiveApps() {
        for (p in listOf("com.globe.gcash.android", "com.paymaya", "com.google.android.apps.walletnfcrel", "com.bpi.ng.app", "com.x8bit.bitwarden")) {
            assertTrue(p, SensitiveApps.isSensitive(p))
        }
        for (p in listOf("com.whatsapp", "com.android.settings", "com.android.chrome")) assertFalse(p, SensitiveApps.isSensitive(p))
    }

    @Test fun screenshotRefusals() {
        assertNull(snapshotRefusal("com.game", emptyList(), "com.maxos.app"))
        assertNotNull(snapshotRefusal("com.game", listOf(UiNode(editable = true, hint = "Verification code")), "com.maxos.app"))
        assertNotNull(snapshotRefusal("com.game", listOf(UiNode(editable = true, viewId = "enter_card_number")), "com.maxos.app"))
        assertNotNull(snapshotRefusal(null, emptyList(), "com.maxos.app"))
        assertNotNull(snapshotRefusal("com.maxos.app", emptyList(), "com.maxos.app"))
        assertNotNull(snapshotRefusal("com.paypal.android", emptyList(), "com.maxos.app"))
        assertNotNull(snapshotRefusal("com.game", listOf(UiNode(password = true)), "com.maxos.app"))
    }
}
