package io.github.acrylicus.bettersuspend.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/** Everything the user can set. Keys from 0.1–0.3 are kept, so settings survive the update. */
data class Config(
    val enabled: Boolean = false,
    val riskAck: Boolean = false,
    val setupDone: Boolean = false,
    // deep sleep (Doze)
    val forceDoze: Boolean = true,
    val graceS: Int = 10,
    val deep: Boolean = true,
    val reforce: Boolean = true,
    val blockRecompile: Boolean = true,
    val idleHours: Int = 24,
    val fwGuard: Boolean = true,
    val backend: String = "auto",
    val startAtBoot: Boolean = true,
    // while asleep
    val sleepWifi: Boolean = false,
    val sleepBluetooth: Boolean = false,
    val sleepSaver: Boolean = false,
    val sleepScan: Boolean = false,      // location and Wi-Fi/Bluetooth scanning off
    val holdGms: Boolean = false,        // Google Play services off Doze's built-in allow list
    // conditions for the while-asleep actions
    val skipCharging: Boolean = false,
    val batteryBelow: Int = 0,          // 0 = any level
    val onlyWithSaver: Boolean = false,
    val schedule: Boolean = false,
    val scheduleFrom: Int = 22 * 60,    // minutes after midnight
    val scheduleTo: Int = 7 * 60,
    // lid and dock
    val lidFalseWake: Boolean = true,
    val lidDisplaySleep: Boolean = false,
    val lidPowerSleep: Boolean = false,
    val lidChargeSeparation: Boolean = false,
    // apps
    val apps: Set<String> = emptySet(),
    val syncBefore: Boolean = false,
    val syncAfter: Boolean = false,
    val syncPeriodic: Boolean = false,
    val syncEveryH: Int = 6,
    val syncMinutes: Int = 5,
    // any installed app
    val allowApps: Set<String> = emptySet(),   // kept running through deep sleep
    val closeApps: Set<String> = emptySet(),   // force-stopped at sleep
    // after sleep, safety
    val wakeSummary: Boolean = true,
    val lowBatteryOff: Int = 0,                // power off at this level while asleep; 0 = never
    val keptAwakeClose: Int = 0,               // close an app that keeps the Thor awake this many minutes; 0 = never
    val keptAwakeWarn: Boolean = true,         // a notification, with sound, as soon as an app keeps it awake
    // misc
    val checkUpdates: Boolean = true,
) {
    // Deep Doze without the recompile block is the combination that kills suspended games.
    val useDeep get() = deep && blockRecompile
    val sleepActionsOn get() = sleepWifi || sleepBluetooth || sleepSaver || sleepScan || holdGms || apps.isNotEmpty() || closeApps.isNotEmpty()
}

class Store private constructor(private val c: Context) {
    val prefs: SharedPreferences = c.getSharedPreferences("${c.packageName}_preferences", Context.MODE_PRIVATE)
    private val _config = MutableStateFlow(read())
    val config: StateFlow<Config> = _config
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> _config.value = read() }

    init {
        prefs.registerOnSharedPreferenceChangeListener(listener)
        Sessions.migrate(this)
    }

    private fun read(): Config = with(prefs) {
        Config(
            enabled = getBoolean("enabled", false),
            riskAck = getBoolean("risk_ack", false),
            setupDone = getBoolean("setup_done", false),
            forceDoze = getBoolean("force_doze", true),
            graceS = getInt("grace_s", getInt("delay_s", 10)),
            deep = getString("depth", "deep") == "deep",
            reforce = getBoolean("reforce", true),
            blockRecompile = getBoolean("block_recompile", true),
            idleHours = getString("idle_hours", "24")?.toIntOrNull() ?: 24,
            fwGuard = getBoolean("fw_guard", true),
            backend = getString("backend", "auto") ?: "auto",
            startAtBoot = getBoolean("start_at_boot", true),
            sleepWifi = getBoolean("sleep_wifi", false),
            sleepBluetooth = getBoolean("sleep_bt", false),
            sleepSaver = getBoolean("sleep_saver", false),
            sleepScan = getBoolean("sleep_scan", false),
            holdGms = getBoolean("sleep_gms", false),
            skipCharging = getBoolean("cond_skip_charging", false),
            batteryBelow = getInt("cond_battery_below", 0),
            onlyWithSaver = getBoolean("cond_saver_only", false),
            schedule = getBoolean("cond_schedule", false),
            scheduleFrom = getInt("cond_from", 22 * 60),
            scheduleTo = getInt("cond_to", 7 * 60),
            lidFalseWake = getBoolean("lid_false_wake", true),
            lidDisplaySleep = getBoolean("lid_display_sleep", false),
            lidPowerSleep = getBoolean("lid_power_sleep", false),
            lidChargeSeparation = getBoolean("lid_charge_sep", false),
            apps = getStringSet("apps", emptySet())!!.toSet(),
            syncBefore = getBoolean("sync_before", false),
            syncAfter = getBoolean("sync_after", false),
            syncPeriodic = getBoolean("sync_periodic", false),
            syncEveryH = getInt("sync_every_h", 6),
            syncMinutes = getInt("sync_minutes", 5),
            allowApps = getStringSet("allow_apps", emptySet())!!.toSet(),
            closeApps = getStringSet("close_apps", emptySet())!!.toSet(),
            wakeSummary = getBoolean("wake_summary", true),
            lowBatteryOff = getInt("low_battery_off", 0),
            keptAwakeClose = getInt("kept_awake_close", 0),
            keptAwakeWarn = getBoolean("kept_awake_warn", true),
            checkUpdates = getBoolean("check_updates", true),
        )
    }

    fun set(key: String, value: Any) {
        prefs.edit().apply {
            when (value) {
                is Boolean -> putBoolean(key, value)
                is Int -> putInt(key, value)
                is String -> putString(key, value)
                is Set<*> -> putStringSet(key, value.map { it.toString() }.toSet())
                else -> error("unsupported $key")
            }
        }.apply()
    }

    fun setApp(id: String, on: Boolean) = set("apps", if (on) _config.value.apps + id else _config.value.apps - id)

    /** The firmware build BetterSuspend was last switched on with. */
    var build: String
        get() = prefs.getString("build", "").orEmpty()
        set(v) { prefs.edit().putString("build", v).apply() }

    var lastError: String
        get() = prefs.getString("error", "").orEmpty()
        set(v) { prefs.edit().putString("error", v).apply() }

    companion object {
        @Volatile private var instance: Store? = null
        fun of(c: Context): Store = instance ?: synchronized(this) {
            instance ?: Store(c.applicationContext).also { instance = it }
        }
    }
}

