package io.github.acrylicus.bettersuspend.sleep

import io.github.acrylicus.bettersuspend.data.Config
import io.github.acrylicus.bettersuspend.root.shq
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * AYN's "Clean process when standby" (Odin Settings, off by default). With it on, Odin Settings
 * sets an alarm when the screen goes off and, after the chosen delay, force-stops every running
 * app except system apps, the keyboard, the packages on its ignore list and, unless "Allow clean
 * foreground process" is on, the app it takes to be in front. It finds that app among the visible
 * screens; with the screen off nothing is visible, so it falls back to the most recent task, which
 * on the Thor's two screens isn't always the game. The alarm belongs to the system, so deep sleep
 * doesn't hold it back. A force-stopped app stays closed until it is opened again: the suspended
 * game is gone, and BetterSuspend itself would stop in the middle of the sleep.
 *
 * BetterSuspend keeps itself on the ignore list while it is switched on (DozeGate), and while the
 * Thor sleeps [CleanGuardAction] adds the apps on screen and the apps kept running.
 */
object AynClean {
    const val ON = "auto_clean_processes"
    const val DELAY = "auto_clean_processes_delay"
    const val FOREGROUND = "allow_clean_foreground_process"
    const val IGNORED = "auto_clean_ignored_packages"

    fun list(env: Env): List<String> = parseList(env.sh("settings get system $IGNORED").text)

    fun parseList(raw: String): List<String> = raw.trim().takeUnless { it.isEmpty() || it == "null" }
        ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()

    fun write(env: Env, pkgs: List<String>): Boolean =
        if (pkgs.isEmpty()) env.sh("settings delete system $IGNORED").ok
        else env.sh("settings put system $IGNORED ${shq(pkgs.distinct().joinToString(","))}").ok
}

/**
 * Puts [keep] on AYN's standby clean-up ignore list for the sleep, if that clean-up is on, and
 * takes off again on wake only what it added: anything already listed stays.
 */
class CleanGuardAction(private val keep: Collection<String>) : SleepAction {
    override val id = ID
    override val label = "AYN clean-up list"
    override val asleep = ""
    override fun wanted(cfg: Config) = true

    override fun sleep(env: Env, note: (String) -> Unit): String? {
        if (keep.isEmpty()) return null
        if (env.sh("settings get system ${AynClean.ON}").text.trim() != "1") return null
        val cur = AynClean.list(env)
        val add = keep.filter { it !in cur }.distinct()
        if (add.isEmpty()) return null
        note(add.joinToString(","))
        return if (AynClean.write(env, cur + add)) add.joinToString(",") else null
    }

    override fun wake(env: Env, before: String): Boolean {
        val ours = before.split(',').filter { it.isNotBlank() }.toSet()
        return AynClean.write(env, AynClean.list(env).filter { it !in ours })
    }

    companion object { const val ID = "aynclean" }
}

/** The apps on the Thor's screens: each display's resumed or focused activity. */
object OnScreen {
    fun apps(env: Env): List<String> = parse(
        env.sh("dumpsys activity activities | grep -E 'ResumedActivity|mFocusedApp'; dumpsys window displays | grep 'mFocusedApp='").text
    )

    fun parse(text: String): List<String> =
        Regex("""\bu\d+ ([A-Za-z][\w.]*)/""").findAll(text).map { it.groupValues[1] }.distinct().toList()
}

/**
 * Why an app's processes ended, from Android's own record (dumpsys activity exit-info), in plain
 * words: used to tell the user when the game on screen was closed while the Thor slept.
 */
object ExitReasons {
    data class Exit(val time: Long, val process: String, val reason: String, val subreason: String, val description: String, val status: Int)

    /** The most recent end of one of [pkg]'s processes after [since] (ms), or null. */
    fun since(env: Env, pkg: String, since: Long): String? {
        val e = parse(env.sh("dumpsys activity exit-info $pkg").text).filter { it.time >= since }
            .sortedWith(compareByDescending<Exit> { it.process == pkg }.thenByDescending { it.time }).firstOrNull() ?: return null
        return describe(e) { pid -> env.sh("tr '\\0' ' ' < /proc/$pid/cmdline").text.trim().substringBefore(' ').ifEmpty { null } }
    }

    private val fmt get() = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    fun parse(text: String): List<Exit> = text.split("ApplicationExitInfo #").drop(1).mapNotNull { b ->
        val time = Regex("""timestamp=(\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3})""").find(b)?.groupValues?.get(1)
            ?.let { runCatching { fmt.parse(it)?.time }.getOrNull() } ?: return@mapNotNull null
        Exit(
            time,
            Regex("""process=(\S+)""").find(b)?.groupValues?.get(1).orEmpty(),
            Regex("""\breason=\d+ \((.+?)\) subreason=""").find(b)?.groupValues?.get(1).orEmpty(),
            Regex("""subreason=\d+ \((.+?)\) status=""").find(b)?.groupValues?.get(1).orEmpty(),
            Regex("""description=(.*)""").find(b)?.groupValues?.get(1)?.substringBefore(" state=")?.trim()?.takeUnless { it == "null" }.orEmpty(),
            Regex("""status=(-?\d+)""").find(b)?.groupValues?.get(1)?.toIntOrNull() ?: 0,
        )
    }

    /** [who] turns a pid into its process name, to name what force-stopped the app. */
    fun describe(e: Exit, who: (String) -> String?): String = describe(e.reason.replace('_', ' '), e, who)

    // Firmwares spell the reasons "LOW_MEMORY" or "LOW MEMORY"; [r] has spaces.
    private fun describe(r: String, e: Exit, who: (String) -> String?): String = when {
        r.startsWith("USER REQUESTED") || r.startsWith("USER STOPPED") -> {
            val pid = Regex("""from pid (\d+)""").find(e.description)?.groupValues?.get(1)
            when (val by = pid?.let(who)) {
                null -> when {
                    e.description.contains("remove task") -> "it was swiped away"
                    e.description.contains("installPackage") -> "it was updated"
                    else -> "it was force-stopped"
                }
                "com.odin.settings" -> "AYN's \"Clean process when standby\" force-stopped it"
                "com.odin.gameassistant" -> "AYN Game Assistant's app cleaning force-stopped it"
                "io.github.acrylicus.bettersuspend" -> "BetterSuspend closed it (Close while asleep)"
                else -> "$by force-stopped it"
            }
        }
        r.startsWith("LOW MEMORY") -> "Android's low-memory killer closed it"
        r.startsWith("APP CRASH") -> "it crashed"
        r.startsWith("ANR") -> "it stopped responding"
        r.startsWith("EXCESSIVE") -> "Android closed it for using too much power in the background"
        r.startsWith("FREEZER") -> "Android's app freezer closed it"
        r.startsWith("EXIT SELF") -> "it closed itself"
        r.startsWith("SIGNALED") -> "it was killed (signal ${e.status})"
        r.startsWith("PACKAGE") -> "it was updated or changed"
        r.startsWith("OTHER KILLS BY SYSTEM") -> "Android closed it" + if (e.subreason.isNotBlank() && e.subreason != "UNKNOWN") " (${e.subreason.lowercase()})" else ""
        else -> listOf(r.lowercase(), e.description).filter { it.isNotBlank() }.joinToString(": ").ifEmpty { "unknown reason" }
    }
}
