package io.github.acrylicus.bettersuspend.sleep

import android.os.Process

/**
 * What is keeping the CPU awake while the Thor is asleep: the partial wake locks Android's power
 * manager holds (dumpsys power), named after the app they work for. A game or emulator that keeps
 * its sound output running, even silence, makes the audio service hold "AudioMix" for it for as
 * long as it runs, and Doze can't drop that lock because it belongs to the audio service, not to
 * the app. An app with a foreground service keeps its own wake locks through Doze too. When no
 * wake lock explains it, the active kernel and native wake-up sources are named.
 */
object KeptAwake {
    // PARTIAL_WAKE_LOCK              'AudioMix' ACQ=-1h2m3s LONG (uid=1041 pid=1234 ws=WorkSource{10123})
    private val LOCK = Regex("""^\s*PARTIAL_WAKE_LOCK\s+'([^']*)'(.*?)\(uid=(\d+)(?: pid=\d+)?(?: ws=WorkSource\{([^}]*)\})?""")
    private val ACQ = Regex("""ACQ=-(\S+)""")
    private const val LONG_MS = 60_000L
    private const val AUDIO_MS = 5_000L   // sound still running minutes into a sleep is already telling

    data class Holder(val tag: String, val uids: List<Int>, val long: Boolean) {
        val sound get() = tag.startsWith("Audio")
    }

    /**
     * One thing holding the CPU awake. [pkg] is set for an installed app (something that could be
     * closed); [sound]: it is the app's sound output that holds it; [playing]: the app has a media
     * session that is playing, so someone is most likely listening on purpose.
     */
    data class Culprit(val name: String, val pkg: String? = null, val sound: Boolean = false, val playing: Boolean = false) {
        val text get() = when {
            playing -> "$name (playing media)"
            sound -> "$name (sound)"
            else -> name
        }
    }

    /** What is holding the CPU awake now. */
    fun now(env: Env): List<Culprit> {
        val locks = parse(env.sh("dumpsys power | sed -n '/^Wake Locks:/,/^\$/p'").text)
        val held = culprits(locks, who = { app(env, it) })
        if (held.isEmpty()) return sources(env.sh("dumpsys suspend_control_internal | grep ' Active '").text).map { Culprit(it) }
        if (held.none { it.sound && it.pkg != null }) return held.map { it.culprit }
        val playing = playingUids(env.sh("dumpsys media_session").text)
        return held.map { if (it.sound && it.uid in playing) it.culprit.copy(playing = true) else it.culprit }
    }

    fun parse(text: String): List<Holder> = text.lineSequence().mapNotNull { l ->
        val m = LOCK.find(l) ?: return@mapNotNull null
        val flags = m.groupValues[2]
        if ("DISABLED" in flags) return@mapNotNull null  // Doze already ignores it
        val ws = m.groupValues[4].split(',').mapNotNull { it.trim().substringBefore(' ').toIntOrNull() }
        val held = ACQ.find(flags)?.groupValues?.get(1)?.let(::durationMs) ?: 0L
        val tag = m.groupValues[1]
        Holder(tag, ws.ifEmpty { listOf(m.groupValues[3].toInt()) }, " LONG" in flags || held >= (if (tag.startsWith("Audio")) AUDIO_MS else LONG_MS))
    }.toList()

    /** A culprit with the uid it came from (needed to match media sessions). */
    data class Found(val uid: Int, val culprit: Culprit) {
        val sound get() = culprit.sound
        val pkg get() = culprit.pkg
    }

    /**
     * The long-held locks by who they work for; BetterSuspend's own are left out. [who] gives an
     * app uid's package and label, or null if it isn't known.
     */
    fun culprits(locks: List<Holder>, self: Int = Process.myUid(), who: (Int) -> Pair<String, String>?): List<Found> =
        locks.filter { it.long }.flatMap { h ->
            h.uids.filter { it != self }.map { uid ->
                if (uid % 100_000 < 10_000) Found(uid, Culprit(if (h.sound) "Android system" else "Android system: ${h.tag.take(32)}", sound = h.sound))
                else who(uid).let { Found(uid, Culprit(it?.second ?: "app $uid", it?.first, h.sound)) }
            }
        }.distinctBy { it.culprit }

