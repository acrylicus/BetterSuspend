package io.github.acrylicus.bettersuspend.sleep

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import io.github.acrylicus.bettersuspend.data.Config

/**
 * Keeps one installed app running through deep sleep by putting it on Android's battery
 * optimisation allow list (Doze exempts those from its limits), and takes it off again on wake.
 * An app the user had already exempted is left alone, so their own exemption survives.
 */
class AllowAction(private val pkg: String) : SleepAction {
    override val id = "$PREFIX$pkg"
    override val label = ""      // put back quietly: one log line per app would be noise
    override val asleep = ""
    override fun wanted(cfg: Config) = pkg in cfg.allowApps

    private fun listed(env: Env) = env.sh("dumpsys deviceidle whitelist").text.lineSequence()
        .any { it.split(',').getOrNull(1)?.trim() == pkg }

    override fun sleep(env: Env): String? {
        if (listed(env)) return null
        return if (env.sh("dumpsys deviceidle whitelist +$pkg >/dev/null").ok && listed(env)) "added" else null
    }

    override fun wake(env: Env, before: String): Boolean {
        env.sh("dumpsys deviceidle whitelist -$pkg >/dev/null")
        return !listed(env)
    }

    companion object {
        const val PREFIX = "allow:"
        fun all(cfg: Config) = cfg.allowApps.sorted().map { AllowAction(it) }
    }
}

/** Installed apps a person can pick from: everything with a launcher icon, minus BetterSuspend. */
object InstalledApps {
    data class App(val pkg: String, val label: String)

    fun list(c: Context): List<App> {
        val pm = c.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { it != c.packageName }
            .map { App(it, label(c, it)) }
            .sortedBy { it.label.lowercase() }
    }

    fun label(c: Context, pkg: String): String = runCatching {
        val pm = c.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))).toString()
    }.getOrDefault(pkg)
}

/**
 * Force-stops the chosen apps when the Thor goes to sleep. They stay stopped until opened again,
 * which is the only thing that halts an app's own background service. Whatever is on screen
 * (the suspended game, on either display) is never closed.
 */
object AppCloser {
    fun close(env: Env, cfg: Config): List<String> {
        if (cfg.closeApps.isEmpty()) return emptyList()
        val onScreen = env.sh("dumpsys activity activities | grep -E 'ResumedActivity|mFocusedApp'").text
        val closed = mutableListOf<String>()
        for (pkg in cfg.closeApps.sorted()) {
            if (onScreen.contains("$pkg/")) continue
            if (env.sh("pidof $pkg >/dev/null || dumpsys activity services $pkg | grep -q ServiceRecord").ok
                && env.sh("am force-stop $pkg").ok) closed += InstalledApps.label(env.context, pkg)
        }
        return closed
    }
}

/**
 * How often the CPU woke while asleep, and why: Android's own counts of kernel wake-up reasons
 * (dumpsys batterystats, "All wakeup reasons"), read at sleep and wake and subtracted.
 */
object Wakeups {
    private val LINE = Regex("""Wakeup reason (.+?): .*\((\d+) times?\)""")

    fun snapshot(env: Env): Map<String, Int>? {
        val out = env.sh("dumpsys batterystats | grep 'Wakeup reason '")
        if (!out.ok) return null
        return out.text.lineSequence().mapNotNull { LINE.find(it) }
            .associate { it.groupValues[1].trim() to it.groupValues[2].toInt() }
    }

    /** Total wake-ups and the top reasons in plain words ("Wi-Fi 8"), or null if not readable. */
    fun since(before: Map<String, Int>?, after: Map<String, Int>?): Pair<Int, List<String>>? {
        if (before == null || after == null) return null
        val diff = HashMap<String, Int>()
        for ((reason, n) in after) {
            val d = n - (before[reason] ?: 0)
            if (d > 0) diff.merge(friendly(reason), d, Int::plus)
        }
        if (after.values.sum() < before.values.sum()) return null  // the counters were reset meanwhile
        return diff.values.sum() to diff.entries.sortedByDescending { it.value }.take(3).map { "${it.key} ${it.value}" }
    }

    /** A rough plain name for a kernel wake-up reason; the raw one when it isn't recognised. */
    fun friendly(raw: String): String {
        val r = raw.lowercase()
        return when {
            "rtc" in r || "alarm" in r -> "alarm"
            "wlan" in r || "cnss" in r || "wifi" in r -> "Wi-Fi"
            "pwrkey" in r || "power_key" in r -> "power button"
            "hall" in r || "lid" in r -> "lid"
            "usb" in r || "charger" in r || "chg" in r || "pmic" in r || "battery" in r -> "charger/battery"
            "bt" in r.split(Regex("[^a-z]")) || "bluetooth" in r -> "Bluetooth"
            "modem" in r || "glink" in r || "smd" in r || "mpss" in r -> "modem/radio"
            "touch" in r || "gpio" in r || "key" in r -> "buttons"
            else -> raw.substringAfterLast(':').trim().take(24).ifEmpty { raw.take(24) }
        }
    }
}
