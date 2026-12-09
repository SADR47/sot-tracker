package dev.sottracker

import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Process

data class AppTime(
    val pkg: String,
    val label: String,
    /** Time with an activity on screen. */
    val screenMs: Long,
    /** Time running a foreground service (music, navigation, sync, trackers…). */
    val serviceMs: Long,
)

/** One stretch of an app being on screen ([foreground] = true) or running a foreground service. */
data class Interval(val pkg: String, val start: Long, val end: Long, val foreground: Boolean)

class Usage(val apps: List<AppTime>, val intervals: List<Interval>) {
    val labels: Map<String, String> get() = apps.associate { it.pkg to it.label }

    companion object {
        val EMPTY = Usage(emptyList(), emptyList())
    }
}

object AppUsage {

    fun hasAccess(ctx: Context): Boolean {
        val ops = ctx.getSystemService(AppOpsManager::class.java)
        val mode = ops.unsafeCheckOpNoThrow(
            AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName
        )
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun forRange(ctx: Context, start: Long, end: Long): List<AppTime> = load(ctx, start, end).apps

    fun load(ctx: Context, start: Long, end: Long): Usage {
        if (!hasAccess(ctx) || end <= start) return Usage.EMPTY
        val usm = ctx.getSystemService(UsageStatsManager::class.java)
        val events = usm.queryEvents(start, end)

        val intervals = ArrayList<Interval>()
        val openActivity = HashMap<String, Long>()
        val openService = HashMap<String, Long>()
        val seenActivity = HashSet<String>()
        val seenService = HashSet<String>()

        fun add(pkg: String, from: Long, to: Long, fg: Boolean) {
            if (to > from && pkg != ctx.packageName) intervals += Interval(pkg, from, to, fg)
        }

        val ev = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(ev)
            val pkg = ev.packageName ?: continue
            val key = pkg + "/" + (ev.className ?: "")
            when (ev.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> {
                    seenActivity += key
                    openActivity[key] = ev.timeStamp
                }
                UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> {
                    // First event is a pause → it was already open when the range began.
                    val from = openActivity.remove(key) ?: if (key !in seenActivity) start else null
                    seenActivity += key
                    if (from != null) add(pkg, from, ev.timeStamp, true)
                }
                UsageEvents.Event.FOREGROUND_SERVICE_START -> {
                    seenService += key
                    openService[key] = ev.timeStamp
                }
                UsageEvents.Event.FOREGROUND_SERVICE_STOP -> {
                    val from = openService.remove(key) ?: if (key !in seenService) start else null
                    seenService += key
                    if (from != null) add(pkg, from, ev.timeStamp, false)
                }
            }
        }
        for ((key, from) in openActivity) add(key.substringBefore('/'), from, end, true)
        for ((key, from) in openService) add(key.substringBefore('/'), from, end, false)

        val screen = HashMap<String, Long>()
        val service = HashMap<String, Long>()
        for (i in intervals) {
            val m = if (i.foreground) screen else service
            m[i.pkg] = (m[i.pkg] ?: 0L) + (i.end - i.start)
        }
        val pm = ctx.packageManager
        val apps = (screen.keys + service.keys)
            .map { pkg -> AppTime(pkg, labelOf(pm, pkg), screen[pkg] ?: 0L, service[pkg] ?: 0L) }
        return Usage(apps, intervals)
    }

    private fun labelOf(pm: PackageManager, pkg: String): String = try {
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        pkg
    }
}
