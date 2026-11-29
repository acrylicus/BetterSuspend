package io.github.acrylicus.bettersuspend

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.IBinder
import android.os.PowerManager
import androidx.preference.PreferenceManager
import rikka.shizuku.Shizuku
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** State the app keeps for itself, next to the user's settings. */
object Prefs {
    const val MAX_SESSIONS = 40

    private fun sp(c: Context) = PreferenceManager.getDefaultSharedPreferences(c)

    fun enabled(c: Context) = sp(c).getBoolean("enabled", false) && sp(c).getBoolean("risk_ack", false)
    fun setEnabled(c: Context, v: Boolean) = sp(c).edit().putBoolean("enabled", v).apply()
    fun startAtBoot(c: Context) = sp(c).getBoolean("start_at_boot", true)

    /** The firmware build BetterSuspend was last switched on with. */
    fun build(c: Context) = sp(c).getString("build", "").orEmpty()
    fun setBuild(c: Context, v: String) = sp(c).edit().putString("build", v).apply()

    fun lastError(c: Context) = sp(c).getString("error", "").orEmpty()
    fun setLastError(c: Context, v: String) = sp(c).edit().putString("error", v).apply()

    fun sessions(c: Context): List<String> =
        sp(c).getString("session_log", "").orEmpty().split('\n').filter { it.isNotBlank() }

    fun addSession(c: Context, line: String) {
        val all = (listOf(line) + sessions(c)).take(MAX_SESSIONS)
        sp(c).edit().putString("session_log", all.joinToString("\n")).apply()
    }

    fun clearSessions(c: Context) = sp(c).edit().remove("session_log").apply()
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Prefs.enabled(context) && Prefs.startAtBoot(context)) {
            context.startForegroundService(Intent(context, SuspendService::class.java))
        }
    }
}

/**
 * Applies the settings at start, forces Doze a few seconds after the screen goes off (lid closed
 * or power button) and ends it when the screen comes back on.
 */
