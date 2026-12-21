package io.github.acrylicus.bettersuspend.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * The sleep in progress, kept in preferences. BetterSuspend can be killed mid-sleep (it then
 * carries on from here instead of starting to count again), and the Thor can switch off or
 * restart mid-sleep: without this, a night would vanish from Stats exactly when something went
 * wrong. [boot] tells the two apart. The "seen" values are the last time the engine looked while
 * still asleep (every couple of hours), which is as far as an unseen ending can be logged.
 */
data class OpenSleep(
    val boot: Int,
    val night: Long,                 // when the whole sleep began; [start] is the current stretch
    val start: Long, val realtime: Long, val uptime: Long,
    val charge: Int, val level: Int, val plugged: Boolean,
    val actions: List<String>, val kept: List<String>, val reforces: Int,
    // kernel wake-up and per-app alarm counts at the start, to subtract at the end
    val resumes: Int?, val failed: Int?, val sources: Map<String, Int>?, val alarms: Map<String, Int>?,
    val screen: List<String>,        // the apps on the screens when it began, to say which were closed
    val seenWall: Long, val seenRealtime: Long, val seenUptime: Long, val seenCharge: Int, val seenLevel: Int,
) {
    fun json(): JSONObject = JSONObject()
        .put("boot", boot).put("night", night).put("start", start).put("rt", realtime).put("up", uptime)
        .put("charge", charge).put("level", level).put("plugged", plugged)
        .put("actions", JSONArray(actions)).put("kept", JSONArray(kept)).put("reforces", reforces)
        .put("resumes", resumes ?: JSONObject.NULL).put("failed", failed ?: JSONObject.NULL)
        .put("sources", sources?.let { JSONObject(it) } ?: JSONObject.NULL)
        .put("alarms", alarms?.let { JSONObject(it) } ?: JSONObject.NULL).put("screen", JSONArray(screen))
        .put("sWall", seenWall).put("sRt", seenRealtime).put("sUp", seenUptime).put("sCharge", seenCharge).put("sLevel", seenLevel)

    /**
     * The sleep up to the last look, for one whose end nobody saw. Null if it was never looked at
     * again after it began: there is nothing to say about it then.
     */
    fun toSession(): Session? {
        val real = seenRealtime - realtime
        if (real < 60_000) return null
        val hours = real / 3_600_000.0
        val used = (charge - seenCharge) / 1000.0
        val charged = plugged || used < 0
        val deep = ((real - (seenUptime - uptime)) * 100 / real).toInt().coerceIn(0, 100)
        return Session(start, start + real, used, Session.rate(used, charge, level, hours, charged), deep, charged, reforces, actions, keptAwake = kept)
    }

    companion object {
        private const val KEY = "open_sleep"

        fun load(s: Store): OpenSleep? = runCatching {
            val o = JSONObject(s.prefs.getString(KEY, null) ?: return null)
            fun strings(k: String) = o.optJSONArray(k)?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()
            fun counts(k: String) = o.optJSONObject(k)?.let { m -> m.keys().asSequence().associateWith { m.getInt(it) } }
            OpenSleep(
                o.getInt("boot"), o.getLong("night"), o.getLong("start"), o.getLong("rt"), o.getLong("up"),
                o.getInt("charge"), o.getInt("level"), o.getBoolean("plugged"),
                strings("actions"), strings("kept"), o.optInt("reforces"),
                if (o.isNull("resumes")) null else o.getInt("resumes"), if (o.isNull("failed")) null else o.getInt("failed"),
                counts("sources"), counts("alarms"), strings("screen"),
                o.getLong("sWall"), o.getLong("sRt"), o.getLong("sUp"), o.getInt("sCharge"), o.getInt("sLevel"),
            )
        }.getOrNull()

        // commit, not apply: this is for the times the process doesn't get to finish
        fun save(s: Store, x: OpenSleep) { s.prefs.edit().putString(KEY, x.json().toString()).commit() }
        fun clear(s: Store) { s.prefs.edit().remove(KEY).commit() }
    }
}
