package io.github.acrylicus.bettersuspend.sleep

import android.os.Process

/**
 * What is keeping the CPU awake while the Thor is asleep: the partial wake locks Android's power
 * manager holds (dumpsys power), named after the app they work for. A game or emulator that keeps
 * its sound output running, even silence, makes the audio service hold "AudioMix" for it for as
 * long as it runs, and Doze can't drop that lock because it belongs to the audio service, not to
 * the app. When no wake lock explains it, the active kernel and native wake-up sources are named.
 */
object KeptAwake {
    // PARTIAL_WAKE_LOCK              'AudioMix' ACQ=-1h2m3s LONG (uid=1041 pid=1234 ws=WorkSource{10123})
    private val LOCK = Regex("""^\s*PARTIAL_WAKE_LOCK\s+'([^']*)'(.*?)\(uid=(\d+)(?: pid=\d+)?(?: ws=WorkSource\{([^}]*)\})?""")
    private val ACQ = Regex("""ACQ=-(\S+)""")
    private const val LONG_MS = 60_000L

    data class Holder(val tag: String, val uids: List<Int>, val long: Boolean)

    /** Names for what is holding the CPU awake now, as "Azahar (sound)". */
    fun now(env: Env): List<String> {
        val locks = parse(env.sh("dumpsys power | sed -n '/^Wake Locks:/,/^\$/p'").text)
        val names = names(locks) { appName(env, it) }
        if (names.isNotEmpty()) return names
        return sources(env.sh("dumpsys suspend_control_internal | grep ' Active '").text)
    }

    fun parse(text: String): List<Holder> = text.lineSequence().mapNotNull { l ->
        val m = LOCK.find(l) ?: return@mapNotNull null
        val flags = m.groupValues[2]
        if ("DISABLED" in flags) return@mapNotNull null  // Doze already ignores it
        val ws = m.groupValues[4].split(',').mapNotNull { it.trim().substringBefore(' ').toIntOrNull() }
        val held = ACQ.find(flags)?.groupValues?.get(1)?.let(::durationMs) ?: 0L
        Holder(m.groupValues[1], ws.ifEmpty { listOf(m.groupValues[3].toInt()) }, " LONG" in flags || held >= LONG_MS)
    }.toList()

    /** The long-held locks by who they work for; BetterSuspend's own are left out. */
    fun names(locks: List<Holder>, self: Int = Process.myUid(), label: (Int) -> String): List<String> =
        locks.filter { it.long }.flatMap { h ->
            h.uids.filter { it != self }.map { uid ->
                val who = if (uid % 100_000 < 10_000) "Android system" else label(uid)
                when {
                    h.tag.startsWith("Audio") -> "$who (sound)"
                    who == "Android system" -> "$who: ${h.tag.take(32)}"
                    else -> who
                }
            }
        }.distinct()

    /**
     * Active rows of the suspend service's table that aren't the power manager's own (those only
     * stand for the wake locks above):
     * | NAME | PID | TYPE | STATUS | ACTIVE COUNT | ...
     */
    fun sources(text: String): List<String> = text.lineSequence().mapNotNull { l ->
        val c = l.split('|').map { it.trim() }
        if (c.size < 6 || c[4] != "Active") return@mapNotNull null
        val name = c[1].ifEmpty { "unnamed" }
        if (name.startsWith("PowerManager")) return@mapNotNull null
        "${c[3].lowercase()}: ${Wakeups.friendly(name)}"
    }.distinct().take(3).toList()

    /** "1h2m3s450ms" as milliseconds. */
    fun durationMs(s: String): Long = Regex("""(\d+)(ms|d|h|m|s)""").findAll(s).sumOf { m ->
        val n = m.groupValues[1].toLong()
        when (m.groupValues[2]) {
            "d" -> n * 86_400_000L
            "h" -> n * 3_600_000L
            "m" -> n * 60_000L
            "s" -> n * 1_000L
            else -> n
        }
    }

    /** Apps without a launcher icon are hidden from BetterSuspend's package manager: ask the shell. */
    private fun appName(env: Env, uid: Int): String {
        val pkg = env.context.packageManager.getPackagesForUid(uid)?.minOrNull()
            ?: Regex("""^package:(\S+)""", RegexOption.MULTILINE).find(env.sh("pm list packages --uid $uid").text)?.groupValues?.get(1)
        return pkg?.let { InstalledApps.label(env.context, it) } ?: "app $uid"
    }
}