/** One screen-off period. Rates are only meaningful for sessions of 10 minutes or more. */
data class Session(
    val start: Long, val end: Long,
    val usedMah: Double,                // positive = drained
    val pctPerHour: Double?,            // null: too short, or charged
    val deepSleepPct: Int?,             // share of the time the CPU was suspended
    val charged: Boolean = false,
    val reforces: Int = 0,
    val actions: List<String> = emptyList(),
    val wakes: Int? = null,                  // times the CPU woke while asleep
    val wakeReasons: List<String> = emptyList(),  // the top few, "lid 2"
    val blocked: Int? = null,                // suspend attempts something blocked
    val blockedReasons: List<String> = emptyList(),
    val awake: Boolean = false,              // a screen-on period, not a sleep
    val appWakes: List<String> = emptyList(),  // apps whose alarms woke it, "Google Play services 18"
    val closed: List<String> = emptyList(),    // apps on screen that were closed while asleep, with why
    val keptAwake: List<String> = emptyList(), // what held the CPU awake while asleep, "Azahar (sound)"
) {
    val hours get() = (end - start) / 3_600_000.0
    fun json() = JSONObject().put("s", start).put("e", end).put("mah", usedMah)
        .put("r", pctPerHour ?: JSONObject.NULL).put("d", deepSleepPct ?: JSONObject.NULL)
        .put("c", charged).put("f", reforces).put("a", JSONArray(actions))
        .put("w", wakes ?: JSONObject.NULL).put("wr", JSONArray(wakeReasons))
        .put("b", blocked ?: JSONObject.NULL).put("br", JSONArray(blockedReasons)).put("k", awake).put("aw", JSONArray(appWakes)).put("cl", JSONArray(closed)).put("ka", JSONArray(keptAwake))

    companion object {
        /**
         * Drain in % of a full battery per hour, or null when it can't be told: charging, under
         * 10 minutes, or no reading. The battery's size comes from the charge and level at the start.
         */
        fun rate(usedMah: Double, chargeUah: Int, level: Int, hours: Double, charged: Boolean): Double? =
            if (charged || hours < 10.0 / 60 || level <= 0 || chargeUah <= 0) null
            else usedMah / (chargeUah / 1000.0 * 100 / level) * 100 / hours

        fun from(o: JSONObject) = Session(
            o.getLong("s"), o.getLong("e"), o.optDouble("mah", 0.0),
            if (o.isNull("r")) null else o.getDouble("r"),
            if (o.isNull("d")) null else o.getInt("d"),
            o.optBoolean("c"), o.optInt("f"),
            o.optJSONArray("a")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList(),
            if (o.has("w") && !o.isNull("w")) o.getInt("w") else null,
            o.optJSONArray("wr")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList(),
            if (o.has("b") && !o.isNull("b")) o.getInt("b") else null,
            o.optJSONArray("br")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList(),
            o.optBoolean("k"),
            o.optJSONArray("aw")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList(),
            o.optJSONArray("cl")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList(),
            o.optJSONArray("ka")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList(),
        )
    }
}

/** A newest-first list of periods kept in preferences. */
open class PeriodList(val key: String, private val max: Int) {
    fun all(s: Store): List<Session> {
        val a = s.prefs.array(key)
        return (0 until a.length()).mapNotNull { i -> runCatching { Session.from(a.getJSONObject(i)) }.getOrNull() }
    }

