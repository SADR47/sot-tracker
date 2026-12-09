package dev.sottracker

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Severity { BAD, WARN, INFO, GOOD }

data class Insight(
    val severity: Severity,
    val title: String,
    val body: String,
    /** Package whose battery settings the card's button should open, if any. */
    val actionPkg: String? = null,
    val actionLabel: String? = null,
)

object Insights {

    private const val HOUR = 3_600_000.0

    private fun idleSeverity(rate: Double) = when {
        rate > 1.5 -> Severity.BAD
        rate > 0.8 -> Severity.WARN
        else -> Severity.GOOD
    }

    fun build(
        ctx: Context,
        cy: Cycle,
        apps: List<AppTime>,
        shares: List<AppShare> = emptyList(),
        cycleCtx: ContextStats? = null,
        globalCtx: ContextStats? = null,
    ): List<Insight> {
        val out = ArrayList<Insight>()
        val bgApps = apps.filter { it.serviceMs >= 30 * Cycle.MIN }.sortedByDescending { it.serviceMs }
        val topBg = bgApps.firstOrNull()

        // Idle drain over the whole cycle
        cy.offRate?.let { r ->
            val sev = idleSeverity(r)
            val x = r / 0.5
            out += when (sev) {
                Severity.BAD -> Insight(
                    sev, "High idle drain: ${Fmt.rate(r)}",
                    "About ${String.format("%.0f", x)}× a healthy idle drain (≈0.3–0.8%/h). " +
                        (topBg?.let { "Most likely cause: ${it.label} ran in the background for ${Fmt.dur(it.serviceMs)}. " } ?: "") +
                        "A weak mobile signal also drains a lot while idle.",
                    topBg?.pkg, topBg?.let { "Battery settings for ${it.label}" },
                )
                Severity.WARN -> Insight(
                    sev, "Idle drain a bit high: ${Fmt.rate(r)}",
                    "Healthy is roughly 0.3–0.8%/h with the screen off." +
                        (topBg?.let { " ${it.label} ran in the background for ${Fmt.dur(it.serviceMs)}." } ?: ""),
                    topBg?.pkg, topBg?.let { "Battery settings for ${it.label}" },
                )
                else -> Insight(sev, "Idle drain is healthy: ${Fmt.rate(r)}", "Your phone sleeps well with the screen off.")
            }
        }

        // Overnight (longest screen-off stretch)
        Analyzer.longestIdle(cy)?.let { w ->
            val hours = w.durationMs / HOUR
            val rate = w.drop / hours
            val sev = idleSeverity(rate)
            val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
            val nightApps = AppUsage.forRange(ctx, w.start, w.end)
                .filter { it.serviceMs >= 20 * Cycle.MIN }
                .sortedByDescending { it.serviceMs }
                .take(3)
            val who = if (nightApps.isEmpty()) "No app kept running in the background."
            else "Kept running: " + nightApps.joinToString(", ") { "${it.label} (${Fmt.dur(it.serviceMs)})" } + "."
            out += Insight(
                if (sev == Severity.GOOD) Severity.INFO else sev,
                "Longest idle: lost ${Fmt.pct(w.drop)} in ${Fmt.dur(w.durationMs)}",
                "${fmt.format(Date(w.start))}–${fmt.format(Date(w.end))}, ${Fmt.rate(rate)}. $who",
                if (sev != Severity.GOOD) nightApps.firstOrNull()?.pkg else null,
                if (sev != Severity.GOOD) nightApps.firstOrNull()?.let { "Battery settings for ${it.label}" } else null,
            )
        }

        // Screen-on drain
        cy.onRate?.let { r ->
            out += when {
                r > 18 -> Insight(
                    Severity.WARN, "Heavy screen-on drain: ${Fmt.rate(r)}",
                    "Usual causes: high brightness, gaming or camera, video calls, hotspot, or weak signal."
                )
                r > 12 -> Insight(Severity.INFO, "Screen-on drain is moderate: ${Fmt.rate(r)}",
                    "Typical for mixed use with some video or games.")
                else -> Insight(Severity.GOOD, "Screen-on drain is efficient: ${Fmt.rate(r)}",
                    "Light use and a well-behaved display.")
            }
        }

        // Biggest drain (per-app share), falling back to most-used app
        val top = shares.firstOrNull { it.pkg != null && it.total >= 2 }
        if (top != null) {
            val parts = buildList {
                if (top.onPct >= 0.5) add("${Fmt.pct(top.onPct)} while on screen")
                if (top.offPct >= 0.5) add("${Fmt.pct(top.offPct)} in the background")
            }.joinToString(" and ")
            out += Insight(
                if (top.offPct >= 3) Severity.WARN else Severity.INFO,
                "Biggest drain: ${top.label} ≈ ${Fmt.pct(top.total)}",
                "About ${Fmt.pct(top.total)} of your battery this charge" + (if (parts.isNotEmpty()) ": $parts." else "."),
                if (top.offPct >= 3) top.pkg else null,
                if (top.offPct >= 3) "Battery settings for ${top.label}" else null,
            )
        } else {
            val screenTotal = apps.sumOf { it.screenMs }
            apps.maxByOrNull { it.screenMs }?.takeIf { it.screenMs >= 15 * Cycle.MIN && screenTotal > 0 }?.let { a ->
                val share = a.screenMs * 100 / screenTotal
                out += Insight(Severity.INFO, "Most used: ${a.label}",
                    "${Fmt.dur(a.screenMs)} on screen, $share% of your screen time this charge.")
            }
        }

        if (cycleCtx != null && globalCtx != null) out += contextInsights(cycleCtx, globalCtx)

        if (cy.gaps > 0) {
            out += Insight(
                Severity.WARN, "Tracking was interrupted ${cy.gaps}×",
                "The system stopped the tracker, so some time isn't counted. In App info → Battery, choose Unrestricted.",
                ctx.packageName, "Open SOT Tracker settings",
            )
        }
        return out.sortedBy { it.severity.ordinal }
    }

