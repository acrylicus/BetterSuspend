package io.github.acrylicus.bettersuspend.service

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import io.github.acrylicus.bettersuspend.data.Config
import io.github.acrylicus.bettersuspend.data.Ledger
import io.github.acrylicus.bettersuspend.data.Log
import io.github.acrylicus.bettersuspend.data.Session
import io.github.acrylicus.bettersuspend.data.Sessions
import io.github.acrylicus.bettersuspend.data.Store
import io.github.acrylicus.bettersuspend.doze.DozeGate
import io.github.acrylicus.bettersuspend.lid.Lid
import io.github.acrylicus.bettersuspend.root.Out
import io.github.acrylicus.bettersuspend.sleep.Apps
import io.github.acrylicus.bettersuspend.sleep.BatterySaverAction
import io.github.acrylicus.bettersuspend.sleep.BluetoothAction
import io.github.acrylicus.bettersuspend.sleep.Conditions
import io.github.acrylicus.bettersuspend.sleep.Env
import io.github.acrylicus.bettersuspend.sleep.SleepAction
import io.github.acrylicus.bettersuspend.sleep.WifiAction
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The sleep/wake logic, run on one worker thread. The service feeds it screen, idle, power and
 * display events; everything that needs root goes through [gate].
 */
class Engine(private val c: Context, private val report: (String) -> Unit) {
    private val store = Store.of(c)
    private val worker = Executors.newSingleThreadScheduledExecutor()
    private val pm = c.getSystemService(PowerManager::class.java)
    private val bm = c.getSystemService(BatteryManager::class.java)
    private val wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BetterSuspend:sleep")

    private var pending: ScheduledFuture<*>? = null
    private var sleepStart = 0L
    private var sleepUptime = 0L
    private var sleepRealtime = 0L
    private var sleepCharge = 0
    private var sleepLevel = 0
    private var plugged = false
    private var charged = false
    private var forced = false
    private var reforces = 0
    private var lastReforce = 0L
    private var lidClosedAtSleep = false
    private val syncWorker = Executors.newSingleThreadExecutor()
    private var afterWakeSync: Future<*>? = null
    @Volatile private var syncCancel = false

    private fun cfg(): Config = store.config.value
    private fun gate() = DozeGate(cfg())
    private fun sh(cmd: String): Out = gate().sh(cmd)
    private fun env() = Env(c, ::sh)
    private fun lid() = Lid(c, ::sh)
    private fun log(text: String) = Log.add(store, text)

    fun actions(cfg: Config): List<SleepAction> =
        listOf(WifiAction, BluetoothAction, BatterySaverAction) + Apps.all.filter { it.id in cfg.apps }

    fun post(block: () -> Unit) { worker.execute { runCatching(block).onFailure { log("Error: $it") } } }

    fun shutdown() {
        pending?.cancel(false)
        syncCancel = true
        worker.shutdown()
        syncWorker.shutdown()
    }

    // ---------------------------------------------------------------- start / settings
    /** The gate for the current settings, or null (with the reason reported) if Doze must stay off. */
    private fun usableGate(): DozeGate? {
        val cfg = cfg()
        val gate = DozeGate(cfg)
        if (gate.backend == null) { report("No root access yet (waiting for the AYN root service or Shizuku)"); return null }
        val status = gate.status() ?: run { report("Root command failed"); return null }
        if (cfg.fwGuard && status.build != store.build) {
            gate.dozeOff()
            report("Firmware changed to ${status.build}. Open BetterSuspend and switch it on again.")
            return null
        }
        return gate
    }

    fun applySettings() = post {
        if (!cfg().enabled) return@post
        val gate = usableGate() ?: return@post
        val out = gate.enable()
        report(if (out.ok) "" else "Settings not applied, Doze is off: ${out.text}")
        // A process killed mid-sleep left things changed: put them back once awake. (If a sleep is
        // in progress in this process, the screen-on handler does that.)
        if (pm.isInteractive && sleepStart == 0L) {
            gate.unforce()
            restoreAll("after a restart")
        }
    }

    // ---------------------------------------------------------------- screen off
    fun onScreenOff() = post {
        val cfg = cfg()
        if (!cfg.enabled) return@post
        syncCancel = true
        // A sleep still in progress (sent back to sleep after a false wake under the lid) keeps
        // its start, so the night is logged as one session.
        if (sleepStart == 0L) {
            sleepStart = System.currentTimeMillis()
            sleepUptime = SystemClock.uptimeMillis()
            sleepRealtime = SystemClock.elapsedRealtime()
            sleepCharge = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            sleepLevel = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            plugged = bm.isCharging
            charged = false
            reforces = 0
        }
        forced = false
        pending?.cancel(false)
        val lid = lid()
        lidClosedAtSleep = lid.closed() == true
        if (lidClosedAtSleep) onLidClosed(cfg, lid)
        // Hold the device awake through the grace period, so it can't suspend before we act.
        wakeLock.acquire((cfg.graceS + 30) * 1000L)
        pending = worker.schedule({ runCatching { enterSleep() }.onFailure { log("Error: $it") } }, cfg.graceS.toLong(), TimeUnit.SECONDS)
    }

