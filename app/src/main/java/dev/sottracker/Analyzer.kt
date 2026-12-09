package dev.sottracker

/** A stretch of time with the screen continuously on or off, and the % drained during it. */
class Span(val start: Long, var end: Long, val screenOn: Boolean, var drop: Double) {
    val durationMs get() = end - start
}

/**
 * One discharge cycle: from unplugging the charger to plugging it back in
 * (or to "now" if the phone is still on battery).
 */
class Cycle(val start: Long, val startLevel: Float, val partial: Boolean) {
    /** (timestamp, level %) readings for the battery curve. */
    val points = ArrayList<Pair<Long, Float>>()
    val spans = ArrayList<Span>()
    var end = start
    var endLevel = startLevel
    var onMs = 0L
    var offMs = 0L
    var gaps = 0
    var ongoing = false

    // Drain attributed to screen on/off, measured two ways: from the percentage (1% steps)
    // and from the fuel gauge's charge counter (finer). Pick whichever is trustworthy.
    internal var onLvl = 0.0
    internal var offLvl = 0.0
    internal var onCc = 0.0
    internal var offCc = 0.0
    internal var ccOk = true

    private val lvlTotal get() = onLvl + offLvl
    private val ccTotal get() = onCc + offCc
    private val useCc: Boolean
        get() = ccOk && (lvlTotal < 5 || ccTotal in (0.6 * lvlTotal)..(1.4 * lvlTotal))

    val onDrop get() = if (useCc) onCc else onLvl
    val offDrop get() = if (useCc) offCc else offLvl
    val totalDrop get() = onDrop + offDrop
    val durationMs get() = end - start

    /** % per hour with the screen on, if there's enough data. */
    val onRate: Double? get() = if (onMs >= 10 * MIN) onDrop / (onMs / HOUR) else null
    /** % per hour with the screen off (idle drain), if there's enough data. */
    val offRate: Double? get() = if (offMs >= 30 * MIN) offDrop / (offMs / HOUR) else null

    /** SOT you'd get from 100% to 0% with the same usage pattern as this cycle. */
    val projectedSotMs: Long? get() = if (totalDrop >= 3) (onMs * 100 / totalDrop).toLong() else null

    companion object {
        const val MIN = 60_000L
        const val HOUR = 3_600_000.0
    }
}

object Analyzer {

    fun cycles(events: List<BatteryEvent>, now: BatteryEvent?): List<Cycle> {
        val all = if (now != null) events + now else events
        val out = ArrayList<Cycle>()
        var cur: Cycle? = null
        var prev: BatteryEvent? = null

        for (e in all) {
            val p = prev
            val c = cur

            // A restart after the phone was charged while we weren't running: close the old cycle.
            if (c != null && p != null && e.type == EventType.SERVICE_START && e.level > p.level + 2) {
                out += c
                cur = null
            } else if (c != null && p != null && !p.plugged) {
                if (e.type == EventType.SERVICE_START) {
                    c.gaps++ // we weren't running in between: don't guess
                } else {
                    val dt = (e.ts - p.ts).coerceAtLeast(0)
                    val lvl = (p.level - e.level).toDouble().coerceAtLeast(0.0)
                    val cc = ccDrop(p, e)
                    if (cc == null) c.ccOk = false
                    if (p.screenOn) {
                        c.onMs += dt; c.onLvl += lvl; c.onCc += cc ?: 0.0
                    } else {
                        c.offMs += dt; c.offLvl += lvl; c.offCc += cc ?: 0.0
                    }
                    val last = c.spans.lastOrNull()
                    if (last != null && last.screenOn == p.screenOn && last.end == p.ts) {
                        last.end = e.ts
                        last.drop += cc ?: lvl
                    } else {
                        c.spans += Span(p.ts, e.ts, p.screenOn, cc ?: lvl)
                    }
                }
                c.end = e.ts
                c.endLevel = e.level
                c.points += e.ts to e.level
            }

            if (e.plugged) {
                cur?.let { out += it }
                cur = null
            } else if (cur == null) {
                val fromUnplug = p != null && p.plugged && e.type != EventType.SERVICE_START
                cur = Cycle(e.ts, e.level, partial = !fromUnplug).also { it.points += e.ts to e.level }
            }
            prev = e
        }
        cur?.let {
            it.ongoing = now != null
            out += it
        }
        return out
    }

    /**
     * Longest screen-off stretch (e.g. overnight), treating brief screen checks under 2 minutes
     * as part of it. Returns null if nothing lasted at least [minMs].
     */
    fun longestIdle(c: Cycle, minMs: Long = 3 * 3_600_000L): Span? {
        var best: Span? = null
        var cur: Span? = null
        for (s in c.spans) {
            val absorbable = s.screenOn && s.durationMs < 2 * Cycle.MIN
            if (!s.screenOn || (absorbable && cur != null)) {
                val w = cur
                if (w == null) cur = Span(s.start, s.end, false, s.drop)
                else { w.end = s.end; w.drop += s.drop }
            } else {
                cur = null
            }
            val w = cur
            if (w != null && (best == null || w.durationMs > best.durationMs)) {
                best = Span(w.start, w.end, false, w.drop)
            }
        }
        return best?.takeIf { it.durationMs >= minMs }
    }

    /** Percentage drained between two readings, from the charge counter. Null if unusable. */
    internal fun ccDrop(a: BatteryEvent, b: BatteryEvent): Double? {
        if (a.chargeUah <= 0 || b.chargeUah <= 0 || b.level <= 0f) return null
        val full = b.chargeUah * 100.0 / b.level
        val d = (a.chargeUah - b.chargeUah) * 100.0 / full
        if (d < -1.0 || d > 50.0) return null
        return d.coerceAtLeast(0.0)
    }
}

object Fmt {
    fun dur(ms: Long): String {
        val totalMin = ms / 60_000
        val h = totalMin / 60
        val m = totalMin % 60
        return if (h > 0) "${h}h ${m}m" else "${m}m"
    }

    fun pct(v: Double): String = if (v < 10) String.format("%.1f%%", v) else String.format("%.0f%%", v)
    fun rate(v: Double): String = String.format("%.1f%%/h", v)
}
