package io.github.acrylicus.bettersuspend.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import io.github.acrylicus.bettersuspend.BuildConfig
import io.github.acrylicus.bettersuspend.R
import io.github.acrylicus.bettersuspend.data.AwakeSessions
import io.github.acrylicus.bettersuspend.data.Config
import io.github.acrylicus.bettersuspend.data.Ledger
import io.github.acrylicus.bettersuspend.data.Log
import io.github.acrylicus.bettersuspend.data.Session
import io.github.acrylicus.bettersuspend.data.Sessions
import io.github.acrylicus.bettersuspend.data.Store
import io.github.acrylicus.bettersuspend.doze.DozeGate
import io.github.acrylicus.bettersuspend.lid.Lid
import io.github.acrylicus.bettersuspend.root.Out
import io.github.acrylicus.bettersuspend.sleep.AdbWifiAction
import io.github.acrylicus.bettersuspend.sleep.AlarmWakes
import io.github.acrylicus.bettersuspend.sleep.GmsAction
import io.github.acrylicus.bettersuspend.sleep.ScanAction
import io.github.acrylicus.bettersuspend.sleep.AllowAction
import io.github.acrylicus.bettersuspend.sleep.AppCloser
import io.github.acrylicus.bettersuspend.sleep.Wakeups
import io.github.acrylicus.bettersuspend.sleep.Apps
import io.github.acrylicus.bettersuspend.sleep.BatterySaverAction
import io.github.acrylicus.bettersuspend.sleep.BluetoothAction
import io.github.acrylicus.bettersuspend.sleep.Conditions
import io.github.acrylicus.bettersuspend.sleep.Env
import io.github.acrylicus.bettersuspend.sleep.SleepAction
import io.github.acrylicus.bettersuspend.sleep.WifiAction
import io.github.acrylicus.bettersuspend.sleep.CleanGuardAction
import io.github.acrylicus.bettersuspend.sleep.ExitReasons
import io.github.acrylicus.bettersuspend.sleep.InstalledApps
import io.github.acrylicus.bettersuspend.sleep.KeptAwake
import io.github.acrylicus.bettersuspend.sleep.OnScreen
import io.github.acrylicus.bettersuspend.sleep.settle
import io.github.acrylicus.bettersuspend.ui.MainActivity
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
    private val syncWorker = Executors.newSingleThreadExecutor()
    private val pm = c.getSystemService(PowerManager::class.java)
    private val bm = c.getSystemService(BatteryManager::class.java)

    // Separate wake locks, so one use can't release another's hold early.
    private fun lock(tag: String) = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BetterSuspend:$tag").apply { setReferenceCounted(false) }
    private val graceLock = lock("grace")
    private val reforceLock = lock("reforce")
    private val periodicLock = lock("periodic")
    private val syncLock = lock("sync")
    private val powerLock = lock("power")
    private val batteryLock = lock("battery")

    private var pending: ScheduledFuture<*>? = null
    private var restoreRetry: ScheduledFuture<*>? = null
    private var restoreTries = 0
    private var needUnforce = false
    private var rootRetries = 0
    private var applied = false        // settings applied at least once in this process
    private var watcherOn = false
    private var watcherChecked = false

    private var sleepStart = 0L
    private var sleepUptime = 0L
    private var sleepRealtime = 0L
    private var sleepCharge = 0
    private var sleepLevel = 0
    private var plugged = false        // plugged in when this stretch of the sleep began
    private var forced = false
    private var continuing = false     // a screen-off that follows a false wake under the lid
    private var reforces = 0
    private val sessionActions = mutableListOf<String>()  // what this sleep switched off, for Stats
    private var wakeBefore: Wakeups.Snapshot? = null       // kernel wake-up counts at sleep start
    private var alarmsBefore: Map<String, Int>? = null     // per-app alarm wake-ups at sleep start
    private var onScreen: List<String> = emptyList()       // apps on the screens when the sleep started
    private var shuttingDown = false
    private var nightStart = 0L         // when the sleep began; a charger in or out starts a new stretch (sleepStart)
    private var skipped: String? = null // why this sleep's while-asleep actions were left alone
    private var powerPending: ScheduledFuture<*>? = null
    private var lowBatteryCheck: ScheduledFuture<*>? = null
    private var keptCheck: ScheduledFuture<*>? = null
    private val keptAwake = linkedSetOf<String>()  // what held the CPU awake during this sleep
    // the current screen-on period (playtime), recorded for the Stats timeline
    private var awakeStart = 0L
    private var awakeRealtime = 0L
    private var awakeCharge = 0
    private var awakeLevel = 0
    private var awakePlugged = false
    private var awakeCharged = false
    private var lastReforce = 0L
    private var afterWakeSync: Future<*>? = null
    @Volatile private var syncCancel = false

    private fun cfg(): Config = store.config.value
    private fun gate() = DozeGate(cfg())
    private fun sh(cmd: String): Out = gate().sh(cmd)
    private fun env() = Env(c, ::sh)
    private fun lid() = Lid(c, ::sh)
    private fun log(text: String) = Log.add(store, text)

    /**
     * In the order they are applied at sleep; wake undoes them in reverse. Apps go first, while the
     * network is still up, so they can stop cleanly (and RAOfflineProxy can tell whether it is still
     * busy). Wireless debugging is noted before Wi-Fi goes off and put back after Wi-Fi is back.
     */
    fun actions(cfg: Config): List<SleepAction> =
        Apps.all.filter { it.id in cfg.apps } + listOf(BatterySaverAction, BluetoothAction, ScanAction, GmsAction, AdbWifiAction, WifiAction)

    private val everyAction: List<SleepAction> = Apps.all + listOf(BatterySaverAction, BluetoothAction, ScanAction, GmsAction, AdbWifiAction, WifiAction)

    /** The action a Ledger entry belongs to, including per-app ones ("allow:<package>"). */
    private fun actionFor(id: String): SleepAction? =
        if (id.startsWith(AllowAction.PREFIX)) AllowAction(id.removePrefix(AllowAction.PREFIX))
        else if (id == CleanGuardAction.ID) CleanGuardAction(emptyList())
        else everyAction.firstOrNull { it.id == id }

    fun post(block: () -> Unit) { worker.execute { runCatching(block).onFailure { log("Error: $it") } } }

    private fun later(seconds: Long, block: () -> Unit): ScheduledFuture<*> =
        worker.schedule({ runCatching(block).onFailure { log("Error: $it") } }, seconds, TimeUnit.SECONDS)

    fun shutdown() {
        listOf(pending, restoreRetry, powerPending, lowBatteryCheck, keptCheck).forEach { it?.cancel(false) }
        syncCancel = true
        worker.shutdownNow()
        syncWorker.shutdownNow()
        listOf(graceLock, reforceLock, periodicLock, syncLock, powerLock, batteryLock).forEach { if (it.isHeld) it.release() }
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

    fun applySettings(): Unit = post {
        if (!cfg().enabled) return@post
        val gate = usableGate()
        if (gate == null) {
            // At boot the AYN root service (or Shizuku) can come up after us: keep trying for a while.
            if (DozeGate(cfg()).backend == null && rootRetries++ < 20) later(30) { applySettings() }
            return@post
        }
        rootRetries = 0
        val out = gate.enable()
        report(if (out.ok) "" else enableError(out))
        val first = !applied
        applied = true
        if (pm.isInteractive && sleepStart == 0L) {
            // A process killed mid-sleep left things changed: put them back now that it's awake.
            needUnforce = true
            restoreTries = 0
            restoreAll("after a restart")
            if (awakeStart == 0L) startAwake()
        } else if (first && !pm.isInteractive && sleepStart == 0L) {
            // Started with the screen already off (updated or restarted mid-sleep): no screen-off
            // broadcast will come, so pick the sleep up here. Re-forcing, the lid check and the
            // session all depend on it.
            log(if (SystemClock.elapsedRealtime() < BOOT_GRACE_MS) "Started after a reboot with the screen off: sleeping"
                else "Restarted while asleep: carrying on with the sleep")
            graceLock.acquire((cfg().graceS + 30) * 1000L)
            screenOff()
        }
    }

    private fun enableError(out: Out): String =
        if (out.text.contains("did not stick") && gate().backend?.label == "Shizuku (adb)")
            "Shizuku through adb isn't allowed to set the recompile block on this Thor (SELinux is enforcing), so deep sleep is off. " +
                "Switch off \"Block the idle-time app recompile\" in Settings to use light sleep instead; your game stays open with it."
        else "Settings not applied, so deep sleep is off: ${out.text}"

    // ---------------------------------------------------------------- screen off
    fun onScreenOff() {
        // taken here, before the worker runs: the device must not suspend before we act
        graceLock.acquire((cfg().graceS + 30) * 1000L)
        post { screenOff() }
    }

    private fun screenOff() {
        val cfg = cfg()
        if (!cfg.enabled) { if (graceLock.isHeld) graceLock.release(); return }
        syncCancel = true
        restoreRetry?.cancel(false)
        // A sleep still in progress (sent back to sleep after a false wake under the lid) keeps its
        // start, so the night is logged as one session, and doesn't sync or reschedule again.
        continuing = sleepStart != 0L
        if (!continuing) endAwake()
        if (!continuing) {
            // first, while the screens' apps are still known: AYN's standby clean-up may run soon
            onScreen = runCatching { OnScreen.apps(env()) }.getOrDefault(emptyList()).filter { it != DozeGate.PKG }
            guardStandbyClean(cfg)
            sessionActions.clear()
            keptAwake.clear()
            skipped = null
            startStretch()
            nightStart = sleepStart
        }
        forced = false
        pending?.cancel(false)
        val lid = lid()
        if (watcherOn || cfg.lidPowerSleep) stopWatcher(lid)
        if (lid.closed() == true) onLidClosed(cfg, lid) else putBackChargeSeparation(lid)
        pending = later(cfg.graceS.toLong()) { enterSleep() }
    }

    /** Starts counting a stretch of the sleep: at screen-off, or when a charger went in or out. */
    private fun startStretch() {
        sleepStart = System.currentTimeMillis()
        sleepUptime = SystemClock.uptimeMillis()
        sleepRealtime = SystemClock.elapsedRealtime()
        sleepCharge = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        sleepLevel = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        plugged = pluggedIn()
        reforces = 0
        wakeBefore = Wakeups.snapshot(env())
        alarmsBefore = AlarmWakes.snapshot(env())
    }

    private fun enterSleep() {
        try {
            if (pm.isInteractive) return
            val cfg = cfg()
            val gate = usableGate() ?: return
            // an after-wake sync must put its apps back before they are paused for this sleep
            runCatching { afterWakeSync?.get(60, TimeUnit.SECONDS) }
            val why = Conditions.blocked(cfg, c)
            if (!continuing && cfg.syncBefore && cfg.apps.isNotEmpty() && why == null) runSync("before sleep", asleep = true)
            if (pm.isInteractive) return
            if (cfg.sleepActionsOn) {
                if (why != null) {
                    if (!continuing) log("Left Wi-Fi, Bluetooth and apps alone: $why")
                    skipped = why
                } else {
                    runSleepActions(cfg)
                    skipped = null
                }
            }
            // apps the user keeps running go on the allow list whatever the conditions say
            runActions(AllowAction.all(cfg))
            if (cfg.forceDoze) {
                val out = gate.force()
                forced = out.ok
                report(if (out.ok) "" else "Deep sleep couldn't start, so it's off: ${out.text}")
                if (out.ok && !continuing) log("Deep sleep started")
                if (!out.ok) log("Couldn't start deep sleep: ${out.text}")
            }
            if (!continuing && cfg.syncPeriodic && cfg.apps.isNotEmpty() && why == null) schedulePeriodic(cfg)
            if (!continuing && cfg.lowBatteryOff > 0) scheduleBatteryCheck()
            if (!continuing) scheduleKeptCheck(KEPT_FIRST_S)
            if (pm.isInteractive) onScreenOn()
        } finally {
            if (graceLock.isHeld) graceLock.release()
        }
    }

    private fun runSleepActions(cfg: Config) {
        val done = runActions(actions(cfg)).toMutableList()
        val closed = runCatching { AppCloser.close(env(), cfg, onScreen) }.getOrDefault(emptyList())
        if (closed.isNotEmpty()) done += "closed ${closed.joinToString()}"
        if (done.isNotEmpty()) log("Asleep: ${done.joinToString()}")
        done.forEach { if (it !in sessionActions) sessionActions += it }
    }

    /** Applies each wanted action not already in effect; returns how the changes read in the log. */
    private fun runActions(list: List<SleepAction>): List<String> {
        val cfg = cfg()
        val env = env()
        val done = mutableListOf<String>()
        for (a in list) {
            if (!a.wanted(cfg)) continue
            if (a.id in Ledger.get(store)) continue  // still changed from an earlier sleep
            val before = runCatching { a.sleep(env) }.getOrNull() ?: continue
            Ledger.put(store, a.id, before)
            if (a.asleep.isNotEmpty()) done += a.asleep
        }
        return done
    }

    /**
     * Keeps the apps on screen and the apps kept running off AYN's standby clean-up for this sleep
     * (only if that clean-up is on; see AynClean). Taken back off on wake through the Ledger.
     */
    private fun guardStandbyClean(cfg: Config) {
        if (CleanGuardAction.ID in Ledger.get(store)) return  // still in place from an earlier sleep
        val keep = (onScreen + cfg.allowApps.sorted()).filter { it != DozeGate.PKG }.distinct()
        val added = runCatching { CleanGuardAction(keep).sleep(env()) }.getOrNull() ?: return
        Ledger.put(store, CleanGuardAction.ID, added)
        log("Kept ${added.split(',').joinToString { InstalledApps.label(c, it) }} out of AYN's standby clean-up")
    }

    /** The apps that were on screen and closed during the sleep, with why: "Skate 3: it crashed". */
    private fun closedWhileAsleep(start: Long): List<String> {
        val env = env()
        val closed = onScreen.mapNotNull { pkg ->
            runCatching { ExitReasons.since(env, pkg, start) }.getOrNull()?.let { "${InstalledApps.label(c, pkg)}: $it" }
        }
        if (closed.isNotEmpty()) log("Closed while asleep: ${closed.joinToString("; ")}")
        return closed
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
                // make sure it took (the lid may also have opened in the meantime)
                Thread.sleep(1_000)
                if (pm.isInteractive && lid.closed() == true) lid.sleepNow()
                return
            }
        }
        val start = sleepStart
        sleepStart = 0
        continuing = false
        forced = false
        skipped = null
        cancelPeriodic()
        cancelBatteryCheck()
        listOf(powerPending, lowBatteryCheck, keptCheck).forEach { it?.cancel(false) }
        listOf(powerLock, batteryLock).forEach { if (it.isHeld) it.release() }
        needUnforce = true
        restoreTries = 0
        restoreAll("wake")
        if (start > 0) logSession(start, closedWhileAsleep(nightStart))
        startAwake()
        // only after a real sleep, and once (a wake during enterSleep calls this twice)
        if (start > 0 && cfg.syncAfter && cfg.apps.isNotEmpty()) afterWakeSync = syncWorker.submit {
            runCatching { runSync("after wake", asleep = false) }.onFailure { log("Error: $it") }
        }
    }

    /**
     * Ends forced Doze and puts back what the sleep changed. Anything that couldn't be put back
     * (no root for a moment, Wi-Fi not reconnected yet) stays in the Ledger and is tried again
     * every 10 s for a minute, then on the next wake or the next time the app starts.
     */
    private fun restoreAll(why: String) {
        restoreRetry?.cancel(false)
        if (needUnforce) {
            val out = gate().unforce()
            if (out.ok) needUnforce = false
        }
        val env = env()
        val lid = lid()
        val back = mutableListOf<String>()
        val failed = mutableListOf<String>()
        for ((id, before) in Ledger.get(store).entries.reversed()) {
            if (id == CHARGE_SEP) {
                when (putBackChargeSeparation(lid, quiet = true)) {
                    true -> back += "Charging Separation"
                    false -> failed += "Charging Separation"
                    null -> {}  // the lid is still closed (docked): it stays off until the lid opens
                }
                continue
            }
            val a = actionFor(id)
            if (a == null) { Ledger.remove(store, id); continue }
            if (runCatching { a.wake(env, before) }.getOrDefault(false)) {
                Ledger.remove(store, id)
                if (a.label.isNotEmpty()) back += a.label
            } else failed += a.label.ifEmpty { "an app's allow-list entry" }
        }
        if (back.isNotEmpty()) log("Awake: put back ${back.joinToString()}" + if (why == "wake") "" else " ($why)")
        if (failed.isEmpty() && !needUnforce) { report(""); return }
        if (restoreTries++ < 6) {
            restoreRetry = later(10) { if (pm.isInteractive && sleepStart == 0L) restoreAll(why) }
        } else {
            val what = listOfNotNull(
                failed.takeIf { it.isNotEmpty() }?.let { "couldn't put back ${it.joinToString()}" },
                "couldn't end deep sleep".takeIf { needUnforce },
            ).joinToString("; ").replaceFirstChar { it.uppercase() }
            log("$what. Trying again on the next wake.")
            report(what)
        }
    }

    // ---------------------------------------------------------------- idle / power
    fun onPowerConnected() { if (awakeStart > 0) awakeCharged = true; onPowerChanged() }
    fun onPowerDisconnected() = onPowerChanged()

    /**
     * Charger in or out while asleep. Once it has settled, the stretch so far is logged as its own
     * entry, so a sleep only shows as charging for the time it really was, and a new stretch
     * starts. Unplugged, the while-asleep actions that were left alone for charging run now.
     */
    private fun onPowerChanged() {
        if (sleepStart == 0L) return
        powerLock.acquire(60_000L)
        post {
            powerPending?.cancel(false)
            powerPending = later(POWER_SETTLE_S) {
                try { powerSettled() } finally { if (powerLock.isHeld) powerLock.release() }
            }
        }
    }

    private fun powerSettled() {
        if (sleepStart == 0L || pm.isInteractive || shuttingDown) return
        val now = pluggedIn()
        if (now == plugged) return  // back as it was (a wobble)
        logSession(sleepStart, summary = false)
        startStretch()
        log(if (now) "Charger in while asleep" else "Charger out while asleep")
        val cfg = cfg()
        if (!now && skipped != null && cfg.sleepActionsOn && Conditions.blocked(cfg, c) == null) {
            skipped = null
            runSleepActions(cfg)
            if (cfg.syncPeriodic && cfg.apps.isNotEmpty()) schedulePeriodic(cfg)
        }
    }

    // ---------------------------------------------------------------- kept awake
    private fun scheduleKeptCheck(seconds: Long) {
        keptCheck?.cancel(false)
        keptCheck = later(seconds) { checkKeptAwake() }
    }

    /**
     * Names what holds the CPU awake when a sleep isn't sleeping (a game still playing sound, say).
     * The worker's clock stops while the CPU is suspended, so this comes due only after minutes of
     * being awake: a normal sleep takes hours to get there, and then finds nothing to name.
     */
    private fun checkKeptAwake() {
        if (sleepStart == 0L || pm.isInteractive) return
        val real = SystemClock.elapsedRealtime() - sleepRealtime
        val up = SystemClock.uptimeMillis() - sleepUptime
        if (real > 0 && up * 100 / real >= KEPT_AWAKE_PCT) {
            val names = runCatching { KeptAwake.now(env()) }.getOrDefault(emptyList())
            val new = names.filter { it !in keptAwake }
            keptAwake += names
            if (new.isNotEmpty()) log("Can't sleep: kept awake by ${new.joinToString()}")
        }
        scheduleKeptCheck(KEPT_EVERY_S)
    }

    private fun startAwake() {
        awakeStart = System.currentTimeMillis()
        awakeRealtime = SystemClock.elapsedRealtime()
        awakeCharge = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        awakeLevel = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        awakePlugged = pluggedIn()
        awakeCharged = false
    }

    /** Records the screen-on period that just ended: how long, and how fast it drained. */
    private fun endAwake() {
        if (awakeStart == 0L) return
        val start = awakeStart
        awakeStart = 0L
        val ms = SystemClock.elapsedRealtime() - awakeRealtime
        val hours = ms / 3_600_000.0
        if (hours < 2.0 / 60) return
        val usedMah = (awakeCharge - bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)) / 1000.0
        val wasCharged = awakePlugged || awakeCharged || pluggedIn() || usedMah < 0
        val rate = if (wasCharged || hours < 5.0 / 60 || awakeLevel <= 0 || awakeCharge <= 0) null
            else usedMah / (awakeCharge / 1000.0 * 100 / awakeLevel) * 100 / hours
        AwakeSessions.add(store, Session(start, start + ms, usedMah, rate, null, wasCharged, awake = true))
    }

    private fun pluggedIn(): Boolean =
        (c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0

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
        reforceLock.acquire(20_000L)
        post {
            try {
                if (!pm.isInteractive) usableGate()?.force()
            } finally {
                if (reforceLock.isHeld) reforceLock.release()
            }
        }
    }

    // ---------------------------------------------------------------- lid & dock
    /** Charging Separation off while the lid is closed, so a docked or plugged-in Thor charges. */
    private fun onLidClosed(cfg: Config, lid: Lid) {
        if (cfg.lidChargeSeparation && CHARGE_SEP !in Ledger.get(store) && lid.chargeSeparation() == true) {
            if (lid.setChargeSeparation(false).ok) {
                Ledger.put(store, CHARGE_SEP, "on")
                log("Lid closed: Charging Separation off so the battery charges")
            }
        }
    }

    /** Back on once the lid is open. Null: nothing to do now (not changed, or the lid still closed). */
    private fun putBackChargeSeparation(lid: Lid, quiet: Boolean = false): Boolean? {
        if (CHARGE_SEP !in Ledger.get(store)) return null
        if (lid.closed() == true) return null
        lid.setChargeSeparation(true)
        if (lid.chargeSeparation() != true) return false
        Ledger.remove(store, CHARGE_SEP)
        if (!quiet) log("Lid opened: Charging Separation back on")
        return true
    }

    /** Displays or the screen changed while awake: keep the docked power-button watcher in step. */
    fun onDockChanged() = post {
        val cfg = cfg()
        val lid = lid()
        val docked = cfg.enabled && cfg.lidPowerSleep && pm.isInteractive && lid.externalDisplay()
        if (docked && !watcherOn) {
            val out = lid.startPowerWatcher()
            watcherOn = out.ok
            if (!out.ok) log("Power button watcher didn't start: ${out.text}")
        } else if (!docked && (watcherOn || !watcherChecked)) stopWatcher(lid)
        watcherChecked = true
    }

    private fun stopWatcher(lid: Lid) { lid.stopPowerWatcher(); watcherOn = false }

    fun onExternalDisplayRemoved() = post {
        val cfg = cfg()
        if (!cfg.enabled || !cfg.lidDisplaySleep || !pm.isInteractive) return@post
        Thread.sleep(500)  // a cable wobble drops and re-adds the display
        val lid = lid()
        if (!lid.externalDisplay() && lid.closed() == true) {
            log("Monitor disconnected with the lid closed: sleeping")
            lid.sleepNow()
        }
    }

    // ---------------------------------------------------------------- sync
    /**
     * Lets the sync apps run for a few minutes: puts Wi-Fi back if we turned it off, starts the
     * apps, waits, then puts everything back as it was. While asleep the apps are also let through
     * Doze for the window (a temporary allowlist), and a wake lock keeps the CPU up throughout.
     */
    private fun runSync(why: String, asleep: Boolean) {
        val cfg = cfg()
        val env = env()
        val apps = Apps.all.filter { it.id in cfg.apps && it.syncs && it.installed(c) != null }
        if (apps.isEmpty()) return
        val windowMs = cfg.syncMinutes * 60_000L
        if (asleep) syncLock.acquire(windowMs + 3 * 60_000L)
        try {
            val wifiOff = asleep && Ledger.get(store)["wifi"] == "on"
            if (wifiOff) {
                env.sh("svc wifi enable")
                if (!settle(60_000) { onWifi() }) log("Sync ($why): Wi-Fi didn't connect")
            }
            if (asleep) apps.forEach { env.sh("dumpsys deviceidle tempwhitelist -d ${windowMs + 60_000L} ${it.pkg(env)} >/dev/null") }
            val running = apps.mapNotNull { a -> runCatching { a.syncBegin(env) }.getOrNull()?.let { a to it } }
            log("Sync ($why): ${running.joinToString { it.first.label }.ifEmpty { "nothing answered" }}")
            val start = SystemClock.elapsedRealtime()
            syncCancel = false
            while (running.isNotEmpty() && SystemClock.elapsedRealtime() < start + windowMs && !syncCancel && pm.isInteractive != asleep) {
                Thread.sleep(5_000)
                // a sync app that reports it has nothing left to do ends the window early
                if (SystemClock.elapsedRealtime() - start > 60_000 && running.all { it.first.idle(env) }) {
                    log("Sync ($why) finished early"); break
                }
            }
            running.forEach { (a, token) -> runCatching { a.syncEnd(env, token) } }
            if (wifiOff && !pm.isInteractive) env.sh("svc wifi disable")
        } finally {
            if (syncLock.isHeld) syncLock.release()
        }
    }

    private fun onWifi(): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java)
        return cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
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

    /** The periodic alarm while asleep: leave forced Doze briefly, sync, go back. */
    fun onPeriodicSync() {
        periodicLock.acquire(2 * 60_000L)  // until runSync takes its own
        post {
            try {
                if (pm.isInteractive || sleepStart == 0L) return@post
                val cfg = cfg()
                val why = Conditions.blocked(cfg, c)
                if (why != null) { log("Sync (while asleep) skipped: $why"); schedulePeriodic(cfg); return@post }
                gate().unforce()
                runSync("while asleep", asleep = true)
                if (!pm.isInteractive) {
                    usableGate()?.force()
                    schedulePeriodic(cfg())
                }
            } finally {
                if (periodicLock.isHeld) periodicLock.release()
            }
        }
    }

    // ---------------------------------------------------------------- switching off
    /** Switched off in the app: end forced Doze and put back everything a sleep changed. */
    fun putBackEverything() {
        cancelPeriodic()
        cancelBatteryCheck()
        val lid = lid()
        stopWatcher(lid)
        gate().unforce()
        val env = env()
        for ((id, before) in Ledger.get(store).entries.reversed()) {
            if (id == CHARGE_SEP) { if (before == "on") lid.setChargeSeparation(true) }
            else actionFor(id)?.let { a ->
                if (runCatching { a.wake(env, before) }.getOrDefault(false) != true) log("Couldn't put back ${a.label}")
            }
            Ledger.remove(store, id)
        }
    }

    // ---------------------------------------------------------------- low battery
    private fun batteryIntent() = PendingIntent.getBroadcast(
        c, 2, Intent(c, AlarmReceiver::class.java).setAction(AlarmReceiver.CHECK_BATTERY),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    /** A check every 2 h while asleep, in case no battery update wakes the app in time. */
    private fun scheduleBatteryCheck() {
        c.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
            AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 2 * 3_600_000L, batteryIntent())
    }

    private fun cancelBatteryCheck() = c.getSystemService(AlarmManager::class.java).cancel(batteryIntent())

    fun onBatteryCheck() {
        periodicLock.acquire(60_000L)
        post {
            try {
                if (sleepStart == 0L || pm.isInteractive) return@post
                checkBattery()
                if (!shuttingDown) scheduleBatteryCheck()
            } finally {
                if (periodicLock.isHeld) periodicLock.release()
            }
        }
    }

    /** Battery updates arrive on their own as the level drops; acted on only while asleep. */
    fun onBatteryChanged(level: Int, plugged: Boolean) {
        val cfg = cfg()
        if (cfg.lowBatteryOff <= 0 || plugged || level > cfg.lowBatteryOff || sleepStart == 0L || shuttingDown) return
        batteryLock.acquire(60_000L)
        post { if (!checkBattery() && batteryLock.isHeld) batteryLock.release() }
    }

    /**
     * Too low while asleep: after a short wait (a charger being plugged in shows up a moment after
     * the battery update that brought us here), put back everything the sleep changed (Wi-Fi off,
     * say, would outlast the reboot), then power off cleanly instead of running down to empty.
     * True while that wait is on.
     */
    private fun checkBattery(): Boolean {
        if (lowBattery() == null) return false
        if (lowBatteryCheck?.isDone == false) return true
        batteryLock.acquire(120_000L)  // the wait, putting everything back and the save below
        lowBatteryCheck = later(LOW_BATTERY_CONFIRM_S) {
            try { powerOffIfStillLow() } finally { if (batteryLock.isHeld) batteryLock.release() }
        }
        return true
    }

    /**
     * The level to power off at, read now and not taken from a broadcast, or null. Only a drop to
     * the limit during this sleep counts: a Thor switched on, or put to sleep, already that low is
     * left alone, and so is one that booted a few minutes ago.
     */
    private fun lowBattery(): Int? {
        val cfg = cfg()
        if (cfg.lowBatteryOff <= 0 || shuttingDown || sleepStart == 0L || pm.isInteractive) return null
        if (pluggedIn() || bm.isCharging) return null
        if (SystemClock.elapsedRealtime() < BOOT_GRACE_MS) return null
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return level.takeIf { it <= cfg.lowBatteryOff && it < sleepLevel }
    }

    private fun powerOffIfStillLow() {
        val level = lowBattery() ?: return
        shuttingDown = true
        if (BuildConfig.DEBUG && store.prefs.getBoolean("debug_dry_run_power_off", false)) {
            log("(test) battery at $level% while asleep: would put things back and power off"); shuttingDown = false; return
        }
        Log.add(store, "Battery at $level% while asleep: putting things back and powering off")
        store.prefs.edit().commit()
        putBackEverything()
        // Android saves the Doze allow list about 5 s after a change: powering off sooner would
        // keep Play services off it for good (it happened on 20 Dec 2026)
        Thread.sleep(SHUTDOWN_SAVE_MS)
        sh("sync; svc power shutdown")
    }

    // ---------------------------------------------------------------- summary
    private fun postSummary(s: Session, usedPct: Int) {
        val nm = c.getSystemService(NotificationManager::class.java)
        val title = if (s.charged) "Slept ${hoursText(s.hours)} while charging"
            else "Slept ${hoursText(s.hours)}, used ${if (usedPct <= 0) "under 1" else "$usedPct"}%"
        val text = listOfNotNull(
            s.pctPerHour?.let { "%.2f %%/h".format(it) },
            s.deepSleepPct?.let { "CPU asleep $it%" },
            s.wakes?.let { w -> "woke ${w}×" + if (s.wakeReasons.isEmpty()) "" else ": ${s.wakeReasons.joinToString()}" },
            s.blocked?.takeIf { it > 0 }?.let { b -> "sleep blocked ${b}×" },
        ).joinToString("  ·  ")
        val kept = if (s.keptAwake.isEmpty()) "" else "Kept awake by ${s.keptAwake.joinToString()}\n"
        val closed = if (s.closed.isEmpty()) "" else "Closed while asleep: ${s.closed.joinToString("; ")}\n"
        val head = kept + closed
        val long = head + text + if (s.appWakes.isEmpty()) "" else "\nWoken by: ${s.appWakes.joinToString()}"
        val open = PendingIntent.getActivity(c, 3, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        nm.notify(SUMMARY_ID, Notification.Builder(c, SUMMARY_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(head.trim().ifEmpty { text })
            .setStyle(Notification.BigTextStyle().bigText(long))
            .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).build())
    }

    private fun hoursText(h: Double) = when {
        h >= 1 -> "%.1f h".format(h)
        else -> "%.0f min".format(h * 60)
    }

    // ---------------------------------------------------------------- stats
    /** Logs the stretch from [start]; [summary]: also post the after-sleep notification (on wake). */
    private fun logSession(start: Long, closed: List<String> = emptyList(), summary: Boolean = true) {
        val realDelta = SystemClock.elapsedRealtime() - sleepRealtime
        val hours = realDelta / 3_600_000.0  // elapsed time, so a clock change can't skew the rate
        if (hours < 1.0 / 60) return
        val usedMah = (sleepCharge - bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)) / 1000.0
        val upDelta = SystemClock.uptimeMillis() - sleepUptime
        val deep = if (realDelta > 0) ((realDelta - upDelta) * 100 / realDelta).toInt().coerceIn(0, 100) else null
        // plugged in counts, even when not charging (full, or Charging Separation's bypass); a
        // charger that went in or out mid-sleep ended the stretch before, so this one is all one way
        val wasCharged = plugged || usedMah < 0
        val rate = if (wasCharged || hours < 10.0 / 60 || sleepLevel <= 0 || sleepCharge <= 0) null
        else usedMah / (sleepCharge / 1000.0 * 100 / sleepLevel) * 100 / hours
        val wakes = Wakeups.since(wakeBefore, Wakeups.snapshot(env()))
        val session = Session(start, start + realDelta, usedMah, rate, deep, wasCharged, reforces, sessionActions.toList(),
            wakes?.wakes, wakes?.reasons ?: emptyList(), wakes?.blocked,
            appWakes = AlarmWakes.since(c, alarmsBefore, AlarmWakes.snapshot(env())), closed = closed, keptAwake = keptAwake.toList())
        Sessions.add(store, session)
        val shortOk = BuildConfig.DEBUG && store.prefs.getBoolean("debug_summary_short", false)
        if (summary && cfg().wakeSummary && (hours >= 10.0 / 60 || shortOk)) postSummary(session, sleepLevel - bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
    }

    companion object {
        private const val MAX_REFORCES = 5
        private const val MIN_REFORCE_GAP_MS = 10_000L
        private const val CHARGE_SEP = "chargesep"
        private const val POWER_SETTLE_S = 5L           // a charger going in or out must hold this long
        private const val LOW_BATTERY_CONFIRM_S = 15L   // and so must a low battery, before powering off
        private const val BOOT_GRACE_MS = 5 * 60_000L   // no low-battery power-off this soon after boot
        private const val SHUTDOWN_SAVE_MS = 7_000L     // see powerOffIfStillLow
        private const val KEPT_FIRST_S = 180L           // CPU-awake time into a sleep before asking what holds it
        private const val KEPT_EVERY_S = 1_200L
        private const val KEPT_AWAKE_PCT = 50           // awake this share of the sleep so far
        const val SUMMARY_CHANNEL = "summary"
        private const val SUMMARY_ID = 2
    }
}