    fun add(s: Store, x: Session) {
        val list = (listOf(x) + all(s)).take(max)
        s.prefs.edit().putString(key, JSONArray(list.map { it.json() }).toString()).apply()
    }

    fun clear(s: Store) = s.prefs.edit().remove(key).apply()
}

/** Screen-on periods (playtime), for the Stats timeline. */
object AwakeSessions : PeriodList("awake_v1", 800)

object Sessions : PeriodList("sessions_v2", 600) {
    private const val KEY = "sessions_v2"

    /** Sessions long enough, not charging, with a rate: what the averages are built from. */
    fun usable(list: List<Session>) = list.filter { !it.charged && it.pctPerHour != null && it.hours >= 1 }

    /** Time-weighted drain over usable sessions. */
    fun averageRate(list: List<Session>): Double? {
        val u = usable(list)
        val h = u.sumOf { it.hours }
        return if (h <= 0) null else u.sumOf { it.hours * it.pctPerHour!! } / h
    }

    /** 0.3's text log ("20 Nov 15:57 → 20 Nov 17:03 (1.1 h): 32 mAh, 0.46 %/h") into sessions, once. */
    fun migrate(s: Store) {
        val old = s.prefs.getString("session_log", null) ?: return
        if (s.prefs.contains(KEY)) return
        val fmt = SimpleDateFormat("d MMM HH:mm yyyy", Locale.ENGLISH)
        val year = Calendar.getInstance().get(Calendar.YEAR)
        val re = Regex("""^(\d+ \w+ \d\d:\d\d) → (\d+ \w+ \d\d:\d\d) \([^)]*\): (.*)$""")
        val list = old.split('\n').mapNotNull { line ->
            val m = re.find(line.trim()) ?: return@mapNotNull null
            val start = runCatching { fmt.parse("${m.groupValues[1]} $year")!!.time }.getOrNull() ?: return@mapNotNull null
            val end = runCatching { fmt.parse("${m.groupValues[2]} $year")!!.time }.getOrNull() ?: return@mapNotNull null
            val rest = m.groupValues[3]
            val mah = Regex("""(-?\d+) mAh""").find(rest)?.groupValues?.get(1)?.toDoubleOrNull() ?: 0.0
            val rate = Regex("""(-?[\d.]+) %/h""").find(rest)?.groupValues?.get(1)?.toDoubleOrNull()
            val charged = rest.contains("charg") || mah < 0
            val reforces = Regex("""re-forced (\d+)""").find(rest)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            Session(start, end, mah, if (charged) null else rate, null, charged, reforces)
        }
        s.prefs.edit().putString(KEY, JSONArray(list.map { it.json() }).toString()).apply()
    }
}

/** What BetterSuspend did, newest first, for the in-app log and diagnostics. */
object Log {
    private const val KEY = "activity"
    private const val MAX = 300

    data class Entry(val time: Long, val text: String)

    fun add(s: Store, text: String) = synchronized(this) {
        val a = s.prefs.array(KEY)
        val out = JSONArray().put(JSONObject().put("t", System.currentTimeMillis()).put("m", text))
        for (i in 0 until minOf(a.length(), MAX - 1)) out.put(a.get(i))
        s.prefs.edit().putString(KEY, out.toString()).apply()
    }

    fun all(s: Store): List<Entry> {
        val a = s.prefs.array(KEY)
        return (0 until a.length()).mapNotNull { i -> runCatching { a.getJSONObject(i).let { o -> Entry(o.getLong("t"), o.getString("m")) } }.getOrNull() }
    }

    fun clear(s: Store) = s.prefs.edit().remove(KEY).apply()
}

/**
 * What a sleep changed and must put back, keyed by action id. Kept in preferences so a restart of
 * the app during sleep (killed, updated) still restores exactly what was changed and nothing else.
 */
object Ledger {
    private const val KEY = "ledger"

    fun get(s: Store): Map<String, String> {
        val o = s.prefs.obj(KEY)
        return o.keys().asSequence().associateWith { o.optString(it) }
    }

    fun put(s: Store, id: String, before: String) = synchronized(this) {
        val o = s.prefs.obj(KEY).put(id, before)
        s.prefs.edit().putString(KEY, o.toString()).commit()
    }

    fun remove(s: Store, id: String) = synchronized(this) {
        val o = s.prefs.obj(KEY).apply { remove(id) }
        s.prefs.edit().putString(KEY, o.toString()).commit()
    }
}

// Stored lists that can't be read (a half-written file, say) count as empty: the app must still
// start, and still put back what it can.
private fun SharedPreferences.array(key: String): JSONArray = runCatching { JSONArray(getString(key, "[]")) }.getOrElse { JSONArray() }
private fun SharedPreferences.obj(key: String): JSONObject = runCatching { JSONObject(getString(key, "{}")) }.getOrElse { JSONObject() }
