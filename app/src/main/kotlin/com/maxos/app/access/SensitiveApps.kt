package com.maxos.app.access

/** Apps whose screens never leave the phone: banking, wallets, health, password managers (§5.7). */
object SensitiveApps {
    private val PATTERN = Regex(
        "bank|wallet|gcash|paymaya|\\.maya|paypal|venmo|cashapp|squareup\\.cash|revolut|wise\\.android|coinbase|binance|coins\\.ph|" +
            "\\.bpi|\\.bdo|metrobank|seabank|gotyme|tonik|" +
            "healthdata|shealth|\\.health|" +
            "bitwarden|lastpass|onepassword|keepass|dashlane|authenticator|" +
            "philhealth|\\\\.sss|pagibig|egov|rcbc|pnb|landbank|unionbank",
        RegexOption.IGNORE_CASE
    )

    fun isSensitive(packageName: String?) = packageName != null && PATTERN.containsMatchIn(packageName)
}
