package io.github.acrylicus.bettersuspend.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.os.IBinder
import android.os.PowerManager
import io.github.acrylicus.bettersuspend.R
import io.github.acrylicus.bettersuspend.data.Store
import io.github.acrylicus.bettersuspend.doze.DozeGate
import io.github.acrylicus.bettersuspend.lid.Lid
import io.github.acrylicus.bettersuspend.sleep.KeyMapperStateReceiver
import io.github.acrylicus.bettersuspend.ui.MainActivity
import rikka.shizuku.Shizuku

/** Foreground service: feeds screen, idle, power and display events to the [Engine]. */
class SuspendService : Service() {
    private lateinit var engine: Engine
    private var displays: DisplayManager.DisplayListener? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> engine.onScreenOff()
                Intent.ACTION_SCREEN_ON -> { engine.onScreenOn(); engine.onDockChanged() }
                PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> engine.onIdleModeChanged()
                Intent.ACTION_POWER_CONNECTED -> engine.onPowerConnected()
                Intent.ACTION_POWER_DISCONNECTED -> engine.onPowerDisconnected()
                ACTION_PERIODIC -> engine.onPeriodicSync()
                Intent.ACTION_BATTERY_CHANGED -> engine.onBatteryChanged(
                    intent.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, 100),
                    intent.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
                )
            }
        }
    }

    // Key Mapper may announce its state without addressing this app; a runtime receiver still hears it.
    private val keyMapper = KeyMapperStateReceiver()

    // Shizuku may come up after us at boot; apply the settings as soon as it does.
    private val binderListener = Shizuku.OnBinderReceivedListener { engine.applySettings() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Status", NotificationManager.IMPORTANCE_MIN))
        nm.createNotificationChannel(NotificationChannel(Engine.SUMMARY_CHANNEL, "After each sleep", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, notification("Starting"))
        engine = Engine(this) { report(it) }
        registerReceiver(receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(ACTION_PERIODIC)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }, RECEIVER_NOT_EXPORTED)
        registerReceiver(keyMapper, IntentFilter(KeyMapperStateReceiver.ACTION), RECEIVER_EXPORTED)
        current = engine
        displays = Lid(this) { DozeGate(Store.of(this).config.value).sh(it) }
            .watchDisplays(onDisconnect = { engine.onExternalDisplayRemoved() }, onChange = { engine.onDockChanged() })
        Shizuku.addBinderReceivedListenerSticky(binderListener)
    }

    /** Started again whenever a setting changes, so the new values are applied at once. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        engine.applySettings()
        engine.onDockChanged()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        current = null
        unregisterReceiver(receiver)
        unregisterReceiver(keyMapper)
        displays?.let { l -> getSystemService(DisplayManager::class.java).unregisterDisplayListener(l) }
        Shizuku.removeBinderReceivedListener(binderListener)
        engine.shutdown()
        super.onDestroy()
    }

    private fun report(error: String) {
        Store.of(this).lastError = error
        getSystemService(NotificationManager::class.java).notify(1, notification(error.ifEmpty { "Active" }))
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("BetterSuspend")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "status"
        const val ACTION_PERIODIC = "io.github.acrylicus.bettersuspend.PERIODIC_SYNC"
        @Volatile var running = false
            private set
        /** The running service's engine, for the alarm receiver (same process). */
        @Volatile var current: Engine? = null
            private set

        fun start(c: Context) = c.startForegroundService(Intent(c, SuspendService::class.java))
        fun stop(c: Context) = c.stopService(Intent(c, SuspendService::class.java))
    }
}

/** Starts the service at boot, and again after an update (installing one stops the old process). */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val cfg = Store.of(context).config.value
        val boot = intent.action == Intent.ACTION_BOOT_COMPLETED && cfg.startAtBoot
        val updated = intent.action == Intent.ACTION_MY_PACKAGE_REPLACED
        if (cfg.enabled && (boot || updated)) SuspendService.start(context)
    }
}

/**
 * The periodic-sync alarm. Handed straight to the engine, which takes a wake lock before this
 * returns (the alarm's own wake lock ends here). If the service isn't running it is started; it
 * then picks the sleep up and schedules the next alarm itself.
 */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val engine = SuspendService.current
        when {
            engine == null -> if (Store.of(context).config.value.enabled) runCatching { SuspendService.start(context) }
            intent.action == CHECK_BATTERY -> engine.onBatteryCheck()
            else -> engine.onPeriodicSync()
        }
    }

    companion object {
        const val CHECK_BATTERY = "io.github.acrylicus.bettersuspend.CHECK_BATTERY"
    }
}
