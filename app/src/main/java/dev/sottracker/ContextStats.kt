package dev.sottracker

/** Drain accumulated under one condition (e.g. "4G", "weak signal", "high brightness"). */
class Bucket {
    var onMs = 0L
    var offMs = 0L
    internal var onLvl = 0.0
    internal var offLvl = 0.0
    internal var onCc = 0.0
    internal var offCc = 0.0
    internal var useCc = false

    val onDrop get() = if (useCc) onCc else onLvl
    val offDrop get() = if (useCc) offCc else offLvl
    val totalMs get() = onMs + offMs

    /** %/h with the screen on; needs at least 20 minutes of data. */
    val onRate: Double? get() = if (onMs >= 20 * Cycle.MIN) onDrop / (onMs / Cycle.HOUR) else null
    /** %/h with the screen off; needs at least 45 minutes of data. */
    val offRate: Double? get() = if (offMs >= 45 * Cycle.MIN) offDrop / (offMs / Cycle.HOUR) else null
}

/** How drain varies with connection type, mobile signal and brightness. Keys are display labels. */
class ContextStats {
    val byNet = LinkedHashMap<Int, Bucket>()
    /** Mobile-data time only, keyed by [ContextReader.signalBucket]. */
    val bySignal = LinkedHashMap<Int, Bucket>()
    /** Screen-on time only, keyed by [ContextReader.brightBucket]. */
    val byBright = LinkedHashMap<Int, Bucket>()

    val isEmpty get() = byNet.isEmpty() && byBright.isEmpty()

    companion object {
        /**
         * Credits each on-battery interval between consecutive readings to the conditions at its start.
         * Only intervals inside [from, to] count.
         */
        fun from(events: List<BatteryEvent>, now: BatteryEvent?, from: Long = 0, to: Long = Long.MAX_VALUE): ContextStats {
            val all = if (now != null) events + now else events
            val s = ContextStats()
            var ccTotal = 0.0
            var lvlTotal = 0.0
            var ccOk = true
            for (i in 1 until all.size) {
                val p = all[i - 1]
                val e = all[i]
                // The stretch ending at a plug-in was still on battery, so only the start matters.
                if (p.plugged || e.type == EventType.SERVICE_START) continue
                if (p.ts < from || e.ts > to) continue
                val dt = (e.ts - p.ts).coerceAtLeast(0)
                val lvl = (p.level - e.level).toDouble().coerceAtLeast(0.0)
                val cc = Analyzer.ccDrop(p, e)
                if (cc == null) ccOk = false
                ccTotal += cc ?: 0.0
                lvlTotal += lvl

                fun add(b: Bucket) {
                    if (p.screenOn) { b.onMs += dt; b.onLvl += lvl; b.onCc += cc ?: 0.0 }
                    else { b.offMs += dt; b.offLvl += lvl; b.offCc += cc ?: 0.0 }
                }
                if (p.net >= 0) add(s.byNet.getOrPut(p.net) { Bucket() })
                val sig = ContextReader.signalBucket(p.signal)
                if (Net.isMobile(p.net) && sig >= 0) add(s.bySignal.getOrPut(sig) { Bucket() })
                val br = ContextReader.brightBucket(p.bright)
                if (p.screenOn && br >= 0) add(s.byBright.getOrPut(br) { Bucket() })
            }
            val useCc = ccOk && (lvlTotal < 5 || ccTotal in (0.6 * lvlTotal)..(1.4 * lvlTotal))
            (s.byNet.values + s.bySignal.values + s.byBright.values).forEach { it.useCc = useCc }
            return s
        }
    }
}
