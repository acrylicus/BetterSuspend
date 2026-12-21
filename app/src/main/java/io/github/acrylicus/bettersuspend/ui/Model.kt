package io.github.acrylicus.bettersuspend.ui

import android.app.ActivityManager
import android.app.Application
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.acrylicus.bettersuspend.BuildConfig
import io.github.acrylicus.bettersuspend.data.AwakeSessions
import io.github.acrylicus.bettersuspend.data.Config
import io.github.acrylicus.bettersuspend.data.Ledger
import io.github.acrylicus.bettersuspend.data.Log
import io.github.acrylicus.bettersuspend.data.Session
import io.github.acrylicus.bettersuspend.data.Sessions
import io.github.acrylicus.bettersuspend.data.Store
import io.github.acrylicus.bettersuspend.doze.DozeGate
import io.github.acrylicus.bettersuspend.lid.Lid
import io.github.acrylicus.bettersuspend.root.PService
import io.github.acrylicus.bettersuspend.root.Root
import io.github.acrylicus.bettersuspend.root.ShizukuBackend
import io.github.acrylicus.bettersuspend.service.Engine
import io.github.acrylicus.bettersuspend.service.SuspendService
import io.github.acrylicus.bettersuspend.sleep.Apps
import io.github.acrylicus.bettersuspend.sleep.Env
import io.github.acrylicus.bettersuspend.sleep.JamesDsp
import io.github.acrylicus.bettersuspend.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Status(
    val loaded: Boolean = false,
    val root: String? = null,            // backend label, null = none
    val rootProblem: String? = null,     // why the AYN root service can't be used
    val shizukuRunning: Boolean = false,
    val gate: DozeGate.Status? = null,
    val service: Boolean = false,
    val error: String = "",
    val externalDisplay: Boolean = false,
    val chargeSeparation: Boolean? = null,
)

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object UpToDate : UpdateState
    /** [r] is the newest installable release; [since] every release newer than this one, newest first;
     *  [error] why the last try to install it failed, shown where the user pressed Update. */
    data class Available(val r: Updater.Release, val since: List<Updater.Release>, val error: String? = null) : UpdateState
    data class Downloading(val r: Updater.Release, val since: List<Updater.Release>, val progress: Float) : UpdateState
    data class Failed(val message: String) : UpdateState
}

class Model(app: Application) : AndroidViewModel(app) {
    private val c = app
    val store = Store.of(app)
    val config: StateFlow<Config> = store.config

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status
    private val _sessions = MutableStateFlow(Sessions.all(store))
    val sessions: StateFlow<List<Session>> = _sessions
    private val _awake = MutableStateFlow(AwakeSessions.all(store))
    val awake: StateFlow<List<Session>> = _awake
    private val _log = MutableStateFlow(Log.all(store))
    val log: StateFlow<List<Log.Entry>> = _log
    private val _update = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val update: StateFlow<UpdateState> = _update
    private val _prompt = MutableStateFlow(false)
    /** Whether the "update available" dialog with the release notes is showing. */
    val prompt: StateFlow<Boolean> = _prompt

    /**
     * Installed (and so kept up to date) by Obtainium: it already announces new releases, so the
     * app doesn't prompt on top of it. Both install the same signed APKs, so either can update.
     */
    /**
     * Whether Obtainium looks after updates. Remembered once seen, because an update installed from
     * inside the app makes Android list BetterSuspend as the installer from then on; forgotten if
     * Obtainium is uninstalled.
     */
    val viaObtainium: Boolean = runCatching {
        val pm = c.packageManager
        fun obtainium(p: String?) = p?.startsWith("dev.imranr.obtainium") == true
        val src = pm.getInstallSourceInfo(c.packageName)
        val now = obtainium(src.installingPackageName) || obtainium(src.initiatingPackageName)
        val present = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .any { obtainium(it.activityInfo.packageName) }
        val managed = now || (present && store.prefs.getBoolean("via_obtainium", false))
        if (managed != store.prefs.getBoolean("via_obtainium", false)) store.set("via_obtainium", managed)
        managed
    }.getOrDefault(false)
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy
    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    init {
        if (config.value.checkUpdates) checkUpdate(quiet = true)
    }

    fun consumeMessage() { _message.value = null }

    /** Reads everything the screens show; called every few seconds while the app is in front. */
    suspend fun refresh() = withContext(Dispatchers.IO) {
        val cfg = config.value
        val gate = DozeGate(cfg)
        val st = gate.status()
        val lid = Lid(c) { gate.sh(it) }
        _status.value = Status(
            loaded = true,
            root = gate.backend?.label,
            rootProblem = if (gate.backend == null) PService.problem() else null,
            shizukuRunning = ShizukuBackend.running(),
            gate = st,
            service = SuspendService.running,
            error = store.lastError,
            externalDisplay = lid.externalDisplay(),
            chargeSeparation = if (gate.backend != null) lid.chargeSeparation() else null,
        )
        _sessions.value = Sessions.all(store)
        _awake.value = AwakeSessions.all(store)
        _log.value = Log.all(store)
    }

