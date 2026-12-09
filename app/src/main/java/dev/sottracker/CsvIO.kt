package dev.sottracker

import android.content.Context
import android.net.Uri

/** Export/import of the raw event history as CSV, for backups and moving between installs. */
object CsvIO {

    private const val HEADER = "ts,type,level,plugged,screen,charge_uah,net,signal,bright"

    /** Writes all events to [uri]. Returns the number of rows, or -1 on failure. */
    fun export(ctx: Context, uri: Uri): Int = try {
        val events = EventStore.get(ctx).since(0)
        ctx.contentResolver.openOutputStream(uri, "wt")!!.bufferedWriter().use { w ->
            w.write(HEADER); w.newLine()
            for (e in events) {
                w.write("${e.ts},${e.type},${e.level},${if (e.plugged) 1 else 0},${if (e.screenOn) 1 else 0}," +
                    "${e.chargeUah},${e.net},${e.signal},${e.bright}")
                w.newLine()
            }
        }
        events.size
    } catch (e: Exception) {
        android.util.Log.w("SotTracker", "CSV failed", e)
        -1
    }

    /** Reads a CSV written by [export] and adds rows that aren't already stored. Returns rows added, or -1. */
    fun import(ctx: Context, uri: Uri): Int = try {
        val store = EventStore.get(ctx)
        val existing = store.since(0).mapTo(HashSet()) { it.ts to it.type }
        val rows = ArrayList<BatteryEvent>()
        ctx.contentResolver.openInputStream(uri)!!.bufferedReader().useLines { lines ->
            val it = lines.iterator()
            if (!it.hasNext() || it.next().trim() != HEADER) throw IllegalArgumentException("not ours")
            for (line in it) {
                if (line.isBlank()) continue
                val f = line.split(',')
                val e = BatteryEvent(
                    ts = f[0].toLong(), type = f[1].toInt(), level = f[2].toFloat(),
                    plugged = f[3] == "1", screenOn = f[4] == "1", chargeUah = f[5].toLong(),
                    net = f[6].toInt(), signal = f[7].toInt(), bright = f[8].toInt(),
                )
                if ((e.ts to e.type) !in existing) rows += e
            }
        }
        store.addAll(rows)
        rows.size
    } catch (e: Exception) {
        android.util.Log.w("SotTracker", "CSV failed", e)
        -1
    }
}
