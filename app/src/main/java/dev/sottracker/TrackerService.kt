package dev.sottracker

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.telephony.SignalStrength
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager

/**
 * Listens for screen on/off and battery changes and records them. Screen on/off broadcasts
 * can only be received by a running component, so this runs as a (very light) foreground service.
 */
class TrackerService : Service() {

    private lateinit var store: EventStore
    private var lastLevel = -1f
    private var lastPlugged: Boolean? = null
    private var lastEvent: BatteryEvent? = null

    private val handler = Handler(Looper.getMainLooper())
    private val contextCheck = Runnable { checkContext() }
    private var telephonyCallback: TelephonyCallback? = null
    private var telephony: TelephonyManager? = null
    private val netCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = scheduleContextCheck()
        override fun onLost(network: Network) = scheduleContextCheck()
    }
    private val brightnessObserver = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) = scheduleContextCheck()
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> record(EventType.SCREEN_ON)
                Intent.ACTION_SCREEN_OFF -> record(EventType.SCREEN_OFF)
                Intent.ACTION_BATTERY_CHANGED -> onBattery(intent)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        store = EventStore.get(this)
        createChannel()
        val n = buildNotification("Starting…", null)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
        store.prune(System.currentTimeMillis() - Prefs(this).keepDays * 86_400_000L)
        record(EventType.SERVICE_START)

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        registerContextListeners()
    }

    // Context (network / signal / brightness): coalesce bursts of callbacks, record only real changes.

    private fun registerContextListeners() {
        try {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(netCallback)
        } catch (e: Exception) { /* not fatal */ }
        try {
            contentResolver.registerContentObserver(
                Settings.System.getUriFor(Settings.System.SCREEN_BRIGHTNESS), false, brightnessObserver
            )
        } catch (e: Exception) { /* not fatal */ }
        try {
            val tm = getSystemService(TelephonyManager::class.java)
            val cb = object : TelephonyCallback(), TelephonyCallback.SignalStrengthsListener {
                override fun onSignalStrengthsChanged(signalStrength: SignalStrength) = scheduleContextCheck()
            }
            tm.registerTelephonyCallback(mainExecutor, cb)
            telephony = tm
            telephonyCallback = cb
        } catch (e: Exception) { /* not fatal */ }
    }

    private fun scheduleContextCheck() {
        // Don't reset a pending check: signal callbacks can arrive every few seconds.
        if (!handler.hasCallbacks(contextCheck)) handler.postDelayed(contextCheck, 5_000)
    }

    private fun checkContext() {
        val last = lastEvent ?: return
        val c = ContextReader.read(this)
        val changed = c.net != last.net ||
            ContextReader.signalBucket(c.signal) != ContextReader.signalBucket(last.signal) ||
            (last.screenOn && ContextReader.brightBucket(c.bright) != ContextReader.brightBucket(last.bright))
        if (changed && lastPlugged == false) record(EventType.CONTEXT)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        unregisterReceiver(receiver)
        handler.removeCallbacks(contextCheck)
        try { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(netCallback) } catch (e: Exception) {}
        contentResolver.unregisterContentObserver(brightnessObserver)
        telephonyCallback?.let { telephony?.unregisterTelephonyCallback(it) }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun onBattery(intent: Intent) {
        val plugged = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val pct = if (level >= 0 && scale > 0) level * 100f / scale else return
        when {
            plugged != lastPlugged -> record(if (plugged) EventType.PLUG else EventType.UNPLUG, intent)
            pct != lastLevel -> record(EventType.LEVEL, intent)
        }
        checkChargeAlert(plugged, pct)
    }

    private var alerted = false

    private fun checkChargeAlert(plugged: Boolean, pct: Float) {
        val target = Prefs(this).chargeAlert
        if (!plugged || target == 0 || pct < target - 1) {
            // Re-arm once unplugged or clearly below the target (e.g. the user raised it).
            if (!plugged || pct < target - 1) alerted = false
            return
        }
        if (alerted || pct < target) return
        alerted = true
        val n = Notification.Builder(this, ALERT_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Charged to ${pct.toInt()}%")
            .setContentText("Unplug now to reduce battery wear.")
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build()
        getSystemService(NotificationManager::class.java).notify(ALERT_ID, n)
    }

    private fun record(type: Int, batteryIntent: Intent? = null) {
        val e = BatteryReader.snapshot(this, type, batteryIntent)
        store.add(e)
        lastLevel = e.level
        lastPlugged = e.plugged
        lastEvent = e
        if (type != EventType.CONTEXT) updateNotification()
    }

    private fun updateNotification() {
        val now = BatteryReader.snapshot(this, EventType.NOW)
        val events = store.since(System.currentTimeMillis() - 7 * 86_400_000L)
        val c = Analyzer.cycles(events, now).lastOrNull()
        val title: String
        var text: String? = null
        if (now.plugged || c == null || !c.ongoing) {
            title = "Charging · ${now.level.toInt()}%"
        } else {
            title = "SOT ${Fmt.dur(c.onMs)} · ${Fmt.pct(c.totalDrop)} used"
            text = c.projectedSotMs?.let { "On track for ~${Fmt.dur(it)} SOT per full charge" }
        }
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(title, text))
    }

    private fun createChannel() {
        val ch = NotificationChannel(CHANNEL, "Tracking status", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Shows current screen-on time while tracking"
            setShowBadge(false)
        }
        val alerts = NotificationChannel(ALERT_CHANNEL, "Charge alerts", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "When charging reaches the level set in Settings"
        }
        getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(ch, alerts))
    }

    private fun buildNotification(title: String, text: String?): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .apply { if (text != null) setContentText(text) }
            .setContentIntent(pi)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .build()
    }

    companion object {
        private const val CHANNEL = "tracking"
        private const val NOTIF_ID = 1
        private const val ALERT_CHANNEL = "alerts"
        private const val ALERT_ID = 2

        fun start(ctx: Context) {
            ctx.startForegroundService(Intent(ctx, TrackerService::class.java))
        }
    }
}
