package dev.sottracker

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout

private const val STEPS = 4

/** First-run flow: what the app does, then the two permissions it needs, explained. */
internal fun MainActivity.renderOnboarding(step: Int) {
    // Progress dots
    val dots = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    for (i in 0 until STEPS) {
        dots.addView(View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = 3 * dp
                setColor(col(if (i <= step) R.color.accent else R.color.line))
            }
        }, LinearLayout.LayoutParams(if (i == step) px(22) else px(8), px(6)).apply { marginEnd = px(6) })
    }
    content.addView(dots, lp(top = 16, bottom = 24))
    dots.contentDescription = "Step ${step + 1} of $STEPS"

    when (step) {
        0 -> welcome()
        1 -> usageStep()
        2 -> backgroundStep()
        else -> doneStep()
    }
}

private fun MainActivity.next() {
    onboardingStep = (onboardingStep ?: 0) + 1
    render()
}

private fun MainActivity.bigIcon() {
    val iv = ImageView(this).apply {
        setImageResource(R.mipmap.ic_launcher)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    content.addView(iv, LinearLayout.LayoutParams(px(88), px(88)).apply { bottomMargin = px(20) })
}

private fun MainActivity.bullet(parent: LinearLayout, title: String, body: String) {
    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
    parent.addView(row, lp(top = 4, bottom = 10))
    row.addView(View(this).apply {
        background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(col(R.color.accent)) }
    }, LinearLayout.LayoutParams(px(8), px(8)).apply { topMargin = px(8); marginEnd = px(12) })
    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    text(col, title, 15.5f, R.color.text, bold = true)
    text(col, body, 14f, R.color.text2, top = 2)
}

private fun MainActivity.welcome() {
    bigIcon()
    text(content, "Know your real screen-on time", 28f, R.color.text, bold = true)
    text(content, "SOT Tracker measures how long your screen is on per charge and shows what drains your battery, " +
        "so you can fix it.", 15.5f, R.color.text2, top = 8)
    val c = card().also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = px(20) }
    bullet(c, "SOT per charge, and a projection", "How long a full charge lasts with your usage pattern.")
    bullet(c, "What's draining it", "Per-app battery share, idle drain, weak signal, brightness.")
    bullet(c, "Private by design", "No internet permission, no ads, no accounts. Your data never leaves the phone.")
    button(content, "Get started", top = 20) { next() }
}

private fun MainActivity.statusLine(parent: LinearLayout, ok: Boolean, okText: String, todoText: String) {
    text(parent, (if (ok) "✓  " else "•  ") + (if (ok) okText else todoText), 14.5f,
        if (ok) R.color.good else R.color.warn, bold = true, top = 12)
}

private fun MainActivity.usageStep() {
    text(content, "See which apps drain your battery", 26f, R.color.text, bold = true)
    text(content, "Android's \"usage access\" lets SOT Tracker see which apps were on screen or running in the " +
        "background, and when. It can't see what you do inside apps, and nothing is sent anywhere.",
        15f, R.color.text2, top = 8)
    val c = card().also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = px(20) }
    text(c, "In the list that opens, find SOT Tracker and turn it on.", 14.5f, R.color.text)
    text(c, "Switch greyed out? Android restricts sideloaded apps: open App info → ⋮ (top right) → " +
        "Allow restricted settings, then try again.", 13.5f, R.color.text2, top = 6)
    val ok = AppUsage.hasAccess(this)
    statusLine(c, ok, "Usage access granted", "Not granted yet")
    if (!ok) {
        button(c, "Open usage access settings") { startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)) }
        button(c, "Open app info", filled = false, top = 8) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }
    button(content, if (ok) "Continue" else "Skip for now", filled = ok, top = 20) { next() }
    if (!ok) text(content, "Without it you still get SOT and drain rates, but no per-app breakdown.",
        13f, R.color.text2, top = 8)
}

private fun MainActivity.backgroundStep() {
    text(content, "Keep tracking reliable", 26f, R.color.text, bold = true)
    text(content, "To count screen-on time, the app listens for screen and battery changes in the background. " +
        "Many phones stop background apps to save power, which would leave gaps in your stats. " +
        "The tracker only wakes on those events, so its own drain is negligible.",
        15f, R.color.text2, top = 8)

    val pm = getSystemService(PowerManager::class.java)
    val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)
    val notifOk = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    val c = card().also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = px(20) }
    text(c, "1. Unrestricted battery use", 15.5f, R.color.text, bold = true)
    statusLine(c, batteryOk, "Allowed", "Not allowed yet")
    if (!batteryOk) button(c, "Allow background running") {
        startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
    }
    text(c, "OnePlus, Oppo, Xiaomi, Samsung: also check App info → Battery → Unrestricted (or \"Allow background activity\").",
        13.5f, R.color.text2, top = 10)

    val c2 = card()
    text(c2, "2. Status notification", 15.5f, R.color.text, bold = true)
    text(c2, "Shows your live SOT. Android requires a notification for background tracking; you can minimise it later.",
        13.5f, R.color.text2, top = 4)
    statusLine(c2, notifOk, "Allowed", "Not allowed yet")
    if (!notifOk) button(c2, "Allow notifications") {
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }
    button(content, "Continue", top = 20) { next() }
}

private fun MainActivity.doneStep() {
    bigIcon()
    text(content, "You're all set", 28f, R.color.text, bold = true)
    text(content, "Unplug the charger and use your phone normally. Your SOT shows up straight away, the projection " +
        "after a few percent of drain, and insights after about half an hour.", 15.5f, R.color.text2, top = 8)
    val c = card().also { (it.layoutParams as LinearLayout.LayoutParams).topMargin = px(20) }
    bullet(c, "Give it a few charges", "Averages and the \"what affects your drain\" tables get better with history.")
    bullet(c, "Nothing to configure", "Charge alerts, export and history length are in Settings when you want them.")
    button(content, "Start tracking", top = 20) { finishOnboarding() }
}