    private fun enterSleep() {
        try {
            if (pm.isInteractive) return
            val cfg = cfg()
            val gate = usableGate() ?: return
            // an after-wake sync must put its apps back before they are paused for this sleep
            runCatching { afterWakeSync?.get(60, TimeUnit.SECONDS) }
            if (cfg.syncBefore && cfg.apps.isNotEmpty()) runSync("before sleep", asleep = true)
            if (pm.isInteractive) return
            if (cfg.sleepActionsOn) {
                val why = Conditions.blocked(cfg, c)
                if (why != null) log("Sleep actions skipped: $why") else runSleepActions(cfg)
            }
            if (cfg.forceDoze) {
                val out = gate.force()
                forced = out.ok
                report(if (out.ok) "" else "Doze not forced, Doze is off: ${out.text}")
                if (out.ok) log("Deep sleep started")
            }
            if (cfg.syncPeriodic && cfg.apps.isNotEmpty()) schedulePeriodic(cfg)
            if (pm.isInteractive) onScreenOn()
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    private fun runSleepActions(cfg: Config) {
        val env = env()
        val done = mutableListOf<String>()
        for (a in actions(cfg)) {
            if (!a.wanted(cfg) && a.id !in cfg.apps) continue
            if (a.id in Ledger.get(store)) continue  // still changed from an earlier sleep
            val before = runCatching { a.sleep(env) }.getOrNull() ?: continue
            Ledger.put(store, a.id, before)
            done += a.asleep
        }
        if (done.isNotEmpty()) log("Asleep: ${done.joinToString()}")
    }

    // ---------------------------------------------------------------- screen on
    fun onScreenOn() = post { screenOn() }

    private fun screenOn() {
        pending?.cancel(false)
        val cfg = cfg()
        if (!cfg.enabled) return
        val lid = lid()
        // A button press or a bump under a closed lid: not a real wake. Back to sleep, keep everything.
        if (cfg.lidFalseWake && sleepStart > 0 && lid.closed() == true && !lid.externalDisplay()) {
            Thread.sleep(300)
            if (lid.closed() == true && !lid.externalDisplay()) {
                log("Woke with the lid closed: back to sleep")
                lid.sleepNow()
                return
            }
        }
        val start = sleepStart
        sleepStart = 0
        forced = false
        cancelPeriodic()
        gate().unforce()
        onLidOpened(lid)
        restoreAll("wake")
        if (start > 0) logSession(start)
        if (cfg.syncAfter && cfg.apps.isNotEmpty()) afterWakeSync = syncWorker.submit {
            runCatching { runSync("after wake", asleep = false) }.onFailure { log("Error: $it") }
        }
    }

    private fun restoreAll(why: String) {
        val env = env()
        val pending = Ledger.get(store)
        if (pending.isEmpty()) return
        val all = actions(cfg()) + Apps.all  // also apps switched off in settings since
        val back = mutableListOf<String>()
        for ((id, before) in pending.entries.reversed()) {
            val a = all.firstOrNull { it.id == id }
            if (a != null) runCatching { a.wake(env, before) }.onSuccess { back += a.label }
            Ledger.remove(store, id)
        }
        if (back.isNotEmpty()) log("Awake: put back ${back.joinToString()}" + if (why == "wake") "" else " ($why)")
    }

    // ---------------------------------------------------------------- idle / power
    fun onPowerConnected() { if (sleepStart > 0) charged = true }

    /**
     * Movement takes Android out of forced deep Doze and it then releases all deferred work.
     * Background jobs only start about 3 s after that, so going straight back keeps them deferred.
     */
    fun onIdleModeChanged() {
        val cfg = cfg()
        if (!forced || pm.isInteractive || pm.isDeviceIdleMode || !cfg.enabled) return
        if (!cfg.reforce || !cfg.forceDoze || !cfg.useDeep) return
        val now = System.currentTimeMillis()
        // Don't fight constant movement: that would wake the Thor over and over.
        if (reforces >= MAX_REFORCES || now - lastReforce < MIN_REFORCE_GAP_MS) return
        reforces++
        lastReforce = now
        wakeLock.acquire(20_000L)
        post {
            try {
                if (!pm.isInteractive) usableGate()?.force()
            } finally {
                if (wakeLock.isHeld) wakeLock.release()
            }
        }
    }

    // ---------------------------------------------------------------- lid & dock
    private fun onLidClosed(cfg: Config, lid: Lid) {
        if (cfg.lidChargeSeparation && "chargesep" !in Ledger.get(store) && lid.chargeSeparation() == true) {
            if (lid.setChargeSeparation(false).ok) {
                Ledger.put(store, "chargesep", "on")
                log("Lid closed: Charging Separation off so the battery charges")
            }
        }
    }

    private fun onLidOpened(lid: Lid) {
        if (Ledger.get(store)["chargesep"] == "on") {
            lid.setChargeSeparation(true)
            Ledger.remove(store, "chargesep")
            log("Lid opened: Charging Separation back on")
        }
    }

    /** Displays or the lid changed while awake: keep the docked power-button watcher in step. */
    fun onDockChanged() = post {
        val cfg = cfg()
        val lid = lid()
        val docked = cfg.enabled && cfg.lidPowerSleep && pm.isInteractive && lid.closed() == true && lid.externalDisplay()
        if (docked) lid.startPowerWatcher() else lid.stopPowerWatcher()
    }

    fun onExternalDisplayRemoved() = post {
        val cfg = cfg()
        if (cfg.enabled && cfg.lidDisplaySleep && pm.isInteractive && lid().closed() == true) {
            log("Monitor disconnected with the lid closed: sleeping")
            lid().sleepNow()
        }
    }

    // ---------------------------------------------------------------- sync
    /**
     * Lets the sync apps run for a few minutes: puts Wi-Fi back if we turned it off, starts the
     * apps, waits, then puts everything back as it was.
     */
    private fun runSync(why: String, asleep: Boolean) {
        val cfg = cfg()
        val env = env()
        val apps = Apps.all.filter { it.id in cfg.apps && it.syncs && it.installed(c) != null }
        if (apps.isEmpty()) return
        val wifiOff = asleep && Ledger.get(store)["wifi"] == "on"
        if (wifiOff) env.sh("svc wifi enable")
        val running = apps.mapNotNull { a -> runCatching { a.syncBegin(env) }.getOrNull()?.let { a to it } }
        log("Sync ($why): ${running.joinToString { it.first.label }.ifEmpty { "nothing answered" }}")
        val start = SystemClock.elapsedRealtime()
        val until = start + cfg.syncMinutes * 60_000L
        syncCancel = false
        while (running.isNotEmpty() && SystemClock.elapsedRealtime() < until && !syncCancel && pm.isInteractive != asleep) {
            Thread.sleep(5_000)
            // a sync app that reports it has nothing left to do ends the window early
            if (SystemClock.elapsedRealtime() - start > 60_000 && running.all { it.first.idle(env) }) {
                log("Sync ($why) finished early"); break
            }
        }
        running.forEach { (a, token) -> runCatching { a.syncEnd(env, token) } }
        if (wifiOff) env.sh("svc wifi disable")
    }

    private fun alarmIntent() = PendingIntent.getBroadcast(
        c, 1, Intent(c, AlarmReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun schedulePeriodic(cfg: Config) {
        val at = SystemClock.elapsedRealtime() + cfg.syncEveryH * 3_600_000L
        c.getSystemService(AlarmManager::class.java)
            .setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, alarmIntent())
    }

    private fun cancelPeriodic() = c.getSystemService(AlarmManager::class.java).cancel(alarmIntent())

    /** The periodic alarm while asleep: leave Doze briefly, sync, go back. */
    fun onPeriodicSync() {
        wakeLock.acquire(cfg().syncMinutes * 60_000L + 60_000L)
        post {
            try {
                if (pm.isInteractive || sleepStart == 0L) return@post
                gate().unforce()
                runSync("while asleep", asleep = true)
                if (!pm.isInteractive) {
                    usableGate()?.force()
                    schedulePeriodic(cfg())
                }
            } finally {
                if (wakeLock.isHeld) wakeLock.release()
            }
        }
    }

    // ---------------------------------------------------------------- stats
    private fun logSession(start: Long) {
        val end = System.currentTimeMillis()
        val hours = (end - start) / 3_600_000.0
        if (hours < 1.0 / 60) return
        val usedMah = (sleepCharge - bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)) / 1000.0
        val realDelta = SystemClock.elapsedRealtime() - sleepRealtime
        val upDelta = SystemClock.uptimeMillis() - sleepUptime
        val deep = if (realDelta > 0) ((realDelta - upDelta) * 100 / realDelta).toInt().coerceIn(0, 100) else null
        val wasCharged = plugged || charged || bm.isCharging || usedMah < 0
        val rate = if (wasCharged || hours < 10.0 / 60 || sleepLevel <= 0 || sleepCharge <= 0) null
        else usedMah / (sleepCharge / 1000.0 * 100 / sleepLevel) * 100 / hours
        Sessions.add(store, Session(start, end, usedMah, rate, deep, wasCharged, reforces))
    }

    companion object {
        private const val MAX_REFORCES = 5
        private const val MIN_REFORCE_GAP_MS = 10_000L
    }
}