class SuspendService : Service() {
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private var pending: ScheduledFuture<*>? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var sleepStart = 0L
    private var sleepCharge = 0
    private var sleepLevel = 0
    private var sleepPlugged = false
    private var chargedThisSleep = false
    private var forcedThisSleep = false
    private var reforces = 0
    private var lastReforce = 0L

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> onScreenOff()
                Intent.ACTION_SCREEN_ON -> onScreenOn()
                PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> onIdleModeChanged()
                // a charger plugged in while asleep makes the session's drain meaningless
                Intent.ACTION_POWER_CONNECTED -> if (sleepStart > 0) chargedThisSleep = true
            }
        }
    }

    // Shizuku may come up after us at boot; apply the settings as soon as it does.
    private val binderListener = Shizuku.OnBinderReceivedListener { worker.execute { applySettings() } }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Status", NotificationManager.IMPORTANCE_MIN))
        startForeground(1, notification("Starting"))
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BetterSuspend:force")
        registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
        })
        Shizuku.addBinderReceivedListenerSticky(binderListener)
    }

    /** Started again whenever a setting changes, so the new values are applied at once. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        worker.execute { applySettings() }
        return START_STICKY
    }

    override fun onDestroy() {
        unregisterReceiver(receiver)
        Shizuku.removeBinderReceivedListener(binderListener)
        pending?.cancel(false)
        worker.shutdown()
        super.onDestroy()
    }

    /** The gate for the current settings, or null (with the reason reported) if Doze must stay off. */
    private fun usableGate(): Gate? {
        val cfg = Config.load(this)
        val gate = Gate(cfg)
        if (gate.backend == null) {
            report("No root access yet (waiting for the AYN root service or Shizuku)")
            return null
        }
        val status = gate.status()
        if (status == null) {
            report("Root command failed")
            return null
        }
        if (cfg.fwGuard && status.build != Prefs.build(this)) {
            gate.dozeOff()
            report("Firmware changed to ${status.build}. Open BetterSuspend and switch it on again.")
            return null
        }
        return gate
    }

    private fun applySettings() {
        if (!Prefs.enabled(this)) return
        val gate = usableGate() ?: return
        val out = gate.enable()
        report(if (out.ok) "" else "Settings not applied, Doze is off: ${out.text}")
        // We may have been restarted while the device was force-idled with the screen on.
        if (getSystemService(PowerManager::class.java).isInteractive) gate.unforce()
    }

    private fun onScreenOff() {
        if (!Prefs.enabled(this)) return
        val cfg = Config.load(this)
        val bm = getSystemService(BatteryManager::class.java)
        sleepStart = System.currentTimeMillis()
        sleepCharge = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        sleepLevel = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        sleepPlugged = bm.isCharging
        chargedThisSleep = false
        forcedThisSleep = false
        reforces = 0
        pending?.cancel(false)
        if (!cfg.forceDoze) return
        // The device can suspend before the delay runs out; hold it awake until Doze is forced.
        wakeLock?.acquire((cfg.delayS + 20) * 1000L)
        pending = worker.schedule({ forceDoze() }, cfg.delayS.toLong(), TimeUnit.SECONDS)
    }

    private fun forceDoze() {
        val pm = getSystemService(PowerManager::class.java)
        try {
            if (pm.isInteractive) return
            val gate = usableGate() ?: return
            val out = gate.force()
            forcedThisSleep = out.ok
            report(if (out.ok) "" else "Doze not forced, Doze is off: ${out.text}")
            // The screen may have come back on while this ran; its unforce came first.
            if (pm.isInteractive) gate.unforce()
        } finally {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
    }

    /**
     * Movement takes Android out of forced deep Doze and it then releases all deferred work.
     * Background jobs only start about 3 s after that, so going straight back keeps them deferred.
     */
    private fun onIdleModeChanged() {
        val pm = getSystemService(PowerManager::class.java)
        if (!forcedThisSleep || pm.isInteractive || pm.isDeviceIdleMode || !Prefs.enabled(this)) return
        val cfg = Config.load(this)
        if (!cfg.reforce || !cfg.forceDoze || !cfg.useDeep) return
        val now = System.currentTimeMillis()
        // Don't fight constant movement: that would wake the Thor over and over.
        if (reforces >= MAX_REFORCES || now - lastReforce < MIN_REFORCE_GAP_MS) return
        reforces++
        lastReforce = now
        wakeLock?.acquire(20_000L)
        worker.execute { forceDoze() }
    }

    private fun onScreenOn() {
        pending?.cancel(false)
        val start = sleepStart
        val count = reforces
        sleepStart = 0
        forcedThisSleep = false
        worker.execute {
            val gate = Gate(Config.load(this))
            if (gate.backend != null) gate.unforce()
            if (start > 0 && Prefs.enabled(this)) logSession(start, count)
        }
    }

    private fun logSession(start: Long, reforceCount: Int) {
        val bm = getSystemService(BatteryManager::class.java)
        val end = System.currentTimeMillis()
        val hours = (end - start) / 3_600_000.0
        if (hours < 1.0 / 60) return
        val usedMah = (sleepCharge - bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)) / 1000.0
        val fmt = SimpleDateFormat("d MMM HH:mm", Locale.getDefault())
        val duration = if (hours >= 1) String.format(Locale.US, "%.1f h", hours)
        else String.format(Locale.US, "%.0f min", hours * 60)
        val drain = when {
            sleepPlugged || bm.isCharging -> "on charger"
            chargedThisSleep || usedMah < 0 -> "charged during sleep"
            // Too short for the battery gauge to say anything about a rate.
            hours < MIN_RATE_HOURS || sleepLevel <= 0 || sleepCharge <= 0 ->
                String.format(Locale.US, "%.0f mAh", usedMah)
            else -> {
                // Full capacity estimated from the charge counter and level at screen-off.
                val fullMah = sleepCharge / 1000.0 * 100 / sleepLevel
                String.format(Locale.US, "%.0f mAh, %.2f %%/h", usedMah, usedMah / fullMah * 100 / hours)
            }
        }
        val moved = if (reforceCount > 0) ", re-forced $reforceCount×" else ""
        Prefs.addSession(this, "${fmt.format(Date(start))} → ${fmt.format(Date(end))} ($duration): $drain$moved")
    }

    private fun report(error: String) {
        Prefs.setLastError(this, error)
        getSystemService(NotificationManager::class.java)
            .notify(1, notification(error.ifEmpty { "Active" }))
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("BetterSuspend")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "status"
        private const val MAX_REFORCES = 5
        private const val MIN_REFORCE_GAP_MS = 10_000L
        private const val MIN_RATE_HOURS = 10.0 / 60
    }
}
