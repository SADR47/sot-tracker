package dev.sottracker

import kotlin.random.Random

/** Synthetic history for checking the UI without waiting for real cycles. Last element is "now". */
object Demo {
    fun events(): List<BatteryEvent> {
        val rnd = Random(7)
        val out = ArrayList<BatteryEvent>()
        val min = 60_000L
        val now = System.currentTimeMillis()
        var t = now - 6 * 86_400_000L
        var level = 100f

        fun add(type: Int, plugged: Boolean, on: Boolean) {
            // Fake context: Wi-Fi at night, mobile data by day with varying signal and brightness.
            val hour = ((t / 3_600_000L) % 24).toInt()
            val wifi = hour < 8 || hour >= 20
            val net = if (wifi) Net.WIFI else if (rnd.nextInt(3) == 0) Net.CELL_5G else Net.CELL_4G
            val signal = if (wifi) 4 else rnd.nextInt(5)
            val bright = if (on) listOf(20, 45, 80)[rnd.nextInt(3)] else -1
            out += BatteryEvent(t, type, level, plugged, on, 0L, net, signal, bright)
        }

        // Six past cycles + one ongoing.
        for (day in 0..6) {
            level = 100f
            add(EventType.UNPLUG, false, false)
            val idleRate = if (day == 2) 2.2f else 0.5f + rnd.nextFloat() * 0.4f
            val onRate = 9f + rnd.nextFloat() * 6f
            val endAt = if (day == 6) now else t + 15 * 60 * min
            var on = false
            while (t < endAt && level > 8) {
                val len = if (on) (8 + rnd.nextInt(40)) * min else (10 + rnd.nextInt(80)) * min
                val step = minOf(len, endAt - t)
                t += step
                level -= ((if (on) onRate else idleRate) * step / (60 * min)).coerceAtLeast(0f)
                level = level.coerceAtLeast(5f)
                on = !on
                add(if (on) EventType.SCREEN_ON else EventType.SCREEN_OFF, false, on)
            }
            if (day < 6) {
                // Overnight idle then charge.
                t += 7 * 60 * min
                level = (level - if (day == 2) 15f else 4f).coerceAtLeast(3f)
                add(EventType.LEVEL, false, false)
                add(EventType.PLUG, true, false)
                t = if (day == 5) now - 10 * 60 * min else now - (5 - day) * 86_400_000L
            }
        }
        out += BatteryEvent(now, EventType.NOW, level, false, false, 0L, Net.CELL_4G, 1, -1)
        return out
    }

    /** Fake app usage that lines up with a cycle's screen-on/off spans. */
    fun usage(cy: Cycle): Usage {
        val rnd = Random(cy.start)
        val apps = listOf("com.demo.video" to "VideoTube", "com.demo.social" to "Snapgram",
            "com.demo.chat" to "ChatApp", "com.demo.maps" to "MapsNav", "com.demo.music" to "Tunes")
        val intervals = ArrayList<Interval>()
        for (s in cy.spans) {
            if (s.screenOn) {
                val (pkg, _) = apps[rnd.nextInt(3)]
                intervals += Interval(pkg, s.start, s.start + (s.durationMs * 0.85).toLong(), true)
            } else if (rnd.nextInt(3) == 0) {
                val (pkg, _) = apps[3 + rnd.nextInt(2)]
                intervals += Interval(pkg, s.start, s.start + s.durationMs / 2, false)
            }
        }
        val screen = HashMap<String, Long>(); val bg = HashMap<String, Long>()
        for (i in intervals) {
            val m = if (i.foreground) screen else bg
            m[i.pkg] = (m[i.pkg] ?: 0L) + (i.end - i.start)
        }
        val labels = apps.toMap()
        val appTimes = (screen.keys + bg.keys).map { AppTime(it, labels[it] ?: it, screen[it] ?: 0L, bg[it] ?: 0L) }
        return Usage(appTimes, intervals)
    }
}
