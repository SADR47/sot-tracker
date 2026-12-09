package dev.sottracker

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity() {

    internal enum class Tab { NOW, HISTORY, SETTINGS }

    internal class Data(
        val now: BatteryEvent,
        val current: Cycle?,
        val history: List<Cycle>,
        /** The cycle the Now screen describes: the current one, or the last one while charging. */
        val focus: Cycle?,
        val focusApps: List<AppTime>,
        val focusShares: List<AppShare>,
        val insights: List<Insight>,
        val currentMa: Int?,
        val events: List<BatteryEvent>,
        val globalCtx: ContextStats,
    )

    internal lateinit var scroll: ScrollView
    internal lateinit var content: LinearLayout
    internal lateinit var nav: LinearLayout
    internal var tab = Tab.NOW
    internal var detail: Cycle? = null
    internal var data: Data? = null
    /** Non-null while the first-run onboarding is showing: the current step. */
    internal var onboardingStep: Int? = null
    /** Debug-only: launch with `--ez demo true` to render synthetic data instead of the real history. */
    internal var demo = false

    internal val io = Executors.newSingleThreadExecutor()
    internal val main = Handler(Looper.getMainLooper())
    internal val autoRefresh = object : Runnable {
        override fun run() {
            if (detail == null) load()
            main.postDelayed(this, 60_000)
        }
    }

    internal val dp get() = resources.displayMetrics.density
    internal fun px(v: Int) = (v * dp).toInt()
    internal fun col(id: Int) = getColor(id)

    // ---- Lifecycle ---------------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(col(R.color.bg))
        }
        scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = true }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(8), px(16), px(24))
        }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(col(R.color.surface))
        }
        root.addView(nav, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.setOnApplyWindowInsetsListener { _, insets ->
            val s = insets.getInsets(WindowInsets.Type.systemBars())
            scroll.setPadding(s.left, s.top, s.right, 0)
            nav.setPadding(s.left, 0, s.right, s.bottom)
            insets
        }
        setContentView(root)
        applyBarAppearance()
        demo = BuildConfig.DEBUG && intent.getBooleanExtra("demo", false)

        if (!demo && !Prefs(this).onboarded) {
            onboardingStep = 0
        } else {
            TrackerService.start(this)
        }
        renderNav()
        render()
    }

    // ---- Back navigation (predictive back on Android 13+) ------------------------------------

    private val backCallback = OnBackInvokedCallback { goBack() }
    private var backRegistered = false

    private fun goBack() {
        when {
            onboardingStep?.let { it > 0 } == true -> { onboardingStep = onboardingStep!! - 1; render() }
            detail != null -> { detail = null; render() }
            tab != Tab.NOW -> { tab = Tab.NOW; renderNav(); scroll.scrollTo(0, 0); render() }
        }
    }

    /** Only intercept back when there's somewhere to go inside the app, so the system animation works at the root. */
    internal fun updateBackHandling() {
        val inside = (onboardingStep ?: 0) > 0 || detail != null || tab != Tab.NOW
        if (inside && !backRegistered) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback)
            backRegistered = true
        } else if (!inside && backRegistered) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback)
            backRegistered = false
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            REQ_EXPORT -> io.execute {
                val n = CsvIO.export(this, uri)
                main.post { toast(if (n >= 0) "Exported $n records" else "Export failed") }
            }
            REQ_IMPORT -> io.execute {
                val n = CsvIO.import(this, uri)
                main.post {
                    toast(if (n >= 0) "Imported $n records" else "Import failed: not a SOT Tracker CSV")
                    load()
                }
            }
        }
    }

    internal fun toast(s: String) = android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show()

    override fun onResume() {
        super.onResume()
        main.post(autoRefresh)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(autoRefresh)
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    internal fun applyBarAppearance() {
        val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val c = window.insetsController ?: return
        val mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        c.setSystemBarsAppearance(if (night) 0 else mask, mask)
    }

    // ---- Data --------------------------------------------------------------------------------

    internal fun load() {
        io.execute {
            val fake = if (demo) Demo.events() else null
            val now = fake?.last() ?: BatteryReader.snapshot(this, EventType.NOW)
            val events = fake?.dropLast(1)
                ?: EventStore.get(this).since(System.currentTimeMillis() - Prefs(this).keepDays * 86_400_000L)
            val cycles = Analyzer.cycles(events, now).filter { it.ongoing || it.durationMs >= 15 * Cycle.MIN }
            val current = cycles.lastOrNull()?.takeIf { it.ongoing }
            val history = cycles.filter { !it.ongoing }
            val focus = current ?: history.lastOrNull()
            val globalCtx = ContextStats.from(events, now)
            var usage = Usage.EMPTY
            var shares = emptyList<AppShare>()
            var insights = emptyList<Insight>()
            if (focus != null) {
                val end = if (focus.ongoing) now.ts else focus.end
                usage = if (demo) Demo.usage(focus) else AppUsage.load(this, focus.start, end)
                shares = Shares.compute(focus, usage)
                val cycleCtx = ContextStats.from(events, now, focus.start, end)
                insights = Insights.build(this, focus, usage.apps, shares, cycleCtx, globalCtx)
            }
            val d = Data(now, current, history, focus, usage.apps, shares, insights,
                BatteryReader.currentMa(this), events, globalCtx)
            main.post {
                if (isDestroyed) return@post
                data = d
                if (detail == null) render()
            }
        }
    }

    internal fun render() {
        val step = onboardingStep
        nav.visibility = if (step != null) View.GONE else View.VISIBLE
        updateBackHandling()
        if (step != null) {
            content.removeAllViews()
            renderOnboarding(step)
            scroll.post { scroll.scrollTo(0, 0) }
            return
        }
        if (tab == Tab.SETTINGS && detail == null) {
            val y = scroll.scrollY
            content.removeAllViews()
            renderSettings()
            scroll.post { scroll.scrollTo(0, y) }
            return
        }
        val d = data
        if (d == null) {
            if (content.childCount == 0) {
                header("SOT Tracker", "Loading…", R.color.text2)
            }
            return
        }
        val y = scroll.scrollY
        content.removeAllViews()
        val dc = detail
        when {
            dc != null -> renderDetail(dc)
            tab == Tab.NOW -> renderNow(d)
            else -> renderHistory(d)
        }
        scroll.post { scroll.scrollTo(0, if (dc != null) 0 else y) }
    }

    /** Called by onboarding when the user finishes it. */
    internal fun finishOnboarding() {
        Prefs(this).onboarded = true
        onboardingStep = null
        TrackerService.start(this)
        tab = Tab.NOW
        renderNav()
        render()
        load()
    }

    // ---- Now ---------------------------------------------------------------------------------

    internal fun renderNow(d: Data) {
        val cy = d.current
        val level = d.now.level.toInt()
        header("SOT Tracker", if (d.now.plugged) "Charging · $level%" else "On battery · $level%",
            if (d.now.plugged) R.color.accent else R.color.text2)

        setupCard()

        // Ring
        val ring = RingGaugeView(this)
        if (cy != null) {
            ring.level = d.now.level; ring.startLevel = cy.startLevel
            ring.onDrop = cy.onDrop; ring.offDrop = cy.offDrop
            ring.top = "$level% left"
            ring.big = Fmt.dur(cy.onMs)
            ring.sub = "screen-on time"
        } else {
            ring.level = d.now.level; ring.startLevel = d.now.level; ring.charging = true
            ring.top = if (d.now.plugged) "Charging" else "On battery"
            ring.big = "$level%"
            ring.sub = d.history.lastOrNull()?.let { "last charge: ${Fmt.dur(it.onMs)} SOT" } ?: "unplug to start"
        }
        ring.contentDescription = "${ring.top}. ${ring.big} ${ring.sub}."
        content.addView(ring, lp(top = 8))
        legend()

        // Projection
        val solid = d.history.filter { it.totalDrop >= 20 && it.projectedSotMs != null }
        val avg = if (solid.isNotEmpty()) solid.map { it.projectedSotMs!! }.average().toLong() else null
        val proj = cy?.projectedSotMs
        card().also { c ->
            if (cy == null) {
                text(c, if (d.history.isEmpty()) "Unplug and use your phone normally" else "A new cycle starts when you unplug",
                    17f, R.color.text, bold = true)
                text(c, avg?.let { "Your average: ${Fmt.dur(it)} SOT per full charge." }
                    ?: "Your SOT and projection build up as you go.", 14f, R.color.text2, top = 4)
            } else if (proj == null) {
                text(c, "Projection coming up", 17f, R.color.text, bold = true)
                text(c, "Appears after ~3% of drain. ${cy.startLevel.toInt()}% → $level% so far.", 14f, R.color.text2, top = 4)
            } else {
                text(c, "PROJECTED SOT PER FULL CHARGE", 11.5f, R.color.text2, bold = true)
                text(c, Fmt.dur(proj), 30f, R.color.text, bold = true, top = 2)
                if (avg != null) {
                    val diff = proj - avg
                    val up = diff >= 0
                    text(c, (if (up) "▲ " else "▼ ") + Fmt.dur(kotlin.math.abs(diff)) +
                        (if (up) " above" else " below") + " your average (${Fmt.dur(avg)})",
                        14f, if (up) R.color.good else R.color.warn, top = 2)
                } else {
                    text(c, "Same usage pattern from 100% to 0%.", 14f, R.color.text2, top = 2)
                }
            }
        }

        // Tiles
        val f = d.focus
        if (f != null) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            content.addView(row, lp(top = 0))
            tile(row, "Screen on", f.onRate?.let { Fmt.rate(it) } ?: "–", Fmt.dur(f.onMs),
                f.onRate?.let { if (it > 18) R.color.warn else R.color.good })
            tile(row, "Idle", f.offRate?.let { Fmt.rate(it) } ?: "–", Fmt.dur(f.offMs),
                f.offRate?.let { sevColor(idle(it)) })
            tile(row, "Draw now", d.currentMa?.let { "$it mA" } ?: "–",
                if (d.now.plugged) "charging" else "from battery", null, last = true)

            // Curve
            card().also { c ->
                text(c, if (cy != null) "THIS CHARGE" else "LAST CHARGE", 11.5f, R.color.text2, bold = true)
                text(c, "${f.startLevel.toInt()}% → ${f.endLevel.toInt()}% over ${Fmt.dur(f.durationMs)}" +
                    if (f.partial) " (since tracking started)" else "", 14f, R.color.text, top = 2)
                val chart = CurveChartView(this).apply {
                    cycle = f; endTs = if (f.ongoing) d.now.ts else f.end
                    contentDescription = curveDescription(f)
                }
                c.addView(chart, lp(top = 10))
                text(c, "Shaded = screen on", 12f, R.color.text2, top = 4)
            }

            insights(d.insights)
            apps(d.focusApps, d.focusShares)
        }
        contextSection(d.globalCtx)
    }

    // ---- History -----------------------------------------------------------------------------

    internal fun renderHistory(d: Data) {
        header("History", "${d.history.size} charge cycles", R.color.text2)
        if (d.history.isEmpty()) {
            card().also { c ->
                text(c, "No completed cycles yet", 17f, R.color.text, bold = true)
                text(c, "A cycle completes when you plug in after using the phone on battery.", 14f, R.color.text2, top = 4)
            }
            return
        }
        val solid = d.history.filter { it.totalDrop >= 10 && it.projectedSotMs != null }
        if (solid.isNotEmpty()) {
            val avg = solid.filter { it.totalDrop >= 20 }.ifEmpty { solid }.map { it.projectedSotMs!! }.average().toLong()
            val best = solid.maxBy { it.projectedSotMs!! }
            card().also { c ->
                text(c, "AVERAGE PROJECTED SOT", 11.5f, R.color.text2, bold = true)
                text(c, Fmt.dur(avg), 30f, R.color.text, bold = true, top = 2)
                text(c, "Best: ${Fmt.dur(best.projectedSotMs!!)} on ${dayFmt.format(Date(best.start))} · dashed line = average",
                    14f, R.color.text2, top = 2)
                val chart = BarChartView(this).apply {
                    average = avg
                    bars = solid.takeLast(14).map { shortDay.format(Date(it.start)) to it.projectedSotMs!! }
                    contentDescription = "Projected SOT per charge: " +
                        bars.joinToString(", ") { "${it.first}: ${Fmt.dur(it.second)}" } + ". Average ${Fmt.dur(avg)}."
                }
                c.addView(chart, lp(top = 12))
            }
        }
        sectionTitle("Cycles")
        for (cy in d.history.asReversed()) {
            val c = card()
            c.setOnClickListener { detail = cy; render() }
            c.isClickable = true
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            c.addView(row)
            val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            text(left, dayFmt.format(Date(cy.start)) + " · " + Fmt.dur(cy.durationMs), 15f, R.color.text, bold = true)
            text(left, "${cy.startLevel.toInt()}% → ${cy.endLevel.toInt()}% · SOT ${Fmt.dur(cy.onMs)}" +
                (cy.offRate?.let { " · idle ${Fmt.rate(it)}" } ?: ""), 13f, R.color.text2, top = 2)
            val right = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.END }
            row.addView(right)
            text(right, cy.projectedSotMs?.let { Fmt.dur(it) } ?: "–", 17f, R.color.text, bold = true)
            text(right, "projected", 12f, R.color.text2)
        }
    }

    // ---- Cycle detail ------------------------------------------------------------------------

    internal fun renderDetail(cy: Cycle) {
        val back = text(content, "←  History", 15f, R.color.accent, bold = true, top = 8)
        back.setPadding(0, px(8), 0, px(8))
        back.setOnClickListener { detail = null; render() }
        header(dayFmt.format(Date(cy.start)), "${timeFmt.format(Date(cy.start))} – ${timeFmt.format(Date(cy.end))} · " +
            Fmt.dur(cy.durationMs), R.color.text2)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        content.addView(row, lp())
        tile(row, "SOT", Fmt.dur(cy.onMs), "${cy.startLevel.toInt()}% → ${cy.endLevel.toInt()}%", null)
        tile(row, "Projected", cy.projectedSotMs?.let { Fmt.dur(it) } ?: "–", "per full charge", null)
        tile(row, "Idle", cy.offRate?.let { Fmt.rate(it) } ?: "–", Fmt.dur(cy.offMs),
            cy.offRate?.let { sevColor(idle(it)) }, last = true)

        card().also { c ->
            text(c, "BATTERY CURVE", 11.5f, R.color.text2, bold = true)
            c.addView(CurveChartView(this).apply {
                cycle = cy; endTs = cy.end; contentDescription = curveDescription(cy)
            }, lp(top = 10))
            text(c, "Shaded = screen on", 12f, R.color.text2, top = 4)
        }

        val holder = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(holder)
        val d = data
        io.execute {
            val usage = if (demo) Demo.usage(cy) else AppUsage.load(this, cy.start, cy.end)
            val shares = Shares.compute(cy, usage)
            val ins = if (d != null) {
                Insights.build(this, cy, usage.apps, shares, ContextStats.from(d.events, null, cy.start, cy.end), d.globalCtx)
            } else {
                Insights.build(this, cy, usage.apps, shares)
            }
            main.post {
                if (detail !== cy || isDestroyed) return@post
                val saved = content
                content = holder
                insights(ins)
                apps(usage.apps, shares)
                content = saved
            }
        }
    }

    // ---- Shared sections ---------------------------------------------------------------------

    internal fun insights(list: List<Insight>) {
        if (list.isEmpty()) return
        sectionTitle("Insights")
        for (i in list) {
            val c = card()
            val color = sevColor(i.severity)
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            c.addView(head)
            head.addView(View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(col(color)) }
            }, LinearLayout.LayoutParams(px(10), px(10)).apply { marginEnd = px(10) })
            val t = TextView(this).apply {
                text = i.title; textSize = 16f; setTextColor(col(R.color.text)); setTypeface(typeface, Typeface.BOLD)
            }
            head.addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            text(c, i.body, 14f, R.color.text2, top = 6)
            if (i.actionPkg != null && i.actionLabel != null) {
                val btn = text(c, i.actionLabel + "  →", 14f, R.color.accent, bold = true, top = 10)
                btn.setOnClickListener { openAppSettings(i.actionPkg) }
            }
        }
    }

    internal fun apps(apps: List<AppTime>, shares: List<AppShare>) {
        if ((!AppUsage.hasAccess(this) && !demo) || apps.isEmpty()) return
        val bg = apps.filter { it.serviceMs >= 5 * Cycle.MIN }.sortedByDescending { it.serviceMs }.take(6)

        val shown = shares.filter { it.pkg != null && it.total >= 0.3 }.take(8)
        if (shown.isNotEmpty()) {
            sectionTitle("Battery use by app")
            val c = card()
            text(c, "Estimated share of the battery used this charge. Blue = on screen, purple = in the background.",
                13f, R.color.text2)
            val byPkg = apps.associateBy { it.pkg }
            val system = shares.filter { it.pkg == null }
            val max = (shown + system).maxOf { it.total }
            for (s in shown + system) {
                val a = s.pkg?.let { byPkg[it] }
                val sub = when {
                    a != null -> listOfNotNull(
                        a.screenMs.takeIf { it >= Cycle.MIN }?.let { "${Fmt.dur(it)} on screen" },
                        a.serviceMs.takeIf { it >= Cycle.MIN }?.let { "${Fmt.dur(it)} background" },
                    ).joinToString(" · ")
                    s.label == Shares.LABEL_IDLE -> "Baseline standby drain plus anything no app explains"
                    else -> "Screen on with no app in front"
                }
                shareRow(c, s, max, sub)
            }
        }
        if (bg.isNotEmpty()) {
            sectionTitle("Running in the background")
            val c = card()
            text(c, "Music, navigation, sync, fitness, VPN… Long times here plus high idle drain point to the culprit.",
                13f, R.color.text2)
            val max = bg.first().serviceMs
            bg.forEach { barRow(c, it.label, it.serviceMs, max, R.color.screen_off) }
        }
    }

    internal fun contextSection(s: ContextStats) {
        sectionTitle("What affects your drain")
        val hasData = (s.byNet.values + s.byBright.values).any { it.onRate != null || it.offRate != null }
        if (!hasData) {
            card().also { c ->
                text(c, "Collecting data", 16f, R.color.text, bold = true)
                text(c, "Drain by connection, signal strength and brightness appears after a few hours on battery. " +
                    "Based on all your history, not just this charge.", 14f, R.color.text2, top = 4)
            }
            return
        }
        fun table(title: String, rows: List<Pair<String, Bucket>>, screenOnly: Boolean) {
            val shown = rows.filter { (_, b) -> b.onRate != null || (!screenOnly && b.offRate != null) }
            if (shown.isEmpty()) return
            val c = card()
            text(c, title.uppercase(), 11.5f, R.color.text2, bold = true)
            for ((label, b) in shown) {
                val parts = listOfNotNull(
                    b.onRate?.let { (if (screenOnly) "" else "on ") + Fmt.rate(it) },
                    if (screenOnly) null else b.offRate?.let { "idle " + Fmt.rate(it) },
                )
                stat(c, label, parts.joinToString(" · "), Fmt.dur(if (screenOnly) b.onMs else b.totalMs))
            }
        }
        table("Connection", s.byNet.entries.sortedBy { it.key }.map { Net.label(it.key) to it.value }, false)
        table("Mobile signal (on mobile data)",
            s.bySignal.entries.sortedByDescending { it.key }.map { ContextReader.signalLabel(it.key) to it.value }, false)
        table("Brightness (screen on)",
            s.byBright.entries.sortedBy { it.key }.map { ContextReader.brightLabel(it.key) to it.value }, true)
        text(content, "Based on all recorded history. \"on\" = screen-on drain, \"idle\" = screen-off drain.",
            12.5f, R.color.text2).also { (it.layoutParams as LinearLayout.LayoutParams).bottomMargin = px(12) }
    }

    internal fun stat(parent: LinearLayout, label: String, value: String, sub: String) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        parent.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(10) })
        val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        text(left, label, 14.5f, R.color.text)
        text(left, sub, 12f, R.color.text2)
        row.addView(TextView(this).apply {
            text = value; textSize = 14.5f; setTextColor(col(R.color.text))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
        })
    }

    internal fun shareRow(parent: LinearLayout, s: AppShare, max: Double, sub: String) {
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        parent.addView(head, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(12) })
        head.addView(TextView(this).apply {
            text = s.label; textSize = 14.5f; setTextColor(col(if (s.pkg == null) R.color.text2 else R.color.text)); maxLines = 1
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(this).apply {
            text = Fmt.pct(s.total); textSize = 14.5f; setTextColor(col(R.color.text))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
        })
        val track = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { cornerRadius = 3 * dp; setColor(col(R.color.surface2)) }
            clipToOutline = true
        }
        parent.addView(track, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(6)).apply { topMargin = px(5) })
        val on = (s.onPct / max).toFloat().coerceIn(0f, 1f)
        val off = (s.offPct / max).toFloat().coerceIn(0f, 1f - on)
        if (on > 0) track.addView(View(this).apply { setBackgroundColor(col(R.color.screen_on)) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, on))
        if (off > 0) track.addView(View(this).apply { setBackgroundColor(col(R.color.screen_off)) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, off))
        track.addView(View(this), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, (1f - on - off).coerceAtLeast(0.0001f)))
        if (sub.isNotEmpty()) text(parent, sub, 12f, R.color.text2, top = 4)
    }

    internal fun setupCard() {
        val pm = getSystemService(PowerManager::class.java)
        val batteryOk = pm.isIgnoringBatteryOptimizations(packageName)
        val usageOk = AppUsage.hasAccess(this)
        if (batteryOk && usageOk) return
        val c = card()
        text(c, "Finish setup", 16f, R.color.text, bold = true)
        if (!batteryOk) {
            text(c, "Let the tracker run in the background, or OxygenOS may stop it.", 14f, R.color.text2, top = 4)
            text(c, "Allow background running  →", 14f, R.color.accent, bold = true, top = 6).setOnClickListener {
                startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
            }
        }
        if (!usageOk) {
            text(c, "Grant usage access to see which apps drain the battery. Greyed out? App info → ⋮ → Allow restricted settings.",
                14f, R.color.text2, top = 8)
            text(c, "Grant usage access  →", 14f, R.color.accent, bold = true, top = 6).setOnClickListener {
                startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            }
        }
    }

    // ---- Nav ---------------------------------------------------------------------------------

    internal fun renderNav() {
        nav.removeAllViews()
        for (t in Tab.values()) {
            val sel = t == tab
            val label = when (t) { Tab.NOW -> "Now"; Tab.HISTORY -> "History"; Tab.SETTINGS -> "Settings" }
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
                setPadding(0, px(10), 0, px(10))
                minimumHeight = px(56)
                isSelected = sel
                contentDescription = "$label tab" + if (sel) ", selected" else ""
                setOnClickListener { tab = t; detail = null; renderNav(); scroll.scrollTo(0, 0); render() }
            }
            item.addView(View(this).apply {
                background = GradientDrawable().apply {
                    cornerRadius = 2 * dp; setColor(col(if (sel) R.color.accent else android.R.color.transparent))
                }
            }, LinearLayout.LayoutParams(px(28), px(3)).apply { bottomMargin = px(6) })
            item.addView(TextView(this).apply {
                text = label
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                gravity = Gravity.CENTER
                textSize = 14f
                setTextColor(col(if (sel) R.color.text else R.color.text2))
                if (sel) setTypeface(typeface, Typeface.BOLD)
            })
            nav.addView(item, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    // ---- View helpers ------------------------------------------------------------------------

    internal val dayFmt = SimpleDateFormat("EEE d MMM", Locale.getDefault())
    internal val shortDay = SimpleDateFormat("d/M", Locale.getDefault())
    internal val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())

    internal fun curveDescription(c: Cycle) =
        "Battery curve: ${c.startLevel.toInt()}% to ${c.endLevel.toInt()}% over ${Fmt.dur(c.durationMs)}, " +
            "${Fmt.dur(c.onMs)} with the screen on. Touch and drag to see the level at a point in time."

    internal fun idle(rate: Double) = when {
        rate > 1.5 -> Severity.BAD
        rate > 0.8 -> Severity.WARN
        else -> Severity.GOOD
    }

    internal fun sevColor(s: Severity) = when (s) {
        Severity.BAD -> R.color.bad
        Severity.WARN -> R.color.warn
        Severity.GOOD -> R.color.good
        Severity.INFO -> R.color.screen_on
    }

    internal fun openAppSettings(pkg: String) {
        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")))
    }

    internal fun lp(top: Int = 0, bottom: Int = 12) =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(top); bottomMargin = px(bottom)
        }

    internal fun header(title: String, subtitle: String, subColor: Int) {
        text(content, title, 26f, R.color.text, bold = true, top = 12)
        text(content, subtitle, 14f, subColor, top = 2).also {
            (it.layoutParams as LinearLayout.LayoutParams).bottomMargin = px(14)
        }
    }

    internal fun sectionTitle(s: String) {
        text(content, s, 18f, R.color.text, bold = true, top = 10).also {
            (it.layoutParams as LinearLayout.LayoutParams).bottomMargin = px(10)
        }
    }

    internal fun legend() {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        for ((label, color) in listOf("Remaining" to R.color.accent, "Screen on" to R.color.screen_on, "Screen off" to R.color.screen_off)) {
            row.addView(View(this).apply {
                background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(col(color)) }
            }, LinearLayout.LayoutParams(px(9), px(9)).apply { marginEnd = px(6) })
            row.addView(TextView(this).apply { text = label; textSize = 12.5f; setTextColor(col(R.color.text2)) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginEnd = px(14) })
        }
        content.addView(row, lp(top = 4, bottom = 16))
    }

    internal fun card(): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(16), px(16), px(16))
            background = GradientDrawable().apply { cornerRadius = 20 * dp; setColor(col(R.color.surface)) }
        }
        content.addView(c, lp())
        return c
    }

    internal fun tile(row: LinearLayout, label: String, value: String, sub: String, dot: Int?, last: Boolean = false) {
        val t = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), px(12), px(12), px(12))
            background = GradientDrawable().apply { cornerRadius = 18 * dp; setColor(col(R.color.surface)) }
        }
        row.addView(t, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            if (!last) marginEnd = px(10)
            bottomMargin = px(12)
        })
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        t.addView(head)
        if (dot != null) head.addView(View(this).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(col(dot)) }
        }, LinearLayout.LayoutParams(px(8), px(8)).apply { marginEnd = px(6) })
        head.addView(TextView(this).apply { text = label; textSize = 12.5f; setTextColor(col(R.color.text2)) })
        text(t, value, 18f, R.color.text, bold = true, top = 6)
        text(t, sub, 12f, R.color.text2, top = 2)
    }

    internal fun barRow(parent: LinearLayout, label: String, ms: Long, max: Long, color: Int) {
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        parent.addView(head, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = px(10) })
        head.addView(TextView(this).apply {
            text = label; textSize = 14f; setTextColor(col(R.color.text)); maxLines = 1
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(TextView(this).apply {
            text = Fmt.dur(ms); textSize = 14f; setTextColor(col(R.color.text)); setTypeface(typeface, Typeface.BOLD)
        })
        val track = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply { cornerRadius = 3 * dp; setColor(col(R.color.surface2)) }
        }
        parent.addView(track, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, px(6)).apply { topMargin = px(5) })
        val frac = (ms.toFloat() / max).coerceIn(0.02f, 1f)
        track.addView(View(this).apply {
            background = GradientDrawable().apply { cornerRadius = 3 * dp; setColor(col(color)) }
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, frac))
        track.addView(View(this), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f - frac))
    }

    internal fun text(parent: LinearLayout, s: String, size: Float, color: Int, bold: Boolean = false, top: Int = 0): TextView {
        val t = TextView(this).apply {
            text = s
            textSize = size
            setTextColor(col(color))
            if (bold) setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            setLineSpacing(0f, 1.15f)
        }
        parent.addView(t, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(top)
        })
        return t
    }

    /** A filled pill button (accent) or an outlined one; at least 48dp tall for touch. */
    internal fun button(parent: LinearLayout, label: String, filled: Boolean = true, top: Int = 12, onClick: () -> Unit): TextView {
        val b = TextView(this).apply {
            text = label
            textSize = 15f
            gravity = Gravity.CENTER
            minHeight = px(48)
            setPadding(px(20), px(12), px(20), px(12))
            setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL))
            setTextColor(col(if (filled) R.color.on_accent else R.color.accent))
            background = GradientDrawable().apply {
                cornerRadius = 24 * dp
                if (filled) setColor(col(R.color.accent)) else {
                    setColor(android.graphics.Color.TRANSPARENT); setStroke(px(1), col(R.color.line))
                }
            }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        parent.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(top)
        })
        return b
    }

    companion object {
        internal const val REQ_EXPORT = 10
        internal const val REQ_IMPORT = 11
    }
}
