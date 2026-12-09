package dev.sottracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class SharesTest {
    private val H = 3_600_000L
    private fun ev(t: Double, type: Int, lvl: Float, plugged: Boolean, on: Boolean, net: Int = -1, sig: Int = -1, br: Int = -1) =
        BatteryEvent((t * H).toLong(), type, lvl, plugged, on, 0L, net, sig, br)

    private val events = listOf(
        ev(0.0, EventType.SERVICE_START, 100f, true, false),
        ev(1.0, EventType.UNPLUG, 100f, false, true, Net.CELL_4G, 4, 80),  // 1h on, high brightness, strong
        ev(2.0, EventType.SCREEN_OFF, 85f, false, false, Net.CELL_4G, 1),  // 4h off, weak
        ev(6.0, EventType.SCREEN_ON, 77f, false, true, Net.WIFI, 4, 20),   // 1h on, low brightness
        ev(7.0, EventType.PLUG, 70f, true, false),
    )

    @Test fun sharesAddUpAndSplitByOverlap() {
        val cy = Analyzer.cycles(events, null).single()
        val usage = Usage(
            listOf(AppTime("a", "A", 2 * H, 0), AppTime("b", "B", 0, 2 * H)),
            listOf(
                Interval("a", 1 * H, 2 * H, true),       // whole first on-span
                Interval("a", 6 * H, (6.5 * H).toLong(), true), // half of the second
                Interval("b", 2 * H, 4 * H, false),     // half the off-span
            ),
        )
        val shares = Shares.compute(cy, usage)
        assertEquals(cy.totalDrop, shares.sumOf { it.total }, 0.01)
        val a = shares.first { it.pkg == "a" }
        assertEquals(15.0 + 3.5, a.onPct, 0.01)              // 15% first span + half of 7%
        val b = shares.first { it.pkg == "b" }
        // off-span: 8% drop, baseline 0.4%/h*4h = 1.6, excess 6.4, B covers half -> 3.2
        assertEquals(3.2, b.offPct, 0.01)
        val idle = shares.first { it.label == Shares.LABEL_IDLE }
        assertEquals(1.6 + 3.2, idle.offPct, 0.01)
    }

    @Test fun contextStatsBuckets() {
        val s = ContextStats.from(events, null)
        assertEquals(1 * H, s.byNet[Net.CELL_4G]!!.onMs)
        assertEquals(4 * H, s.byNet[Net.CELL_4G]!!.offMs)
        assertEquals(8.0 / 4, s.bySignal[0]!!.offRate!!, 0.01)   // weak: 8% over 4h
        assertEquals(15.0, s.byBright[2]!!.onRate!!, 0.01)        // high brightness 15%/h
        assertEquals(7.0, s.byBright[0]!!.onRate!!, 0.01)         // low brightness 7%/h
        assertNotNull(s.byNet[Net.WIFI])
    }
}
