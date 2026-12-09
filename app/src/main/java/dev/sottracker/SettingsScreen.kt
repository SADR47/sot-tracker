package dev.sottracker

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Where the source lives; shown on the About card. Update if the repository moves. */
const val REPO_URL = "https://github.com/SADR47/sot-tracker"

internal fun MainActivity.renderSettings() {
    header("Settings", "SOT Tracker ${BuildConfig.VERSION_NAME}", R.color.text2)
    val prefs = Prefs(this)

    // Charging
    card().also { c ->
        text(c, "CHARGE ALERT", 11.5f, R.color.text2, bold = true)
        text(c, "Get a notification when charging reaches a level. Stopping at 80–90% noticeably slows battery wear.",
            14f, R.color.text2, top = 4)
        chips(c, Prefs.CHARGE_ALERT_OPTIONS, prefs.chargeAlert, { if (it == 0) "Off" else "$it%" }) {
            prefs.chargeAlert = it
            render()
        }
    }

    // Tracking status
    card().also { c ->
        text(c, "TRACKING", 11.5f, R.color.text2, bold = true)
        val usage = AppUsage.hasAccess(this)
        val battery = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        settingRow(c, "Usage access", if (usage) "Granted" else "Not granted — no per-app breakdown", usage) {
            startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        settingRow(c, "Background running", if (battery) "Unrestricted" else "Restricted — tracking may have gaps", battery) {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        settingRow(c, "Status notification", "Turn off the \"Tracking status\" category to hide it", null) {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }
        settingRow(c, "Run setup again", "Walk through the permissions step by step", null) {
            onboardingStep = 0
            render()
        }
    }

    // Data
    card().also { c ->
        text(c, "DATA", 11.5f, R.color.text2, bold = true)
        text(c, "Keep history for", 14.5f, R.color.text, top = 8)
        chips(c, Prefs.KEEP_DAYS_OPTIONS, prefs.keepDays, { "$it days" }) {
            prefs.keepDays = it
            render()
            load()
        }
        val stamp = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        button(c, "Export history (CSV)", filled = false, top = 16) {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "text/csv"
                putExtra(Intent.EXTRA_TITLE, "sot-tracker-$stamp.csv")
            }, MainActivity.REQ_EXPORT)
        }
        button(c, "Import history (CSV)", filled = false, top = 8) {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }, MainActivity.REQ_IMPORT)
        }
        button(c, "Delete all history", filled = false, top = 8) {
            AlertDialog.Builder(this)
                .setTitle("Delete all history?")
                .setMessage("This permanently removes every recorded charge cycle from this phone. Export first if you want a backup.")
                .setPositiveButton("Delete") { _, _ ->
                    EventStore.get(this).clear()
                    data = null
                    toast("History deleted")
                    load()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }.setTextColor(col(R.color.bad))
    }

    // About
    card().also { c ->
        text(c, "ABOUT & PRIVACY", 11.5f, R.color.text2, bold = true)
        text(c, "SOT Tracker has no internet permission, no ads, no analytics and no accounts. Everything it records " +
            "stays in this app's private storage on your phone until you export or delete it.", 14f, R.color.text, top = 6)
        text(c, "What's recorded: screen on/off times, battery level and charge, charger state, connection type, " +
            "signal bars and brightness. With usage access, which apps were on screen or running in the background.",
            13.5f, R.color.text2, top = 8)
        text(c, "Estimates are approximate: per-app shares are inferred from timing, not measured by the hardware.",
            13.5f, R.color.text2, top = 8)
        button(c, "Source code on GitHub", filled = false, top = 14) {
            try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(REPO_URL))) } catch (e: Exception) { toast(REPO_URL) }
        }
        text(c, "Version ${BuildConfig.VERSION_NAME} · MIT licence", 12.5f, R.color.text2, top = 12)
    }
}

/** A row of single-choice pills. */
private fun <T> MainActivity.chips(parent: LinearLayout, options: List<T>, selected: T, label: (T) -> String, onPick: (T) -> Unit) {
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    parent.addView(row, lp(top = 10, bottom = 0))
    for (o in options) {
        val sel = o == selected
        row.addView(TextView(this).apply {
            text = label(o)
            textSize = 14f
            gravity = Gravity.CENTER
            minHeight = px(44)
            setPadding(px(6), px(8), px(6), px(8))
            setTextColor(col(if (sel) R.color.on_accent else R.color.text))
            if (sel) setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            background = GradientDrawable().apply {
                cornerRadius = 22 * dp
                if (sel) setColor(col(R.color.accent)) else { setColor(col(R.color.surface2)) }
            }
            contentDescription = label(o) + if (sel) ", selected" else ""
            setOnClickListener { onPick(o) }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = px(6) })
    }
}

/** Tappable row with a status line; [ok] colours the status (null = neutral). */
private fun MainActivity.settingRow(parent: LinearLayout, title: String, status: String, ok: Boolean?, onClick: () -> Unit) {
    val row = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(56)
        setPadding(0, px(8), 0, px(8))
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }
    parent.addView(row, lp(top = 4, bottom = 0))
    val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    text(left, title, 15f, R.color.text)
    text(left, status, 13f, when (ok) { true -> R.color.good; false -> R.color.warn; null -> R.color.text2 }, top = 2)
    row.addView(TextView(this).apply { text = "›"; textSize = 22f; setTextColor(col(R.color.text2)) })
}
