package dev.sottracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalyzerTest {
    private val H = 3_600_000L
    private fun ev(t: Double, type: Int, lvl: Float, plugged: Boolean, on: Boolean) =
        BatteryEvent((t * H).toLong(), type, lvl, plugged, on, 0L)

    @Test fun splitsScreenOnAndOffDrain() {
        val events = listOf(
            ev(0.0, EventType.SERVICE_START, 100f, true, false),
            ev(1.0, EventType.UNPLUG, 100f, false, false),   // cycle starts
            ev(9.0, EventType.SCREEN_ON, 96f, false, true),  // 8h idle, 4%
            ev(11.0, EventType.SCREEN_OFF, 76f, false, false), // 2h on, 20%
            ev(12.0, EventType.PLUG, 75f, true, false),      // 1h idle, 1%
        )
        val cycles = Analyzer.cycles(events, null)
        assertEquals(1, cycles.size)
        val c = cycles[0]
        assertTrue(!c.partial)
        assertEquals(2 * H, c.onMs)
        assertEquals(9 * H, c.offMs)
        assertEquals(20.0, c.onDrop, 0.01)
        assertEquals(5.0, c.offDrop, 0.01)
        assertEquals(10.0, c.onRate!!, 0.01)
        assertEquals(5.0 / 9, c.offRate!!, 0.01)
        assertEquals(8 * H, c.projectedSotMs) // 2h for 25% -> 8h per 100%
    }

    @Test fun serviceRestartAfterChargeStartsNewCycle() {
        val events = listOf(
            ev(0.0, EventType.SERVICE_START, 80f, false, true),
            ev(1.0, EventType.SCREEN_OFF, 70f, false, false),
            ev(5.0, EventType.SERVICE_START, 95f, false, false), // charged while app was dead
            ev(6.0, EventType.LEVEL, 94f, false, false),
        )
        val now = ev(7.0, EventType.NOW, 93f, false, false)
        val cycles = Analyzer.cycles(events, now)
        assertEquals(2, cycles.size)
        assertTrue(cycles[1].ongoing)
        assertEquals(2 * H, cycles[1].offMs)
    }
}
