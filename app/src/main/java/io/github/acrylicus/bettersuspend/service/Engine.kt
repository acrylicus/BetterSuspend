package io.github.acrylicus.bettersuspend.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import io.github.acrylicus.bettersuspend.BuildConfig
import io.github.acrylicus.bettersuspend.R
import io.github.acrylicus.bettersuspend.data.AwakeSessions
import io.github.acrylicus.bettersuspend.data.Config
import io.github.acrylicus.bettersuspend.data.Ledger
import io.github.acrylicus.bettersuspend.data.Log
import io.github.acrylicus.bettersuspend.data.OpenSleep
import io.github.acrylicus.bettersuspend.data.Session
import io.github.acrylicus.bettersuspend.data.Sessions
import io.github.acrylicus.bettersuspend.data.Store
import io.github.acrylicus.bettersuspend.doze.DozeGate
import io.github.acrylicus.bettersuspend.doze.Reforce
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
import io.github.acrylicus.bettersuspend.sleep.KeptAwakeWatch
import io.github.acrylicus.bettersuspend.sleep.LowBattery
import io.github.acrylicus.bettersuspend.sleep.SameSleep
import io.github.acrylicus.bettersuspend.sleep.OnScreen
import io.github.acrylicus.bettersuspend.sleep.settle
import io.github.acrylicus.bettersuspend.ui.MainActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
    private val healthLock = lock("health")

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
    @Volatile private var forced = false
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
    private val watch = KeptAwakeWatch()                        // which of them to warn about or close, and when
    private val closedByUs = LinkedHashMap<String, String>()    // apps closed for keeping it awake, as Stats shows them
    private var keptMarkReal = 0L       // the last kept-awake check, to measure the time since
    private var keptMarkUp = 0L
    private var healthReal = 0L         // and the last drain check
    private var healthUp = 0L
    private var healthCharge = 0
    private var drainWarned = false
    private var alertStays = false      // the alert says an app was closed: keep it past the wake
    private val reforce = Reforce()
    private var reforceAt = 0L          // when the next try at deep sleep is due (elapsed ms); 0: none waiting
    private var reforceRetry: ScheduledFuture<*>? = null
    private var reforceWaitLogged = false
    private var forceFailLogged = false
    private var noRoot = false          // the last usableGate() failed for lack of root access
    private var sleepTries = 0          // tries at starting this sleep without root access
    private var resumed = false         // this sleep was picked up from its record after a restart
    private var gmsChecked = false
    /** A sleep an earlier process left open, until it is picked up again or closed out. */
    private var resume: OpenSleep? = OpenSleep.load(store)
    /** Set when the service was only started to put things back: called once that is done. */
    @Volatile var onRestored: (() -> Unit)? = null
    // the current screen-on period (playtime), recorded for the Stats timeline
    private var awakeStart = 0L
    private var awakeRealtime = 0L
    private var awakeCharge = 0
    private var awakeLevel = 0
    private var awakePlugged = false
    private var awakeCharged = false
    private var afterWakeSync: Future<*>? = null
    @Volatile private var syncCancel = false

    private fun cfg(): Config = store.config.value
    private fun gate() = DozeGate(cfg())
    private fun sh(cmd: String): Out = gate().sh(cmd)
    private fun env() = Env(c, ::sh)
    private fun lid() = Lid(c, ::sh)
    private fun log(text: String) = Log.add(store, text)
    private fun alarms() = c.getSystemService(AlarmManager::class.java)
    private fun bootCount() = Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, 0)
    private fun clock(time: Long) = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(time))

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
        listOf(pending, restoreRetry, powerPending, lowBatteryCheck, keptCheck, reforceRetry).forEach { it?.cancel(false) }
        syncCancel = true
        worker.shutdownNow()
        syncWorker.shutdownNow()
        listOf(graceLock, reforceLock, periodicLock, syncLock, powerLock, batteryLock, healthLock).forEach { if (it.isHeld) it.release() }
    }

    // ---------------------------------------------------------------- start / settings
    /** The gate for the current settings, or null (with the reason reported) if Doze must stay off. */
    private fun usableGate(): DozeGate? {
        val cfg = cfg()
        val gate = DozeGate(cfg)
        noRoot = true
        if (gate.backend == null) { report("No root access yet (waiting for the AYN root service or Shizuku)"); return null }
        val status = gate.status() ?: run { report("Root command failed"); return null }
        noRoot = false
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
            if (DozeGate(cfg()).backend == null && rootRetries++ < 20) later(30) { applySettings() } else restored()
            return@post
        }
        rootRetries = 0
        val out = gate.enable()
        report(if (out.ok) "" else enableError(out))
        val first = !applied
        applied = true
        if (pm.isInteractive && sleepStart == 0L) {
            // A process killed mid-sleep left things changed: put them back now that it's awake.
            dropResume()
            needUnforce = true
            restoreTries = 0
            restoreAll("after a restart")
            healGms()
            if (awakeStart == 0L) startAwake()
        } else if (first && !pm.isInteractive && sleepStart == 0L) {
            // Started with the screen already off (updated or restarted mid-sleep): no screen-off
            // broadcast will come, so pick the sleep up here. Re-forcing, the lid check and the
            // session all depend on it.
            val open = resume?.takeIf { it.boot == bootCount() && sameSleep(it) }
            if (open != null) {
                resume = null
                adopt(open)
                log("Restarted while asleep: carrying on with the sleep that began at ${clock(open.night)}")
            } else {
                dropResume()
                log(if (SystemClock.elapsedRealtime() < LowBattery.BOOT_GRACE_MS) "Started after a reboot with the screen off: sleeping"
                    else "Restarted while asleep: carrying on with the sleep")
            }
            graceLock.acquire((cfg().graceS + 30) * 1000L)
            screenOff()
        }
    }

    // ---------------------------------------------------------------- the sleep on record
    /**
     * Writes the sleep in progress to preferences (see [OpenSleep]): at its start, when what it
     * did changes, and at every check while asleep, which is how far a sleep that ends with the
     * Thor switching off can still be logged.
     */
    private fun saveOpen() {
        if (sleepStart == 0L) return
        val w = wakeBefore
        runCatching {
            OpenSleep.save(store, OpenSleep(
                bootCount(), nightStart, sleepStart, sleepRealtime, sleepUptime, sleepCharge, sleepLevel, plugged,
                sessionActions.toList(), keptAwake.toList(), reforces, w?.resumes, w?.failed,
                // counts still at zero needn't be kept: a missing one is read as zero
                w?.sources?.filterValues { it != 0 }, alarmsBefore?.filterValues { it != 0 }, onScreen,
                System.currentTimeMillis(), SystemClock.elapsedRealtime(), SystemClock.uptimeMillis(),
                bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER), bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            ))
        }
    }

    /**
     * Whether the Thor is still in the sleep on record: the screen hasn't gone off again since
     * the earlier process last looked. Without an answer (no root access just now) it is taken to be.
     */
    private fun sameSleep(o: OpenSleep): Boolean =
        SameSleep.same(SameSleep.lastSleepUptime(sh("dumpsys power | grep -E 'mLast(Global)?SleepTime='").text), o.seenUptime)

    /** Carries on with a sleep an earlier process began, so the night stays one entry with its real numbers. */
    private fun adopt(o: OpenSleep) {
        nightStart = o.night
        sleepStart = o.start
        sleepRealtime = o.realtime
        sleepUptime = o.uptime
        sleepCharge = o.charge
        sleepLevel = o.level
        plugged = o.plugged
        reforces = o.reforces
        sessionActions.clear(); sessionActions += o.actions
        keptAwake.clear(); keptAwake += o.kept
        onScreen = o.screen
        wakeBefore = o.resumes?.let { Wakeups.Snapshot(it, o.failed ?: 0, o.sources ?: emptyMap()) }
        alarmsBefore = o.alarms
        resumed = true
        markChecks()
        // a charger went in or out while nobody was looking: count from here, as for one that was seen
        if (pluggedIn() != plugged) { logSession(sleepStart, summary = false); startStretch() }
    }

    /** A sleep on record whose end nobody saw: logged as far as it was seen, and said so. */
    private fun dropResume() {
        val o = resume ?: return
        resume = null
        OpenSleep.clear(store)
        val s = o.toSession()
        if (s != null) Sessions.add(store, s)
        val seen = if (s == null) "" else " (last seen asleep at ${clock(o.seenWall)}, battery ${o.seenLevel}%)"
        log(if (o.boot != bootCount()) "The sleep that began at ${clock(o.night)} ended with the Thor switching off or restarting$seen"
            else "BetterSuspend wasn't running when the sleep that began at ${clock(o.night)} ended$seen")
    }

    /** Where the kept-awake and drain checks measure from. */
    private fun markChecks() {
        keptMarkReal = SystemClock.elapsedRealtime()
        keptMarkUp = SystemClock.uptimeMillis()
        healthReal = keptMarkReal
        healthUp = keptMarkUp
        healthCharge = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
    }

    /**
     * Play services is taken off Doze's built-in allow list while asleep, and that list outlives a
     * restart. If it is ever found missing while awake with nothing on record to put it back (the
     * Thor lost power in the seconds after a wake), it goes back here. Once per start.
     */
    private fun healGms() {
        if (gmsChecked || !store.prefs.getBoolean(GMS_HELD_ONCE, false) || GmsAction.id in Ledger.get(store)) return
        gmsChecked = true
        if (runCatching { GmsAction.heal(env()) }.getOrDefault(false))
            log("Google Play services was missing from Android's battery allow list: put back")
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
            dropResume()
            // first, while the screens' apps are still known: AYN's standby clean-up may run soon
            onScreen = runCatching { OnScreen.apps(env()) }.getOrDefault(emptyList()).filter { it != DozeGate.PKG }
            guardStandbyClean(cfg)
            sessionActions.clear()
            keptAwake.clear()
            watch.reset()
            closedByUs.clear()
            drainWarned = false
            alertStays = false
            skipped = null
            resumed = false
            sleepTries = 0
            reforce.reset()
            cancelReforce()
            startStretch(newNight = true)
        } else saveOpen()  // seen asleep again just now: a restart must take this for the same sleep
        forced = false
        pending?.cancel(false)
        val lid = lid()
        if (watcherOn || cfg.lidPowerSleep) stopWatcher(lid)
        if (lid.closed() == true) onLidClosed(cfg, lid) else putBackChargeSeparation(lid)
        pending = later(cfg.graceS.toLong()) { enterSleep() }
    }

    /** Starts counting a stretch of the sleep: at screen-off, or when a charger went in or out. */
    private fun startStretch(newNight: Boolean = false) {
        sleepStart = System.currentTimeMillis()
        if (newNight) nightStart = sleepStart
        sleepUptime = SystemClock.uptimeMillis()
        sleepRealtime = SystemClock.elapsedRealtime()
        sleepCharge = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        sleepLevel = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        plugged = pluggedIn()
        reforces = 0
        markChecks()
        wakeBefore = runCatching { Wakeups.snapshot(env()) }.getOrNull()
        alarmsBefore = runCatching { AlarmWakes.snapshot(env()) }.getOrNull()
        saveOpen()
    }

    /**
     * Puts the Thor to sleep our way once the grace period is over. [late]: a check while asleep
     * found deep sleep never started (no root access then, or the command failed) and tries again.
     */
    private fun enterSleep(late: Boolean = false) {
        var retrying = false
        try {
            if (pm.isInteractive || sleepStart == 0L) return
            val cfg = cfg()
            val gate = usableGate()
            if (gate == null) {
                // The AYN root service or Shizuku can be gone for a moment. Without another try the
                // whole night would pass without deep sleep and with Wi-Fi left on.
                if (noRoot && !late && sleepTries < SLEEP_TRIES) {
                    if (sleepTries++ == 0) log("No root access as the sleep began: trying again")
                    graceLock.acquire((SLEEP_RETRY_S + 30) * 1000L)
                    retrying = true
                    pending = later(SLEEP_RETRY_S) { enterSleep() }
                } else if (!late) {
                    if (noRoot) log("Still no root access: this sleep goes without deep sleep until it is back")
                    armChecks()  // they try again, and the battery is still watched
                }
                return
            }
            sleepTries = 0
            // an after-wake sync must put its apps back before they are paused for this sleep
            runCatching { afterWakeSync?.get(60, TimeUnit.SECONDS) }
            val why = Conditions.blocked(cfg, c)
            if (!continuing && !late && cfg.syncBefore && cfg.apps.isNotEmpty() && why == null) runSync("before sleep", asleep = true)
            if (pm.isInteractive) return
            if (cfg.sleepActionsOn) {
                if (why != null) {
                    if (!continuing && !late) log("Left Wi-Fi, Bluetooth and apps alone: $why")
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
                if (out.ok && late) log("Deep sleep started on a later try")
                else if (out.ok && !continuing) log("Deep sleep started")
                if (!out.ok && !(late && forceFailLogged)) { forceFailLogged = true; log("Couldn't start deep sleep: ${out.text}") }
                if (out.ok) forceFailLogged = false
            }
            // a sleep picked up after a restart sets its alarms again: the old process's may be gone
            val arm = !continuing || resumed || late
            resumed = false
            if (arm && cfg.syncPeriodic && cfg.apps.isNotEmpty() && why == null) schedulePeriodic(cfg)
            if (arm && !late) armChecks()
            if (pm.isInteractive) onScreenOn()
        } finally {
            if (!retrying && graceLock.isHeld) graceLock.release()
        }
    }

    /** The checks that run while asleep whether or not deep sleep could start. */
    private fun armChecks() {
        scheduleHealthCheck(HEALTH_FIRST_MS)
        scheduleKeptCheck(KEPT_FIRST_S)
    }

    private fun runSleepActions(cfg: Config) {
        val done = runActions(actions(cfg)).toMutableList()
        val closed = runCatching { AppCloser.close(env(), cfg, onScreen) }.getOrDefault(emptyList())
        if (closed.isNotEmpty()) done += "closed ${closed.joinToString()}"
        if (done.isNotEmpty()) log("Asleep: ${done.joinToString()}")
        done.forEach { if (it !in sessionActions) sessionActions += it }
        saveOpen()
    }

    /** Applies each wanted action not already in effect; returns how the changes read in the log. */
    private fun runActions(list: List<SleepAction>): List<String> {
        val cfg = cfg()
        val env = env()
        val done = mutableListOf<String>()
        for (a in list) {
            if (!a.wanted(cfg)) continue
            if (a.id in Ledger.get(store)) continue  // still changed from an earlier sleep
            applyAction(a, env) ?: continue
            if (a.asleep.isNotEmpty()) done += a.asleep
        }
        return done
    }

    /**
     * Runs one action's sleep half and returns what it changed, or null. The action hands over
     * the state to put back just before it changes anything, and that goes into the Ledger there
     * and then: a process killed half-way through still puts it back on wake. A change that was
     * announced but didn't take is put back straight away (or stays in the Ledger for the wake).
     */
    private fun applyAction(a: SleepAction, env: Env): String? {
        var noted: String? = null
        val before = runCatching { a.sleep(env) { noted = it; Ledger.put(store, a.id, it) } }
            .onFailure { log("Error in ${a.label.ifEmpty { a.id }}: $it") }.getOrNull()
        if (before != null) {
            if (before != noted) Ledger.put(store, a.id, before)
            if (a.id == GmsAction.id) store.prefs.edit().putBoolean(GMS_HELD_ONCE, true).apply()
            return before
        }
        noted?.let { n -> if (runCatching { a.wake(env, n) }.getOrDefault(false)) Ledger.remove(store, a.id) }
        return null
    }

    /**
     * Keeps the apps on screen and the apps kept running off AYN's standby clean-up for this sleep
     * (only if that clean-up is on; see AynClean). Taken back off on wake through the Ledger.
     */
    private fun guardStandbyClean(cfg: Config) {
        if (CleanGuardAction.ID in Ledger.get(store)) return  // still in place from an earlier sleep
        val keep = (onScreen + cfg.allowApps.sorted()).filter { it != DozeGate.PKG }.distinct()
        val added = applyAction(CleanGuardAction(keep), env()) ?: return
        log("Kept ${added.split(',').joinToString { InstalledApps.label(c, it) }} out of AYN's standby clean-up")
    }

    /** The apps that were on screen and closed during the sleep, with why: "Skate 3: it crashed". */
    private fun closedWhileAsleep(start: Long): List<String> {
        val env = env()
        // the ones BetterSuspend closed for keeping the Thor awake carry their own reason
        val closed = onScreen.filter { it !in closedByUs }.mapNotNull { pkg ->
            runCatching { ExitReasons.since(env, pkg, start) }.getOrNull()?.let { "${InstalledApps.label(c, pkg)}: $it" }
        }
        if (closed.isNotEmpty()) log("Closed while asleep: ${closed.joinToString("; ")}")
        return closedByUs.values + closed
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
        resumed = false
        sleepTries = 0
        cancelPeriodic()
        cancelHealthCheck()
        cancelReforce()
        listOf(powerPending, lowBatteryCheck, keptCheck).forEach { it?.cancel(false) }
        listOf(powerLock, batteryLock, healthLock).forEach { if (it.isHeld) it.release() }
        needUnforce = true
        restoreTries = 0
        restoreAll("wake")
        if (start > 0) {
            logSession(start, closedWhileAsleep(nightStart))
            OpenSleep.clear(store)
        }
        dropResume()
        if (!alertStays) c.getSystemService(NotificationManager::class.java).cancel(ALERT_ID)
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
        if (failed.isEmpty() && !needUnforce) { report(""); restored(); return }
        if (restoreTries++ < 6) {
            restoreRetry = later(10) { if (pm.isInteractive && sleepStart == 0L) restoreAll(why) }
        } else {
            val what = listOfNotNull(
                failed.takeIf { it.isNotEmpty() }?.let { "couldn't put back ${it.joinToString()}" },
                "couldn't end deep sleep".takeIf { needUnforce },
            ).joinToString("; ").replaceFirstChar { it.uppercase() }
            log("$what. Trying again on the next wake.")
            report(what)
            restored()
        }
    }

    /** A service started only to put things back has done what it can: let it stop. */
    private fun restored() {
        val done = onRestored ?: return
        onRestored = null
        post(done)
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
        // measured since the last check, so something that starts hours into a sleep shows up too
        val nowReal = SystemClock.elapsedRealtime()
        val nowUp = SystemClock.uptimeMillis()
        val real = nowReal - keptMarkReal
        val up = nowUp - keptMarkUp
        keptMarkReal = nowReal
        keptMarkUp = nowUp
        var next = KEPT_EVERY_S
        if (real > 0 && up * 100 / real >= KEPT_AWAKE_PCT) {
            val found = runCatching { KeptAwake.now(env()) }.getOrDefault(emptyList())
            val names = found.map { it.text }
            val new = names.filter { it !in keptAwake }
            keptAwake += names
            if (new.isNotEmpty()) { log("Can't sleep: kept awake by ${new.joinToString()}"); saveOpen() }
            actOnCulprits(found, nowUp)?.let { next = it }
        } else watch.letGo()
        scheduleKeptCheck(next)
    }

    /**
     * Warns about an app that goes on keeping the Thor awake, once a sleep each, and closes it if
     * the user asked for that and it has gone on long enough. Left alone: an app playing media
     * (someone is listening), the apps the user keeps running, the apps BetterSuspend pauses and
     * syncs itself, and everything while on a charger. Only apps the user installed are ever
     * closed. Returns when to look again (CPU-awake seconds) while an app is being watched.
     */
    private fun actOnCulprits(found: List<KeptAwake.Culprit>, nowUp: Long): Long? {
        val cfg = cfg()
        if (plugged || pluggedIn()) { watch.letGo(); return null }
        val env = env()
        val own = Apps.all.filter { it.id in cfg.apps }.map { it.pkg(env) }
        val apps = found.filter { it.pkg != null && !it.playing && it.pkg !in cfg.allowApps && it.pkg !in own && it.pkg != DozeGate.PKG }
        val vital = if (cfg.keptAwakeClose > 0 && apps.isNotEmpty()) vitalApps() else emptySet()
        val verdict = watch.look(apps, nowUp, cfg.keptAwakeWarn) { pkg -> cfg.keptAwakeClose.takeIf { it > 0 && userApp(pkg) && pkg !in vital } }
        verdict.close.forEach { (a, minutes) -> closeForKeepingAwake(a, minutes) }
        // one notification: the first app named stands for the rest (they are all in the log)
        verdict.warn.firstOrNull()?.let { (a, closeAfter) ->
            alert(
                "${a.name} is keeping the Thor awake",
                (if (a.sound) "Its sound is still running, so the Thor can't sleep and the battery is draining. "
                    else "It is holding the processor awake, so the Thor can't sleep and the battery is draining. ") +
                    (if (closeAfter != null) "BetterSuspend closes it after $closeAfter min of this."
                    else "Close it, or stop what it is doing, to let the Thor sleep.")
            )
        }
        return verdict.nextS
    }

    /** An app the user installed, never one that came with the Thor, and a name safe to hand to a shell. */
    private fun userApp(pkg: String): Boolean = pkg.matches(Regex("[A-Za-z0-9._]+")) && runCatching {
        val flags = c.packageManager.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0)).flags
        flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
    }.getOrDefault(false)

    /** Apps that closing would break more than it saves: the keyboard, the launchers, accessibility services. */
    private fun vitalApps(): Set<String> = runCatching {
        val named = listOf(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, Settings.Secure.DEFAULT_INPUT_METHOD)
            .flatMap { Settings.Secure.getString(c.contentResolver, it).orEmpty().split(':') }.map { it.substringBefore('/') }
        val home = c.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)
            .map { it.activityInfo.packageName }
        (named + home).filter { it.isNotEmpty() }.toSet()
    }.getOrDefault(emptySet())

    private fun closeForKeepingAwake(a: KeptAwake.Culprit, minutes: Int) {
        val pkg = a.pkg ?: return
        if (!sh("am force-stop $pkg").ok) { log("Couldn't close ${a.name}, which is keeping the Thor awake"); return }
        closedByUs[pkg] = "${a.name}: BetterSuspend closed it after it kept the Thor awake for $minutes min"
        log("Closed ${a.name}: it kept the Thor awake for $minutes min")
        alertStays = true
        alert("Closed ${a.name}", "It kept the Thor awake for $minutes min while asleep, so BetterSuspend closed it to save the battery " +
            "(Sleep > Safety has the setting).", quiet = true)
    }

    /** The one notification for a sleep that isn't going well. It makes a sound unless [quiet]. */
    private fun alert(title: String, text: String, quiet: Boolean = false) {
        val open = PendingIntent.getActivity(c, 3, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        runCatching {
            c.getSystemService(NotificationManager::class.java).notify(ALERT_ID, Notification.Builder(c, if (quiet) SUMMARY_CHANNEL else ALERT_CHANNEL)
                .setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setContentIntent(open).setAutoCancel(true).build())
        }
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
        if (!forced || pm.isInteractive || pm.isDeviceIdleMode || !wantsReforce()) return
        reforceLock.acquire(REFORCE_LOCK_MS)
        post { leftDeepSleep() }
    }

    private fun wantsReforce(): Boolean = cfg().let { it.enabled && it.reforce && it.forceDoze && it.useDeep }

    /**
     * Deep sleep was left while asleep. It goes straight back a few times; after that at longer
     * and longer intervals (see [Reforce]), so constant movement can't keep waking the Thor, but
     * it is never given up on for the rest of the sleep. It used to be: five bumps on the way to
     * bed cost 40 minutes of deep sleep, and a rattling bag the whole journey.
     */
    private fun leftDeepSleep() {
        var holding = false
        try {
            if (sleepStart == 0L || pm.isInteractive || pm.isDeviceIdleMode || !wantsReforce()) return
            val now = SystemClock.elapsedRealtime()
            if (reforceAt > now) { holding = reforceRetry?.isDone == false; return }  // a try is already on its way
            when (val d = reforce.left(now)) {
                Reforce.Decision.Now -> { reforceWaitLogged = false; forceAgain() }
                is Reforce.Decision.Wait -> {
                    reforceAt = now + d.ms
                    if (d.ms <= REFORCE_SHORT_MS) {
                        // moments: stay awake for it
                        reforceLock.acquire(d.ms + REFORCE_LOCK_MS)
                        holding = true
                        reforceRetry = worker.schedule({ runCatching { retryDeepSleep() }.onFailure { log("Error: $it") } }, d.ms, TimeUnit.MILLISECONDS)
                    } else {
                        if (!reforceWaitLogged) log("Deep sleep keeps being interrupted (movement?): trying again in ${d.ms / 60_000} min")
                        reforceWaitLogged = true
                        alarms().setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, reforceAt, reforceIntent())
                    }
                }
            }
        } finally {
            if (!holding && reforceLock.isHeld) reforceLock.release()
        }
    }

    /** The alarm after a longer wait. */
    fun onReforceAlarm() {
        reforceLock.acquire(REFORCE_LOCK_MS)
        post { retryDeepSleep() }
    }

    private fun retryDeepSleep() {
        try {
            reforceAt = 0
            if (sleepStart == 0L || pm.isInteractive || !wantsReforce()) return
            if (pm.isDeviceIdleMode) return  // it went back by itself
            reforce.retried(SystemClock.elapsedRealtime())
            forceAgain()
        } finally {
            if (reforceLock.isHeld) reforceLock.release()
        }
    }

    private fun forceAgain() {
        reforces++
        val out = usableGate()?.force()
        // not forced: the next check while asleep starts over (enterSleep), root access permitting
        forced = out?.ok == true
        if (!forced && !forceFailLogged) { forceFailLogged = true; log("Couldn't go back to deep sleep: ${out?.text ?: "no root access"}") }
    }

    private fun reforceIntent() = PendingIntent.getBroadcast(
        c, 4, Intent(c, AlarmReceiver::class.java).setAction(AlarmReceiver.REFORCE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun cancelReforce() {
        reforceRetry?.cancel(false)
        reforceAt = 0
        reforceWaitLogged = false
        alarms().cancel(reforceIntent())
        if (reforceLock.isHeld) reforceLock.release()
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
        cancelHealthCheck()
        cancelReforce()
        OpenSleep.clear(store)
        val lid = lid()
        stopWatcher(lid)
        gate().unforce()
        val env = env()
        for ((id, before) in Ledger.get(store).entries.reversed()) {
            if (id == CHARGE_SEP) { if (before == "on") lid.setChargeSeparation(true) }
            else {
                val a = actionFor(id)
                if (a != null && !runCatching { a.wake(env, before) }.getOrDefault(false)) {
                    // stays on record: put back the next time BetterSuspend starts (after the restart, say)
                    log("Couldn't put back ${a.label.ifEmpty { id }}: it will be tried again")
                    continue
                }
            }
            Ledger.remove(store, id)
        }
    }

    // ---------------------------------------------------------------- the check while asleep
    private fun healthIntent() = PendingIntent.getBroadcast(
        c, 2, Intent(c, AlarmReceiver::class.java).setAction(AlarmReceiver.CHECK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun scheduleHealthCheck(inMs: Long = HEALTH_EVERY_MS) =
        alarms().setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + inMs, healthIntent())

    private fun cancelHealthCheck() = alarms().cancel(healthIntent())

    /**
     * Half an hour into a sleep and every 2 h after, because nothing else is sure to run: notes
     * how far the sleep has got (a sleep that ends with the Thor switching off is logged up to
     * here), checks the battery in case no battery update woke the app in time, makes sure deep
     * sleep is still on, and warns when the battery is going fast.
     */
    fun onHealthCheck() {
        healthLock.acquire(3 * 60_000L)
        post {
            try {
                if (sleepStart == 0L || pm.isInteractive) return@post
                saveOpen()
                checkBattery()
                if (shuttingDown) return@post
                ensureDeepSleep()
                checkDrain()
                scheduleHealthCheck()
            } finally {
                if (healthLock.isHeld) healthLock.release()
            }
        }
    }

    /** Deep sleep that never started is tried again from the top; one that was left goes back. */
    private fun ensureDeepSleep() {
        if (!cfg().forceDoze) return
        if (!forced) enterSleep(late = true)
        else if (wantsReforce() && !pm.isDeviceIdleMode) leftDeepSleep()
    }

    /**
     * Warns, once a sleep, when the battery has been going much faster than a sleeping Thor's
     * should for an hour or more, whatever the cause: this catches what the kept-awake check has
     * no name for. Not on a charger, and not when an app has already been named.
     */
    private fun checkDrain() {
        val real = SystemClock.elapsedRealtime()
        val hours = (real - healthReal) / 3_600_000.0
        if (hours < 1.0) return  // the first, early check: measured from the start at the next one
        val up = SystemClock.uptimeMillis()
        val charge = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val used = (healthCharge - charge) / 1000.0
        val awakePct = ((up - healthUp) * 100 / (real - healthReal)).toInt().coerceIn(0, 100)
        healthReal = real
        healthUp = up
        healthCharge = charge
        if (drainWarned || watch.anyWarned || plugged || pluggedIn() || !cfg().keptAwakeWarn) return
        val rate = Session.rate(used, sleepCharge, sleepLevel, hours, charged = false) ?: return
        if (rate < FAST_DRAIN_PCT_H) return
        drainWarned = true
        val why = when {
            keptAwake.isNotEmpty() -> "Kept awake by ${keptAwake.joinToString()}."
            awakePct >= 50 -> "The processor was awake $awakePct% of that time, and no app explains it."
            else -> "The processor was asleep ${100 - awakePct}% of that time, so it is something else: a radio, a screen or an accessory."
        }
        val line = "%.1f%% an hour over the last %s".format(rate, hoursText(hours))
        log("Draining fast while asleep: $line. $why")
        alert("The Thor is draining fast while asleep", "$line. $why")
    }

    // ---------------------------------------------------------------- low battery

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
        if (shuttingDown || sleepStart == 0L || pm.isInteractive) return null
        val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return level.takeIf { LowBattery.due(cfg().lowBatteryOff, it, sleepLevel, pluggedIn() || bm.isCharging, SystemClock.elapsedRealtime()) }
    }

    private fun powerOffIfStillLow() {
        val level = lowBattery() ?: return
        shuttingDown = true
        if (BuildConfig.DEBUG && store.prefs.getBoolean("debug_dry_run_power_off", false)) {
            log("(test) battery at $level% while asleep: would put things back and power off"); shuttingDown = false; return
        }
        Log.add(store, "Battery at $level% while asleep: putting things back and powering off")
        // the sleep goes into Stats now: nothing runs after the power-off to do it
        runCatching { logSession(sleepStart, closedByUs.values.toList(), summary = false) }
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
        val rate = Session.rate(usedMah, sleepCharge, sleepLevel, hours, wasCharged)
        val wakes = Wakeups.since(wakeBefore, runCatching { Wakeups.snapshot(env()) }.getOrNull())
        val session = Session(start, start + realDelta, usedMah, rate, deep, wasCharged, reforces, sessionActions.toList(),
            wakes?.wakes, wakes?.reasons ?: emptyList(), wakes?.blocked,
            appWakes = AlarmWakes.since(c, alarmsBefore, runCatching { AlarmWakes.snapshot(env()) }.getOrNull()), closed = closed, keptAwake = keptAwake.toList())
        Sessions.add(store, session)
        val shortOk = BuildConfig.DEBUG && store.prefs.getBoolean("debug_summary_short", false)
        if (summary && cfg().wakeSummary && (hours >= 10.0 / 60 || shortOk)) postSummary(session, sleepLevel - bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
    }

    companion object {
        private const val REFORCE_LOCK_MS = 40_000L     // long enough for the root command to go back to deep sleep
        private const val REFORCE_SHORT_MS = 30_000L    // a wait this short is sat out awake; longer ones set an alarm
        private const val SLEEP_TRIES = 3               // tries at a sleep that began without root access
        private const val SLEEP_RETRY_S = 20L
        private const val HEALTH_FIRST_MS = 30 * 60_000L
        private const val HEALTH_EVERY_MS = 2 * 3_600_000L
        private const val FAST_DRAIN_PCT_H = 2.0        // asleep, the Thor uses 0.2 to 0.4% an hour
        private const val GMS_HELD_ONCE = "gms_held_once"
        private const val CHARGE_SEP = "chargesep"
        private const val POWER_SETTLE_S = 5L           // a charger going in or out must hold this long
        private const val LOW_BATTERY_CONFIRM_S = 15L   // and so must a low battery, before powering off
        private const val SHUTDOWN_SAVE_MS = 7_000L     // see powerOffIfStillLow
        private const val KEPT_FIRST_S = 180L           // CPU-awake time into a sleep before asking what holds it
        private const val KEPT_EVERY_S = 1_200L
        private const val KEPT_AWAKE_PCT = 50           // awake this share of the sleep so far
        const val SUMMARY_CHANNEL = "summary"
        const val ALERT_CHANNEL = "alert"
        private const val SUMMARY_ID = 2
        private const val ALERT_ID = 3
    }
}
