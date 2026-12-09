package dev.sottracker

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import kotlin.math.abs

object BatteryReader {

    /** Reads the battery state right now. Pass the received ACTION_BATTERY_CHANGED intent if you have it. */
    fun snapshot(ctx: Context, type: Int, batteryIntent: Intent? = null): BatteryEvent {
        val i = batteryIntent ?: ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) level * 100f / scale else 0f
        val plugged = (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

        val pm = ctx.getSystemService(PowerManager::class.java)
        val screenOn = when (type) {
            EventType.SCREEN_ON -> true
            EventType.SCREEN_OFF -> false
            else -> pm.isInteractive
        }

        val bm = ctx.getSystemService(BatteryManager::class.java)
        val cc = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val charge = if (cc == Int.MIN_VALUE || cc <= 0) 0L else cc.toLong()

        val c = ContextReader.read(ctx)
        return BatteryEvent(System.currentTimeMillis(), type, pct, plugged, screenOn, charge, c.net, c.signal, c.bright)
    }

    /** Instantaneous battery current in mA (absolute value), or null if the device doesn't report it. */
    fun currentMa(ctx: Context): Int? {
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val raw = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
        if (raw == Int.MIN_VALUE || raw == 0) return null
        // The API says µA, but some OEM kernels report mA. Anything above 20 A is clearly µA.
        val ma = if (abs(raw) > 20_000) raw / 1000 else raw
        return abs(ma)
    }
}
