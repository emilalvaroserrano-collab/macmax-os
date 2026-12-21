package com.maxos.app.agent

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

internal fun realGuard() = SafetyGuard.fromJson(File("src/main/res/raw/safety_rules.json").readText())

class SafetyGuardTest {
    private val guard = realGuard()
    private fun blocked(id: String, c: ActionContext) = assertEquals(id, (guard.check(c) as Verdict.Block).ruleId)
    private fun held(id: String, c: ActionContext) = assertEquals(id, (guard.check(c) as Verdict.Hold).ruleId)
    private val settings = "com.android.settings"

    @Test fun accessibilityServices() = blocked("enable-accessibility-service", ActionContext("tap", settings, "Use service"))

    @Test fun permissionGrants() = blocked("grant-permissions", ActionContext("tap", "com.google.android.permissioncontroller", "While using the app"))

    @Test fun ownSettings() = blocked("max-os-settings", ActionContext("tap", "com.maxos.app", "Remove API key"))

    @Test fun blindTapOnSecureScreen() = blocked("blind-tap-secure", ActionContext("tap_xy", "x", secureScreen = true))

    @Test fun inventedSecret() = blocked("invented-secret", ActionContext("type_text", "x", targetPassword = true, textFromUser = false))

    @Test fun passwordTheUserSaid() = held("password-typing", ActionContext("type_text", "x", targetPassword = true))

    @Test fun deletes() = held("delete-reset", ActionContext("tap", "x", "Delete chat"))

    @Test fun accountSecurity() = held("account-security", ActionContext("tap", settings, "Screen lock"))

    @Test fun sending() = held("send-message", ActionContext("tap", "com.whatsapp", "Send"))

    @Test fun sendingWithKeyboard() = held("send-via-keyboard", ActionContext("type_text", "com.whatsapp", submit = true))

    @Test fun paymentsNeedAnApproveTap() {
        held("payment", ActionContext("tap", "x", "Pay now"))
        assertTrue((guard.check(ActionContext("tap", "x", "Pay now")) as Verdict.Hold).approveTap)
    }

    @Test fun coordinateTapsFollowTheSameRules() {
        held("payment", ActionContext("tap_xy", "x", "Place order"))
        held("send-message", ActionContext("tap_xy", "com.whatsapp", "Send"))
    }

    @Test fun ordinaryActionsPass() {
        assertEquals(Verdict.Allow, guard.check(ActionContext("tap", settings, "Wi-Fi")))
        assertEquals(Verdict.Allow, guard.check(ActionContext("tap", "x", "Display")))
        assertEquals(Verdict.Allow, guard.check(ActionContext("type_text", "com.google.android.youtube", submit = true)))
    }
}