    /** For tests and logs: the culprits as text. */
    fun names(locks: List<Holder>, self: Int = Process.myUid(), label: (Int) -> String): List<String> =
        culprits(locks, self) { uid -> "pkg.$uid" to label(uid) }.map { it.culprit.text }

    /**
     * The uids whose media session is playing (dumpsys media_session): each session lists
     * "ownerPid=1, ownerUid=10140, userId=0" and later "state=PlaybackState {state=3, ..."
     * (Android 14 writes "state=PLAYING(3)").
     */
    fun playingUids(text: String): Set<Int> {
        val out = HashSet<Int>()
        var uid: Int? = null
        for (l in text.lineSequence()) {
            Regex("""ownerUid=(\d+)""").find(l)?.let { uid = it.groupValues[1].toInt() }
            if ("state=PlaybackState" in l && Regex("""\{state=(?:PLAYING\()?3\b""").containsMatchIn(l)) uid?.let { out += it }
        }
        return out
    }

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
    private fun app(env: Env, uid: Int): Pair<String, String>? {
        val pkg = env.context.packageManager.getPackagesForUid(uid)?.minOrNull()
            ?: Regex("""^package:(\S+)""", RegexOption.MULTILINE).find(env.sh("pm list packages --uid $uid").text)?.groupValues?.get(1)
        return pkg?.let { it to InstalledApps.label(env.context, it) }
    }
}

/**
 * Follows the apps that keep the Thor awake through one sleep, and says when to warn about one
 * and when to close it. Only the bookkeeping, so it can be tested: the engine decides which apps
 * may be acted on at all, and does the telling and the closing. Times are on the clock that
 * only counts while the CPU is awake, so "5 minutes" is 5 minutes of being kept awake.
 */
class KeptAwakeWatch(private val warnAfterMin: Int = 5, private val soonS: Long = 300) {
    /**
     * [warn]: apps to warn about now, each with the minutes after which it will be closed (or
     * null); [close]: apps to close now, with how long they kept it awake; [nextS]: when to look
     * again, in seconds, while there is still something to wait for.
     */
    data class Verdict(val warn: List<Pair<KeptAwake.Culprit, Int?>>, val close: List<Pair<KeptAwake.Culprit, Int>>, val nextS: Long?)

    private val since = HashMap<String, Long>()  // app -> when it was first seen keeping the Thor awake
    private val warned = HashSet<String>()       // one warning a sleep for each app

    val anyWarned get() = warned.isNotEmpty()

    /** A new sleep. */
    fun reset() { since.clear(); warned.clear() }

    /** Nothing is being held awake just now: an app that starts again is timed from nothing. */
    fun letGo() = since.clear()

    /**
     * [apps] hold the CPU awake at [nowUp] (ms). [closeAfterMin] gives, for an app, the minutes
     * after which it is to be closed, or null if it never is.
     */
    fun look(apps: List<KeptAwake.Culprit>, nowUp: Long, warnOn: Boolean, closeAfterMin: (String) -> Int?): Verdict {
        since.keys.retainAll(apps.mapNotNull { it.pkg }.toSet())
        val warn = mutableListOf<Pair<KeptAwake.Culprit, Int?>>()
        val close = mutableListOf<Pair<KeptAwake.Culprit, Int>>()
        var next: Long? = null
        for (a in apps) {
            val pkg = a.pkg ?: continue
            val minutes = ((nowUp - since.getOrPut(pkg) { nowUp }) / 60_000L).toInt()
            val closeAfter = closeAfterMin(pkg)
            if (closeAfter != null && minutes >= closeAfter) { since.remove(pkg); close += a to minutes; continue }
            if (warnOn && minutes >= warnAfterMin && warned.add(pkg)) warn += a to closeAfter
            val waitingFor = listOfNotNull(closeAfter, warnAfterMin.takeIf { warnOn && pkg !in warned }).minOrNull() ?: continue
            next = minOf(next ?: soonS, ((waitingFor - minutes) * 60L).coerceIn(30L, soonS))
        }
        return Verdict(warn, close, next)
    }
}
