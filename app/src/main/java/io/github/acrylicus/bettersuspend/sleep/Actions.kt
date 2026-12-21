package io.github.acrylicus.bettersuspend.sleep

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import io.github.acrylicus.bettersuspend.data.Config
import io.github.acrylicus.bettersuspend.root.Out
import io.github.acrylicus.bettersuspend.root.shq
import java.util.Calendar

/** What an action needs: the app context and a root/adb shell. */
class Env(val context: Context, val sh: (String) -> Out)

/**
 * One thing changed while the Thor sleeps. [sleep] returns the state to put back if it changed
 * something (kept in the Ledger), or null if there was nothing to do; [wake] puts back exactly that.
 *
 * Just before it changes anything, [sleep] hands that state to `note`, which writes it to the
 * Ledger there and then: if the app is killed halfway through (the low-memory killer is busy
 * right after screen-off), the change is still put back on wake. So [wake] must be safe to run
 * for a change that was noted but never made.
 */
interface SleepAction {
    val id: String
    val label: String
    /** How the change reads in the log ("Wi-Fi off", "Tailscale paused"). */
    val asleep: String get() = "$label paused"
    fun wanted(cfg: Config): Boolean
    fun sleep(env: Env, note: (String) -> Unit = {}): String?
    /** False if it couldn't be put back: the Ledger keeps it and it is tried again. */
    fun wake(env: Env, before: String): Boolean
}

/** Polls [check] for up to [ms]; Wi-Fi, Bluetooth and Battery Saver change state a moment after the command. */
fun settle(ms: Long = 5_000, check: () -> Boolean): Boolean {
    val until = SystemClock.elapsedRealtime() + ms
    while (true) {
        if (check()) return true
        if (SystemClock.elapsedRealtime() >= until) return false
        Thread.sleep(250)
    }
}

object WifiAction : SleepAction {
    override val id = "wifi"
    override val label = "Wi-Fi"
    override val asleep = "Wi-Fi off"
    override fun wanted(cfg: Config) = cfg.sleepWifi
    fun on(env: Env) = env.sh("cmd wifi status").text.lineSequence().firstOrNull()?.contains("enabled") == true
    override fun sleep(env: Env, note: (String) -> Unit): String? {
        if (!on(env)) return null
        note("on")
        return if (env.sh("svc wifi disable").ok) "on" else null
    }
    override fun wake(env: Env, before: String): Boolean {
        if (before != "on" || on(env)) return true
        env.sh("svc wifi enable")
        return settle { on(env) }
    }
}

/**
 * Android switches Wireless debugging off whenever Wi-Fi goes off, and leaves it off. This changes
 * nothing at sleep: it notes that Wireless debugging was on, and switches it back on once Wi-Fi has
 * reconnected (Android refuses before that). Until then the Ledger keeps it and it is retried.
 */
object AdbWifiAction : SleepAction {
    override val id = "adbwifi"
    override val label = "Wireless debugging"
    override val asleep = ""
    private const val KEY = "adb_wifi_enabled"
    override fun wanted(cfg: Config) = cfg.sleepWifi
    override fun sleep(env: Env, note: (String) -> Unit): String? =
        if (WifiAction.on(env) && env.sh("settings get global $KEY").text.trim() == "1") "on" else null
    override fun wake(env: Env, before: String): Boolean {
        if (env.sh("settings get global $KEY").text.trim() == "1") return true
        val cm = env.context.getSystemService(ConnectivityManager::class.java)
        val wifi = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        if (!wifi) return false
        env.sh("settings put global $KEY 1")
        return settle(3_000) { env.sh("settings get global $KEY").text.trim() == "1" }
    }
}

object BluetoothAction : SleepAction {
    override val id = "bluetooth"
    override val label = "Bluetooth"
    override val asleep = "Bluetooth off"
    override fun wanted(cfg: Config) = cfg.sleepBluetooth
    // 2 = on while airplane mode is on
    private fun on(env: Env) = env.sh("settings get global bluetooth_on").text.trim().let { it == "1" || it == "2" }
    override fun sleep(env: Env, note: (String) -> Unit): String? {
        if (!on(env)) return null
        note("on")
        return if (env.sh("cmd bluetooth_manager disable || svc bluetooth disable").ok) "on" else null
    }
    override fun wake(env: Env, before: String): Boolean {
        if (before != "on" || on(env)) return true
        env.sh("cmd bluetooth_manager enable || svc bluetooth enable")
        return settle { on(env) }
    }
}

/**
 * Battery Saver also forces the dark theme, and that theme change restarts the screens of open
 * apps: on the Thor it crashed the stock launcher's recents screen, and it could restart a
 * suspended game. So while BetterSuspend has Battery Saver on, its night-mode part is switched off
 * (battery_saver_constants enable_night_mode=false) and the constants are put back on wake.
 */
