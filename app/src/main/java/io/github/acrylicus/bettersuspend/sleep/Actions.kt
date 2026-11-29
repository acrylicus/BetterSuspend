package io.github.acrylicus.bettersuspend.sleep

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import io.github.acrylicus.bettersuspend.data.Config
import io.github.acrylicus.bettersuspend.root.Out
import io.github.acrylicus.bettersuspend.root.shq
import java.util.Calendar

/** What an action needs: the app context and a root/adb shell. */
class Env(val context: Context, val sh: (String) -> Out)

/**
 * One thing changed while the Thor sleeps. [sleep] returns the state to put back if it changed
 * something (kept in the Ledger), or null if there was nothing to do; [wake] puts back exactly that.
 */
interface SleepAction {
    val id: String
    val label: String
    /** How the change reads in the log ("Wi-Fi off", "Tailscale paused"). */
    val asleep: String get() = "$label paused"
    fun wanted(cfg: Config): Boolean
    fun sleep(env: Env): String?
    fun wake(env: Env, before: String)
}

object WifiAction : SleepAction {
    override val id = "wifi"
    override val label = "Wi-Fi"
    override val asleep = "Wi-Fi off"
    override fun wanted(cfg: Config) = cfg.sleepWifi
    private fun on(env: Env) = env.sh("cmd wifi status").text.lineSequence().firstOrNull()?.contains("enabled") == true
    override fun sleep(env: Env): String? {
        if (!on(env)) return null
        return if (env.sh("svc wifi disable").ok) "on" else null
    }
    override fun wake(env: Env, before: String) {
        if (before == "on" && !on(env)) env.sh("svc wifi enable")
    }
}

object BluetoothAction : SleepAction {
    override val id = "bluetooth"
    override val label = "Bluetooth"
    override val asleep = "Bluetooth off"
    override fun wanted(cfg: Config) = cfg.sleepBluetooth
    private fun on(env: Env) = env.sh("settings get global bluetooth_on").text.trim() == "1"
    override fun sleep(env: Env): String? {
        if (!on(env)) return null
        return if (env.sh("cmd bluetooth_manager disable || svc bluetooth disable").ok) "on" else null
    }
    override fun wake(env: Env, before: String) {
        if (before == "on" && !on(env)) env.sh("cmd bluetooth_manager enable || svc bluetooth enable")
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
    override fun sleep(env: Env): String? {
        if (on(env)) return null
        val prev = env.sh("settings get global $KEY").text.trim().ifEmpty { "null" }
        val next = if (prev == "null") NO_NIGHT else if (prev.contains("enable_night_mode=")) prev.replace(Regex("enable_night_mode=\\w+"), NO_NIGHT) else "$prev,$NO_NIGHT"
        if (!env.sh("settings put global $KEY ${shq(next)}").ok) return null
        if (!env.sh("cmd power set-mode 1").ok) { restore(env, prev); return null }
        return prev
    }
    // Only turned off again if it is still on: the user may have changed it in the meantime.
    override fun wake(env: Env, before: String) {
        if (on(env)) env.sh("cmd power set-mode 0")
        restore(env, before)
    }
    private fun restore(env: Env, prev: String) {
        // 0.4 dev builds stored "off" here, before the constants were kept
        if (prev == "null" || prev == "off") env.sh("settings delete global $KEY") else env.sh("settings put global $KEY ${shq(prev)}")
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
            cfg.onlyWithSaver && !saver -> "Battery Saver is off"
            cfg.schedule && !inWindow(cfg.scheduleFrom, cfg.scheduleTo) -> "outside the schedule"
            else -> null
        }
    }

    fun inWindow(from: Int, to: Int, now: Calendar = Calendar.getInstance()): Boolean {
        val m = now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
        return if (from <= to) m in from until to else m >= from || m < to
    }
}