    fun set(key: String, value: Any) {
        store.set(key, value)
        if (config.value.enabled) SuspendService.start(c)
    }

    fun setApp(id: String, on: Boolean) {
        store.setApp(id, on)
        if (on && id == JamesDsp.id) viewModelScope.launch(Dispatchers.IO) {
            val gate = DozeGate(config.value)
            JamesDsp.prepare(Env(c) { gate.sh(it) })
        }
        if (config.value.enabled) SuspendService.start(c)
    }

    fun setEnabled(on: Boolean) = viewModelScope.launch(Dispatchers.IO) { switch(on) }

    /** Switches on or off; returns whether it is now on. */
    private suspend fun switch(on: Boolean): Boolean {
        _busy.value = true
        val gate = DozeGate(config.value)
        if (on) {
            val st = gate.status()
            if (st == null) {
                store.lastError = PService.problem() ?: NO_ROOT
            } else {
                // Switching on records this firmware as the one the settings were applied on.
                store.build = st.build
                val out = gate.enable()
                store.lastError = if (out.ok) "" else "Couldn't switch on, so deep sleep is off: ${out.text}"
                if (out.ok) {
                    store.set("enabled", true)
                    SuspendService.start(c)
                    Log.add(store, "Switched on")
                }
            }
        } else {
            store.set("enabled", false)
            SuspendService.stop(c)
            // put back whatever a sleep changed, then the system settings
            Engine(c) {}.run { try { putBackEverything() } finally { shutdown() } }
            val out = gate.revert()
            store.lastError = if (out.ok) "" else "Revert incomplete: ${out.text}"
            Log.add(store, "Switched off: back to stock")
        }
        refresh()
        _busy.value = false
        return config.value.enabled
    }

    fun revertToStock() = setEnabled(false)

    /**
     * "Best possible battery while asleep": deep sleep with the game-safe protections, Wi-Fi and
     * Bluetooth off, Battery Saver on, back to sleep under a closed lid, and every integrated app
     * that is installed paused. Then BetterSuspend is switched on.
     */
    fun useRecommended() = viewModelScope.launch(Dispatchers.IO) {
        val installed = Apps.all.filter { it.installed(c) != null }.map { it.id }.toSet()
        store.prefs.edit()
            .putBoolean("force_doze", true).putInt("grace_s", 10).putString("depth", "deep").putBoolean("reforce", true)
            .putBoolean("block_recompile", true).putString("idle_hours", "24").putBoolean("fw_guard", true)
            .putBoolean("start_at_boot", true)
            .putBoolean("sleep_wifi", true).putBoolean("sleep_bt", true).putBoolean("sleep_saver", true).putBoolean("sleep_scan", true)
            .putBoolean("cond_skip_charging", false).putInt("cond_battery_below", 0)
            .putBoolean("cond_saver_only", false).putBoolean("cond_schedule", false)
            .putBoolean("lid_false_wake", true)
            .putStringSet("apps", installed)
            .putBoolean("setup_done", true)
            .apply()
        Log.add(store, "Recommended settings applied")
        if (JamesDsp.id in installed) JamesDsp.prepare(Env(c) { DozeGate(config.value).sh(it) })
        val on = if (config.value.enabled) { SuspendService.start(c); true } else switch(true)
        _message.value = if (on) "Recommended settings on" else "Settings saved, but BetterSuspend couldn't switch on. See Home."
    }

    fun configureMyself() = store.set("setup_done", true)

    fun clearSessions() { Sessions.clear(store); AwakeSessions.clear(store); _sessions.value = emptyList(); _awake.value = emptyList() }
    fun clearLog() { Log.clear(store); _log.value = emptyList() }

