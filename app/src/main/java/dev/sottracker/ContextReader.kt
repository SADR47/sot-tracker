package dev.sottracker

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.telephony.CellInfo
import android.telephony.CellSignalStrengthGsm
import android.telephony.CellSignalStrengthLte
import android.telephony.CellSignalStrengthNr
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager

object Net {
    const val NONE = 0
    const val WIFI = 1
    const val CELL_4G = 2
    const val CELL_5G = 3
    const val CELL_OLDER = 4
    const val OTHER = 5

    fun isMobile(n: Int) = n == CELL_4G || n == CELL_5G || n == CELL_OLDER

    fun label(n: Int) = when (n) {
        WIFI -> "Wi-Fi"
        CELL_5G -> "5G"
        CELL_4G -> "4G"
        CELL_OLDER -> "3G / 2G"
        NONE -> "No connection"
        OTHER -> "Other"
        else -> "Unknown"
    }
}

data class DeviceContext(val net: Int, val signal: Int, val bright: Int)

/** Reads connection type, mobile signal level and screen brightness. No extra permissions beyond network state. */
object ContextReader {

    fun read(ctx: Context): DeviceContext {
        val tm = telephony(ctx)
        val ss = try { tm?.signalStrength } catch (e: Exception) { null }
        val cells = ss?.cellSignalStrengths ?: emptyList()
        val signal = ss?.level ?: -1

        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = try { cm.getNetworkCapabilities(cm.activeNetwork) } catch (e: Exception) { null }
        val net = when {
            caps == null -> Net.NONE
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Net.WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> when {
                cells.any { it is CellSignalStrengthNr && it.dbm != CellInfo.UNAVAILABLE } -> Net.CELL_5G
                cells.any { it is CellSignalStrengthLte } -> Net.CELL_4G
                cells.any { it is CellSignalStrengthGsm } || cells.isNotEmpty() -> Net.CELL_OLDER
                else -> Net.CELL_4G
            }
            else -> Net.OTHER
        }
        return DeviceContext(net, signal, brightness(ctx))
    }

    private fun telephony(ctx: Context): TelephonyManager? {
        val base = ctx.getSystemService(TelephonyManager::class.java) ?: return null
        val sub = SubscriptionManager.getDefaultDataSubscriptionId()
        return if (sub != SubscriptionManager.INVALID_SUBSCRIPTION_ID) base.createForSubscriptionId(sub) else base
    }

    /** Brightness as a share of the panel's range, 0..100. OEMs use very different raw ranges. */
    fun brightness(ctx: Context): Int {
        val raw = try {
            Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
        } catch (e: Exception) {
            return -1
        }
        // Android's own config says 255 on most phones, but many OEMs use far larger ranges
        // (OnePlus 12: 10239). Combine the largest value seen so far, the common panel ranges,
        // and known devices.
        val prefs = Prefs(ctx)
        val seen = maxOf(raw, prefs.brightMaxSeen)
        if (raw > prefs.brightMaxSeen) prefs.brightMaxSeen = raw
        val ceil = RANGES.firstOrNull { it >= seen } ?: seen
        val max = maxOf(ceil, KNOWN_MAX.entries.firstOrNull { Build.DEVICE.startsWith(it.key) }?.value ?: 0)
        return (raw * 100 / max).coerceIn(0, 100)
    }

    private val RANGES = listOf(255, 1023, 2047, 4095, 8191, 10239, 16383)

    /** Build.DEVICE prefix → brightness setting maximum, for phones where it can't be inferred. */
    private val KNOWN_MAX = mapOf(
        "OP595" to 10239, // OnePlus 12
    )

    fun brightBucket(b: Int) = when {
        b < 0 -> -1
        b < 30 -> 0
        b < 65 -> 1
        else -> 2
    }

    fun brightLabel(bucket: Int) = when (bucket) {
        0 -> "Low (under 30%)"
        1 -> "Medium (30–65%)"
        else -> "High (over 65%)"
    }

    fun signalBucket(s: Int) = when {
        s < 0 -> -1
        s <= 1 -> 0
        s == 2 -> 1
        else -> 2
    }

    fun signalLabel(bucket: Int) = when (bucket) {
        0 -> "Weak (0–1 bars)"
        1 -> "Fair (2 bars)"
        else -> "Strong (3–4 bars)"
    }
}
