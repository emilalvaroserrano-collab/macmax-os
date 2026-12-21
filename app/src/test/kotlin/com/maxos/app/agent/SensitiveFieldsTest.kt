package com.maxos.app.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SensitiveFieldsTest {
    @Test fun secretNamesMatch() {
        for (name in listOf(
            "Password",
            "password",
            "one-time code",
            "One Time Code",
            "otp",
            "2fa",
            "mPIN",
            "mpin code",
            "pass code",
            "passphrase",
            "security code",
            "verification code",
            "auth code",
            "cvv2",
            "cvc2",
            "cvv",
            "card number",
            "card no",
            "credit card",
            "debit card",
            "iban",
            "account number",
            "routing number",
            "acct_no",
            "Enter OTP"
        )) {
            assertTrue(name, SensitiveFields.matches(name))
        }
    }

    @Test fun ordinaryNamesDoNotMatch() {
        for (name in listOf("Name", "Email", "Search", "Wi-Fi", "Done", "Message", null)) {
            assertFalse(name ?: "null", SensitiveFields.matches(name))
        }
    }

    @Test fun anyArgumentMatches() {
        assertTrue(SensitiveFields.matches("Name", "Password"))
        assertFalse(SensitiveFields.matches("Name", "Email"))
    }
}