    /**
     * Signal, network and brightness. Rates come from all recorded history ([all]) so they're stable;
     * time spent in each condition comes from this cycle ([cy]).
     */
    private fun contextInsights(cy: ContextStats, all: ContextStats): List<Insight> {
        val out = ArrayList<Insight>()

        // Weak signal: extra drain vs strong signal, for the time this cycle spent on weak signal.
        val weakAll = all.bySignal[0]
        val strongAll = all.bySignal[2]
        val weakCy = cy.bySignal[0]
        if (weakAll != null && strongAll != null && weakCy != null) {
            var cost = 0.0
            val wOn = weakAll.onRate; val sOn = strongAll.onRate
            val wOff = weakAll.offRate; val sOff = strongAll.offRate
            if (wOn != null && sOn != null && wOn > sOn) cost += (wOn - sOn) * weakCy.onMs / HOUR
            if (wOff != null && sOff != null && wOff > sOff) cost += (wOff - sOff) * weakCy.offMs / HOUR
            if (cost >= 2) {
                out += Insight(
                    if (cost >= 6) Severity.BAD else Severity.WARN,
                    "Weak signal cost you ≈ ${Fmt.pct(cost)}",
                    "You spent ${Fmt.dur(weakCy.totalMs)} on mobile data with 0–1 bars this charge. " +
                        "The modem burns power fighting for signal. Where you have Wi-Fi, use it; " +
                        "if 5G is patchy where you are, setting the network to 4G can help."
                )
            }
        }

        // Mobile data vs Wi-Fi idle drain
        val wifi = all.byNet[Net.WIFI]?.offRate
        val mobile = listOf(Net.CELL_5G, Net.CELL_4G, Net.CELL_OLDER)
            .mapNotNull { n -> all.byNet[n]?.offRate?.let { n to it } }
            .maxByOrNull { it.second }
        if (wifi != null && mobile != null && mobile.second > wifi * 1.5 && mobile.second - wifi >= 0.3) {
            out += Insight(
                Severity.INFO,
                "Idle drain on ${Net.label(mobile.first)}: ${Fmt.rate(mobile.second)} vs ${Fmt.rate(wifi)} on Wi-Fi",
                "Your phone sleeps much better on Wi-Fi. Staying on Wi-Fi at home and work stretches your battery."
            )
        }

        // Brightness
        val low = all.byBright[0]?.onRate
        val high = all.byBright[2]?.onRate
        val highCy = cy.byBright[2]?.onMs ?: 0L
        val onCy = cy.byBright.values.sumOf { it.onMs }
        if (low != null && high != null && high > low + 2 && highCy >= 15 * Cycle.MIN && onCy > 0) {
            out += Insight(
                Severity.INFO,
                "High brightness: ${Fmt.rate(high)} vs ${Fmt.rate(low)} when low",
                "${highCy * 100 / onCy}% of your screen time this charge was above 65% brightness. " +
                    "Auto-brightness, or a notch lower indoors, saves a lot."
            )
        }
        return out
    }
}
