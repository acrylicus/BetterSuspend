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

    override fun sleep(env: Env, note: (String) -> Unit): String? {
        if (listed(env)) return null
        note("added")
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
    /** [atSleep]: the apps on screen when the screen went off, also never closed. */
    fun close(env: Env, cfg: Config, atSleep: List<String> = emptyList()): List<String> {
        if (cfg.closeApps.isEmpty()) return emptyList()
        val onScreen = OnScreen.apps(env) + atSleep
        val closed = mutableListOf<String>()
        for (pkg in cfg.closeApps.sorted()) {
            if (pkg in onScreen) continue
            if (env.sh("pidof $pkg >/dev/null || dumpsys activity services $pkg | grep -q ServiceRecord").ok
                && env.sh("am force-stop $pkg").ok) closed += InstalledApps.label(env.context, pkg)
        }
        return closed
    }
}

/**
 * How often the Thor woke while asleep, and why. The count comes from the kernel's own suspend
 * statistics (/sys/power/suspend_stats: successful suspends, and attempts that something blocked);
 * the reasons from the wake-up counts of the kernel wake-up sources in Android's suspend service
 * (dumpsys suspend_control_internal). Both are read at sleep and wake and subtracted. Android's
 * batterystats wake-up reasons are not used: on the Thor they stop updating.
 */
object Wakeups {
    data class Snapshot(val resumes: Int, val failed: Int, val sources: Map<String, Int>)
    data class Result(val wakes: Int, val reasons: List<String>, val blocked: Int)

    fun snapshot(env: Env): Snapshot? {
        val out = env.sh("cat /sys/power/suspend_stats/success /sys/power/suspend_stats/fail; dumpsys suspend_control_internal | grep '| Kernel '")
        val lines = out.text.lines()
        val resumes = lines.getOrNull(0)?.trim()?.toIntOrNull() ?: return null
        val failed = lines.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
        val sources = HashMap<String, Int>()
        for (l in lines.drop(2)) {
            // | NAME | PID | TYPE | STATUS | ACTIVE COUNT | TOTAL TIME | MAX TIME | EVENT COUNT | WAKEUP COUNT | ...
            val c = l.split('|').map { it.trim() }
            if (c.size < 10 || c[3] != "Kernel") continue
            val n = c[9].toIntOrNull() ?: continue
            sources.merge(c[1].ifEmpty { "unnamed" }, n, Int::plus)  // names repeat ([timerfd]): add them up; one has none
        }
        return Snapshot(resumes, failed, sources)
    }

    fun since(before: Snapshot?, after: Snapshot?): Result? {
        if (before == null || after == null || after.resumes < before.resumes) return null
        val diff = HashMap<String, Int>()
        for ((name, n) in after.sources) {
            val d = n - (before.sources[name] ?: 0)
            if (d > 0) diff.merge(friendly(name), d, Int::plus)
        }
        val top = diff.entries.sortedByDescending { it.value }.take(3).map { "${it.key} ${it.value}" }
        return Result(after.resumes - before.resumes, top, (after.failed - before.failed).coerceAtLeast(0))
    }

    /** A rough plain name for a kernel wake-up source; the raw one when it isn't recognised. */
    fun friendly(raw: String): String {
        val r = raw.lowercase()
        return when {
            "timerfd" in r -> "timers"
            "rtc" in r || "alarm" in r -> "alarm"
            "wlan" in r || "cnss" in r || "wifi" in r || "rx_wakelock" in r || "pcie" in r -> "Wi-Fi"
            "bluetooth" in r || r.startsWith("bt_") -> "Bluetooth"
            "pwrkey" in r || "power_key" in r -> "power button"
            "hall" in r -> "lid"
            "charger" in r || "battery" in r || "usb" in r || "ucsi" in r || "psy" in r -> "charger"
            "modem" in r || "glink" in r || "qrtr" in r || "smd" in r || "mpss" in r -> "modem"
            "gh_vcpu" in r -> "system"
            else -> raw.removePrefix("[").removeSuffix("]").take(24)
        }
    }
}

/**
 * Which apps woke it: Android's alarm statistics count, per app, the alarms that woke the device
 * ("u0a68:com.google.android.gms +3s520ms running, 120 wakeups:"). Read at sleep and wake and
 * subtracted, so the timers in [Wakeups] get names.
 */
object AlarmWakes {
    private val HEAD = Regex("""^\s*(?:u\d+a\d+|u\d+s\d+|\d+):(\S+) \+\S+ running, (\d+) wakeups:""")

    fun snapshot(env: Env): Map<String, Int>? {
        val out = env.sh("dumpsys alarm | grep -E ' running, [0-9]+ wakeups:'")
        if (out.text.isBlank()) return null
        val m = HashMap<String, Int>()
        out.text.lineSequence().mapNotNull { HEAD.find(it) }.forEach { m.merge(it.groupValues[1], it.groupValues[2].toInt(), Int::plus) }
        return m
    }

    /** The top apps by alarm wake-ups since [before], as "Google Play services 18". */
    fun since(c: Context, before: Map<String, Int>?, after: Map<String, Int>?): List<String> {
        if (before == null || after == null) return emptyList()
        return after.mapNotNull { (pkg, n) -> (n - (before[pkg] ?: 0)).takeIf { it > 0 }?.let { pkg to it } }
            .sortedByDescending { it.second }.take(3)
            .map { (pkg, n) -> "${if (pkg == "android") "Android system" else InstalledApps.label(c, pkg)} $n" }
    }
}
