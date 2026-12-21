package com.maxos.app.storage

/** User-owned spending limits. Default ₱150/day and ₱2,000/month. Never changed by a tool or voice. */
class SpendingCap(
    private val load: (String) -> Float?,
    private val save: (String, Float) -> Unit,
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    var daily: Float
        get() = load(DAY) ?: 150f
        set(value) {
            save(DAY, value.coerceIn(0f, 100_000f))
        }
    var monthly: Float
        get() = load(MONTH) ?: 2_000f
        set(value) {
            save(MONTH, value.coerceIn(0f, 1_000_000f))
        }

    @Synchronized
    fun state(): String {
        val (day, month) = periods()
        val spentDay = load(day) ?: 0f
        val spentMonth = load(month) ?: 0f
        return when {
            spentDay >= daily || spentMonth >= monthly -> "stop"
            spentDay >= daily * .8f || spentMonth >= monthly * .8f -> "warn"
            else -> "ok"
        }
    }

    @Synchronized
    fun add(php: Float) {
        if (!php.isFinite() || php <= 0f) return
        val (day, month) = periods()
        save(day, (load(day) ?: 0f) + php)
        save(month, (load(month) ?: 0f) + php)
    }

    private fun periods(): Pair<String, String> {
        val date = java.time.Instant.ofEpochMilli(now()).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        return "spent_day_$date" to "spent_month_${java.time.YearMonth.from(date)}"
    }

    companion object {
        const val DAY = "spend_day_limit"
        const val MONTH = "spend_month_limit"
        fun open(context: android.content.Context) = SpendingCap(
            { key -> context.getSharedPreferences("maxos_limits", android.content.Context.MODE_PRIVATE).getFloat(key, -1f).takeIf { it >= 0 } },
            { key, value -> context.getSharedPreferences("maxos_limits", android.content.Context.MODE_PRIVATE).edit().putFloat(key, value).apply() }
        )
    }
}
