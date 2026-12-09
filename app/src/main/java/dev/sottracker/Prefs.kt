package dev.sottracker

import android.content.Context

/** Small settings store. */
class Prefs(ctx: Context) {
    private val p = ctx.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var onboarded: Boolean
        get() = p.getBoolean("onboarded", false)
        set(v) = p.edit().putBoolean("onboarded", v).apply()

    /** Notify when charging reaches this %, or 0 for off. */
    var chargeAlert: Int
        get() = p.getInt("charge_alert", 0)
        set(v) = p.edit().putInt("charge_alert", v).apply()

    /** How many days of history to keep. */
    var keepDays: Int
        get() = p.getInt("keep_days", 45)
        set(v) = p.edit().putInt("keep_days", v).apply()

    /** Highest raw brightness value seen, to learn the panel's range on unknown phones. */
    var brightMaxSeen: Int
        get() = p.getInt("bright_max_seen", 0)
        set(v) = p.edit().putInt("bright_max_seen", v).apply()

    companion object {
        val CHARGE_ALERT_OPTIONS = listOf(0, 80, 85, 90, 100)
        val KEEP_DAYS_OPTIONS = listOf(14, 30, 45, 90)
    }
}
