package dev.sottracker

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

object EventType {
    const val SCREEN_ON = 0
    const val SCREEN_OFF = 1
    const val PLUG = 2
    const val UNPLUG = 3
    const val LEVEL = 4
    /** Service (re)started: the interval before this event is unknown. */
    const val SERVICE_START = 5
    /** Synthetic "right now" reading, never stored. */
    const val NOW = 6
    /** Network, signal or brightness changed. */
    const val CONTEXT = 7
}

data class BatteryEvent(
    val ts: Long,
    val type: Int,
    /** Battery percentage, 0..100. */
    val level: Float,
    val plugged: Boolean,
    val screenOn: Boolean,
    /** Remaining charge in µAh from the fuel gauge, or 0 if unavailable. */
    val chargeUah: Long,
    /** Active connection, one of [Net], or -1 if not recorded. */
    val net: Int = -1,
    /** Mobile signal level 0 (none) to 4 (great), or -1. */
    val signal: Int = -1,
    /** Screen brightness 0..100 (share of the panel's range), or -1. */
    val bright: Int = -1,
)

class EventStore private constructor(ctx: Context) :
    SQLiteOpenHelper(ctx, "events.db", null, 2) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE events(ts INTEGER NOT NULL, type INTEGER NOT NULL, level REAL NOT NULL, " +
                "plugged INTEGER NOT NULL, screen INTEGER NOT NULL, charge INTEGER NOT NULL, " +
                "net INTEGER NOT NULL DEFAULT -1, signal INTEGER NOT NULL DEFAULT -1, bright INTEGER NOT NULL DEFAULT -1)"
        )
        db.execSQL("CREATE INDEX idx_events_ts ON events(ts)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE events ADD COLUMN net INTEGER NOT NULL DEFAULT -1")
            db.execSQL("ALTER TABLE events ADD COLUMN signal INTEGER NOT NULL DEFAULT -1")
            db.execSQL("ALTER TABLE events ADD COLUMN bright INTEGER NOT NULL DEFAULT -1")
        }
    }

    fun add(e: BatteryEvent) {
        val v = ContentValues().apply {
            put("ts", e.ts)
            put("type", e.type)
            put("level", e.level)
            put("plugged", if (e.plugged) 1 else 0)
            put("screen", if (e.screenOn) 1 else 0)
            put("charge", e.chargeUah)
            put("net", e.net)
            put("signal", e.signal)
            put("bright", e.bright)
        }
        writableDatabase.insert("events", null, v)
    }

    fun since(ts: Long): List<BatteryEvent> {
        val out = ArrayList<BatteryEvent>()
        readableDatabase.rawQuery(
            "SELECT ts, type, level, plugged, screen, charge, net, signal, bright FROM events WHERE ts >= ? ORDER BY ts, rowid",
            arrayOf(ts.toString())
        ).use { c ->
            while (c.moveToNext()) {
                out += BatteryEvent(
                    ts = c.getLong(0),
                    type = c.getInt(1),
                    level = c.getFloat(2),
                    plugged = c.getInt(3) != 0,
                    screenOn = c.getInt(4) != 0,
                    chargeUah = c.getLong(5),
                    net = c.getInt(6),
                    signal = c.getInt(7),
                    bright = c.getInt(8),
                )
            }
        }
        return out
    }

    /** Inserts many events in one transaction. */
    fun addAll(list: List<BatteryEvent>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            list.forEach { add(it) }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun clear() {
        writableDatabase.delete("events", null, null)
    }

    fun prune(before: Long) {
        writableDatabase.delete("events", "ts < ?", arrayOf(before.toString()))
    }

    companion object {
        @Volatile private var instance: EventStore? = null
        fun get(ctx: Context): EventStore =
            instance ?: synchronized(this) {
                instance ?: EventStore(ctx.applicationContext).also { instance = it }
            }
    }
}