    fun copyDiagnostics() = viewModelScope.launch(Dispatchers.IO) {
        val text = diagnostics()
        withContext(Dispatchers.Main) {
            c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("BetterSuspend diagnostics", text))
            _message.value = "Diagnostics copied"
        }
    }

    private fun diagnostics(): String = buildString {
        val fmt = SimpleDateFormat("d MMM HH:mm", Locale.getDefault())
        val s = _status.value
        appendLine("BetterSuspend ${BuildConfig.VERSION_NAME} on ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
        appendLine("Enabled: ${config.value.enabled}; switched on with firmware: ${store.build}; service running: ${s.service}")
        appendLine("Model: ${Build.MODEL} (${Build.DEVICE}), firmware ${Build.DISPLAY}")
        // SELinux on the Thor appears to follow the bootloader: permissive when unlocked
        appendLine("Bootloader: ${prop("ro.boot.vbmeta.device_state").ifEmpty { "?" }} (verified boot ${prop("ro.boot.verifiedbootstate").ifEmpty { "?" }}, " +
            "flash.locked ${prop("ro.boot.flash.locked").ifEmpty { "?" }}, androidboot.selinux ${prop("ro.boot.selinux").ifEmpty { "not set" }})")
        appendLine("AYN root service: ${PService.problem() ?: "working"}; services visible to apps: ${PService.visibleServices()}")
        appendLine("Root: ${s.root ?: "none"} (AYN service: ${PService.ready()}, Shizuku running: ${s.shizukuRunning}, " +
            "Force SELinux: ${runCatching { Settings.System.getString(c.contentResolver, "enforce_switch_selinux") }.getOrNull() ?: "?"})")
        appendLine("Status: ${s.gate}")
        appendLine("Settings: ${config.value}")
        appendLine("Pending restores: ${Ledger.get(store)}")
        appendLine("Sleep in progress on record: ${store.prefs.getString("open_sleep", null)?.take(300) ?: "none"}")
        appendLine("Root commands that never answered (still waiting): ${Root.stuckCommands}")
        appendLine("Last problem: ${store.lastError.ifEmpty { "none" }}")
        appendLine()
        appendLine("Sleep sessions:")
        Sessions.all(store).take(30).forEach {
            appendLine("  ${fmt.format(Date(it.start))} ${"%.1f".format(it.hours)} h ${"%.0f".format(it.usedMah)} mAh " +
                (it.pctPerHour?.let { r -> "%.2f %%/h".format(r) } ?: if (it.charged) "charged" else "-") +
                (it.deepSleepPct?.let { d -> " deep $d%" } ?: ""))
        }
        appendLine()
        appendLine("Activity:")
        Log.all(store).take(60).forEach { appendLine("  ${fmt.format(Date(it.time))}  ${it.text}") }
        appendLine()
        appendLine("Why the app last stopped:")
        runCatching {
            c.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(c.packageName, 0, 5).forEach {
                appendLine("  ${fmt.format(Date(it.timestamp))}  reason ${it.reason}: ${it.description ?: ""}")
            }
        }
    }

    // ---- updates
    /**
     * [quiet]: the check when the app opens. It prompts (dialog with release notes) unless Obtainium
     * installed the app or the user skipped this version; a check from Settings always shows it.
     */
    fun checkUpdate(quiet: Boolean = false) = viewModelScope.launch(Dispatchers.IO) {
        _update.value = UpdateState.Checking
        _update.value = runCatching { Updater.since() }.fold(
            onSuccess = { list ->
                val target = list.firstOrNull { it.apkUrl != null }
                if (target == null) UpdateState.UpToDate else {
                    val skipped = store.prefs.getString("update_skip", "") == target.version
                    val snoozed = System.currentTimeMillis() < (store.prefs.getString("update_later", null)?.toLongOrNull() ?: 0L)
                    if (!quiet || (!viaObtainium && !skipped && !snoozed && Updater.official(c))) _prompt.value = true
                    UpdateState.Available(target, list)
                }
            },
            onFailure = { if (quiet) UpdateState.Idle else UpdateState.Failed("Couldn't reach GitHub") }
        )
    }

    fun showWhatsNew() { _prompt.value = true }
    /** Not now: asked again on an open a day from now, or whenever Settings › What's new is pressed. */
    fun updateLater() {
        store.set("update_later", (System.currentTimeMillis() + 24 * 3600_000L).toString()); _prompt.value = false
    }
    fun skipUpdate(version: String) { store.set("update_skip", version); _prompt.value = false }

    fun installUpdate(r: Updater.Release) = viewModelScope.launch(Dispatchers.IO) {
        val since = (update.value as? UpdateState.Available)?.since ?: listOf(r)
        runCatching {
            val apk = Updater.download(c, r) { _update.value = UpdateState.Downloading(r, since, it) }
            Updater.install(c, apk)  // Android's installer takes over and asks to confirm
            _update.value = UpdateState.Available(r, since)
        }.onFailure { _update.value = UpdateState.Available(r, since, it.message ?: "The update failed.") }
    }

    private fun prop(name: String): String =
        runCatching { ProcessBuilder("getprop", name).start().inputStream.bufferedReader().readText().trim() }.getOrDefault("")

    companion object {
        const val NO_ROOT = "No root access: the Thor's built-in root service didn't answer, and Shizuku isn't running or allowed."
    }
}
