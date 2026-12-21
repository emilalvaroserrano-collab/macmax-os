package com.maxos.app.agent

/** Fields that hold secrets even when the app doesn't mark them as passwords. They follow the password rules. */
object SensitiveFields {
    private val NAME = Regex(
        "\\b(otp|one[- ]?time (code|password|pin)|verification code|security code|auth(entication)? code|2fa|pass ?(word|code|phrase)|m?pin( code)?|" +
            "cvv2?|cvc2?|card (number|no)|(credit|debit) card|iban|(account|routing) (number|no)|acct)\\b",
        RegexOption.IGNORE_CASE
    )

    fun matches(vararg names: String?) = names.any { it != null && NAME.containsMatchIn(it.replace('_', ' ')) }
}