object BatterySaverAction : SleepAction {
    override val id = "saver"
    override val label = "Battery Saver"
    override val asleep = "Battery Saver on"
    private const val KEY = "battery_saver_constants"
    private const val NO_NIGHT = "enable_night_mode=false"
    override fun wanted(cfg: Config) = cfg.sleepSaver
    private fun on(env: Env) = env.context.getSystemService(PowerManager::class.java).isPowerSaveMode
    override fun sleep(env: Env, note: (String) -> Unit): String? {
        if (on(env)) return null
        val read = env.sh("settings get global $KEY")
        if (!read.ok) return null  // without the old constants there is nothing safe to put back
        val prev = read.text.trim().ifEmpty { "null" }
        note(prev)
        val next = if (prev == "null") NO_NIGHT else if (prev.contains("enable_night_mode=")) prev.replace(Regex("enable_night_mode=\\w+"), NO_NIGHT) else "$prev,$NO_NIGHT"
        if (!env.sh("settings put global $KEY ${shq(next)}").ok) return null
        // Android refuses Battery Saver while plugged in, and the command still succeeds
        if (!env.sh("cmd power set-mode 1").ok || !settle(3_000) { on(env) }) { restore(env, prev); return null }
        return prev
    }
    // Only turned off again if it is still on: the user may have changed it in the meantime.
    override fun wake(env: Env, before: String): Boolean {
        if (on(env)) env.sh("cmd power set-mode 0")
        if (!settle(3_000) { !on(env) }) return false
        restore(env, before)
        return true
    }
    private fun restore(env: Env, prev: String) {
        // 0.4 dev builds stored "off" here, before the constants were kept
        if (prev == "null" || prev == "off") env.sh("settings delete global $KEY") else env.sh("settings put global $KEY ${shq(prev)}")
    }
}

/**
 * Location and background scanning. Android keeps scanning for Wi-Fi networks and Bluetooth
 * devices for location even with both switched off ("scanning always available"), and apps keep
 * asking for location; all three are switched off while asleep and put back as they were.
 */
object ScanAction : SleepAction {
    override val id = "scan"
    override val label = "Location and scanning"
    override val asleep = "location and scanning off"
    override fun wanted(cfg: Config) = cfg.sleepScan
    private fun wifiScan(env: Env) = env.sh("settings get global wifi_scan_always_enabled").text.trim() == "1"
    private fun bleScan(env: Env) = env.sh("settings get global ble_scan_always_enabled").text.trim() == "1"
    private fun location(env: Env) = env.sh("cmd location is-location-enabled").text.trim().startsWith("true")
    override fun sleep(env: Env, note: (String) -> Unit): String? {
        val was = (if (wifiScan(env)) "w" else "") + (if (bleScan(env)) "b" else "") + (if (location(env)) "l" else "")
        if (was.isEmpty()) return null
        note(was)
        var changed = ""
        if ('w' in was && env.sh("settings put global wifi_scan_always_enabled 0").ok) changed += "w"
        if ('b' in was && env.sh("settings put global ble_scan_always_enabled 0").ok) changed += "b"
        if ('l' in was && env.sh("cmd location set-location-enabled false").ok) changed += "l"
        return changed.ifEmpty { null }
    }
    override fun wake(env: Env, before: String): Boolean {
        if ('w' in before) env.sh("settings put global wifi_scan_always_enabled 1")
        if ('b' in before) env.sh("settings put global ble_scan_always_enabled 1")
        if ('l' in before) env.sh("cmd location set-location-enabled true")
        return ('w' !in before || wifiScan(env)) && ('b' !in before || bleScan(env)) && ('l' !in before || location(env))
    }
}

/**
 * Google Play services is on Doze's built-in (system) allow list, so it keeps pushing, syncing and
 * locating through deep sleep: usually Android's busiest background waker. While asleep it is
 * taken off that list (notifications then arrive on wake) and put back on wake. The allow list
 * only matters during Doze, so nothing changes while awake. Android keeps the change across a
 * reboot (it saves the list to deviceidle.xml about 5 s after each change), so powering off must
 * wait for that save after putting it back.
 */
object GmsAction : SleepAction {
    override val id = "gms"
    override val label = "Google Play services"
    override val asleep = "Play services held"
    private const val P = "com.google.android.gms"
    override fun wanted(cfg: Config) = cfg.holdGms
    private fun listed(env: Env) = env.sh("dumpsys deviceidle whitelist").text.lineSequence().any { it.startsWith("system,$P,") }
    override fun sleep(env: Env, note: (String) -> Unit): String? {
        if (!listed(env)) return null
        note("listed")
        env.sh("dumpsys deviceidle sys-whitelist -$P >/dev/null")
        return if (!listed(env)) "listed" else null
    }
    override fun wake(env: Env, before: String): Boolean {
        if (!listed(env)) env.sh("dumpsys deviceidle sys-whitelist +$P >/dev/null")
        return listed(env)
    }

    /** Puts Play services back on the list if it is missing. True if it was, and is back. */
    fun heal(env: Env): Boolean {
        val list = env.sh("dumpsys deviceidle whitelist")
        // no answer is not "missing"
        if (!list.ok || list.text.isBlank() || list.text.lineSequence().any { it.startsWith("system,$P,") }) return false
        env.sh("dumpsys deviceidle sys-whitelist +$P >/dev/null")
        return listed(env)
    }
}

object Conditions {
    /** Why the while-asleep actions should not run now, or null if they may. */
    fun blocked(cfg: Config, c: Context): String? {
        val battery = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        val level = c.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val saver = c.getSystemService(PowerManager::class.java).isPowerSaveMode
        return when {
            cfg.skipCharging && plugged -> "charging"
            cfg.batteryBelow in 1..99 && level > cfg.batteryBelow -> "battery above ${cfg.batteryBelow}%"
            cfg.onlyWithSaver && !cfg.sleepSaver && !saver -> "Battery Saver is off"
            cfg.schedule && !inWindow(cfg.scheduleFrom, cfg.scheduleTo) -> "outside the schedule"
            else -> null
        }
    }

    fun inWindow(from: Int, to: Int, now: Calendar = Calendar.getInstance()): Boolean {
        val m = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        return when {
            from == to -> true  // a window from a time to the same time is all day
            from < to -> m in from until to
            else -> m >= from || m < to
        }
    }
}
