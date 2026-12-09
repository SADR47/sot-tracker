package dev.sottracker

/**
 * An app's estimated share of a cycle's battery drain, in percentage points of battery.
 * [pkg] is null for the "Phone idle" and "Other screen time" buckets.
 */
data class AppShare(val pkg: String?, val label: String, val onPct: Double, val offPct: Double) {
    val total get() = onPct + offPct
}

object Shares {

    /** Idle drain the phone has anyway (radio, sensors, system) before blaming any app. */
    private const val BASE_IDLE_RATE = 0.4

    const val LABEL_IDLE = "Phone idle (system & network)"
    const val LABEL_OTHER_SCREEN = "Lock screen, notifications & system UI"

    /**
     * Estimates how much of the cycle's drain each app caused:
     *  - Screen-on drain is split by how long each app was on screen during that stretch.
     *  - Screen-off drain above a normal idle baseline is split between apps running
     *    in the background then; the baseline (and anything unexplained) goes to "Phone idle".
     */
    fun compute(cy: Cycle, usage: Usage): List<AppShare> {
        val on = HashMap<String, Double>()
        val off = HashMap<String, Double>()
        var otherScreen = 0.0
        var idle = 0.0
        val byFg = usage.intervals.filter { it.foreground }
        val byBg = usage.intervals.filter { !it.foreground }

        fun overlaps(list: List<Interval>, s: Span): Map<String, Long> {
            val m = HashMap<String, Long>()
            for (i in list) {
                val ov = minOf(i.end, s.end) - maxOf(i.start, s.start)
                if (ov > 0) m[i.pkg] = (m[i.pkg] ?: 0L) + ov
            }
            return m
        }

        for (s in cy.spans) {
            val dur = s.durationMs
            if (dur <= 0 || s.drop <= 0) continue
            if (s.screenOn) {
                val ov = overlaps(byFg, s)
                val sum = ov.values.sum()
                val denom = maxOf(dur, sum).toDouble()
                var given = 0.0
                for ((pkg, ms) in ov) {
                    val d = s.drop * ms / denom
                    on[pkg] = (on[pkg] ?: 0.0) + d
                    given += d
                }
                otherScreen += s.drop - given
            } else {
                val base = minOf(s.drop, BASE_IDLE_RATE * dur / Cycle.HOUR)
                val excess = s.drop - base
                idle += base
                val ov = overlaps(byBg, s)
                val sum = ov.values.sum()
                val denom = maxOf(dur, sum).toDouble()
                var given = 0.0
                for ((pkg, ms) in ov) {
                    val d = excess * ms / denom
                    off[pkg] = (off[pkg] ?: 0.0) + d
                    given += d
                }
                idle += excess - given
            }
        }

        // Spans use the finest drop available per interval; rescale so shares add up to the cycle's total.
        val raw = on.values.sum() + off.values.sum() + otherScreen + idle
        val k = if (raw > 0) cy.totalDrop / raw else 0.0
        val out = (on.keys + off.keys).map { pkg ->
            AppShare(pkg, usage.labels[pkg] ?: pkg, (on[pkg] ?: 0.0) * k, (off[pkg] ?: 0.0) * k)
        }.toMutableList()
        if (otherScreen > 0) out += AppShare(null, LABEL_OTHER_SCREEN, otherScreen * k, 0.0)
        if (idle > 0) out += AppShare(null, LABEL_IDLE, 0.0, idle * k)
        return out.sortedByDescending { it.total }
    }
}
