package io.github.acrylicus.bettersuspend.sleep

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import io.github.acrylicus.bettersuspend.data.Config
import io.github.acrylicus.bettersuspend.data.Store
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A background app paused while the Thor sleeps and put back on wake, through the app's own
 * documented controls. [sleep] returns what to restore (or null when there was nothing to pause).
 * Apps are never force-stopped: a stopped app wouldn't receive the command to resume.
 */
abstract class AppIntegration(
    override val id: String,
    override val label: String,
    val packages: List<String>,
    /** What the user has to switch on in the other app first, shown in the setup sheet. */
    val setup: String,
    val syncs: Boolean = false,
) : SleepAction {
    override fun wanted(cfg: Config) = id in cfg.apps

    open fun installed(c: Context): String? = packages.firstOrNull {
        runCatching { c.packageManager.getPackageInfo(it, 0) }.isSuccess
    }

    fun version(c: Context): String? = installed(c)?.let {
        runCatching { c.packageManager.getPackageInfo(it, 0).versionName }.getOrNull()
    }

    fun pkg(env: Env) = installed(env.context) ?: packages.first()

    /** Sync automation: lets the app run now; returns what [syncEnd] puts back. */
    open fun syncBegin(env: Env): String? = null
    open fun syncEnd(env: Env, token: String) {}
    /** True once a running sync has nothing left to do (ends the sync window early). */
    open fun idle(env: Env): Boolean = false

    /** An explicit broadcast to an exported receiver, also reaching an app that was never started. */
    protected fun send(c: Context, pkg: String, receiver: String, action: String, extras: Bundle? = null) {
        c.sendBroadcast(Intent(action).setComponent(ComponentName(pkg, receiver)).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            .apply { if (extras != null) putExtras(extras) })
    }

    protected fun serviceRunning(env: Env, pkg: String, cls: String? = null) =
        env.sh("dumpsys activity services ${if (cls != null) "$pkg/$cls" else pkg}").text.contains("ServiceRecord{")

    protected fun hasReceiver(c: Context, pkg: String, cls: String) = runCatching {
        c.packageManager.getReceiverInfo(ComponentName(pkg, cls), 0); true
    }.getOrDefault(false)
}

/**
 * Syncthing-Fork: "Service Control by Broadcast" (Settings › Behaviour). START and STOP persist a
 * forced state; FOLLOW goes back to the run conditions. The current state is the app's own
 * preference btnStateForceStartStop (0 follow, 1 start, 2 stop), read with root when possible.
 */
object SyncthingFork : AppIntegration(
    "syncthing", "Syncthing-Fork",
    listOf("com.github.catfriend1.syncthingfork", "com.github.catfriend1.syncthingandroid", "com.nutomic.syncthingandroid"),
    "In Syncthing-Fork, open Settings › Behaviour and turn on \"Service Control by Broadcast\". " +
        "BetterSuspend stops it while the Thor sleeps and puts it back to following its run conditions on wake.",
    syncs = true,
) {
    private const val RECEIVER = "com.nutomic.syncthingandroid.receiver.AppConfigReceiver"
    private fun legacy(pkg: String) = pkg == "com.nutomic.syncthingandroid"

    // Syncthing writes its state a moment after a command (later still if it has to start first), so
    // for a minute after one the state is what was last sent, not what the file says.
    @Volatile private var lastSent: Pair<String, Long>? = null

    private fun state(env: Env, pkg: String): String {
        lastSent?.let { (st, at) -> if (SystemClock.elapsedRealtime() - at < 60_000) return st }
        val t = env.sh("grep -o 'btnStateForceStartStop\" value=\"[0-9]' /data/data/$pkg/shared_prefs/${pkg}_preferences.xml").text
        return t.lastOrNull()?.takeIf { it in "012" }?.toString() ?: "0"
    }

    private fun command(env: Env, pkg: String, state: String) {
        lastSent = (if (state in "12") state else "0") to SystemClock.elapsedRealtime()
        val action = when (state) {
            "1" -> "START"
            "2" -> "STOP"
            else -> if (legacy(pkg)) "START" else "FOLLOW"
        }
        send(env.context, pkg, RECEIVER, "$pkg.action.$action")
    }

    override fun sleep(env: Env, note: (String) -> Unit): String? {
        val pkg = pkg(env)
        val before = state(env, pkg)
        if (before == "2") return null
        note(before)
        command(env, pkg, "2")
        return before
    }

    override fun wake(env: Env, before: String): Boolean { command(env, pkg(env), before); return true }

    override fun syncBegin(env: Env): String {
        val pkg = pkg(env)
        return state(env, pkg).also { command(env, pkg, "1") }
    }

    override fun syncEnd(env: Env, token: String) = command(env, pkg(env), token)
}

/**
 * BasicSync: "Allow remote control". START/STOP switch it to manual mode, so the mode it was in
 * (AUTO_MODE, MANUAL_MODE_STARTED or _STOPPED) is read with REQUEST_STATE first and put back on wake.
 */
object BasicSync : AppIntegration(
    "basicsync", "BasicSync", listOf("com.chiller3.basicsync"),
    "In BasicSync, turn on \"Allow remote control\" (version 3.18 or newer). Setting its battery use to Unrestricted helps it restart reliably on wake.",
    syncs = true,
) {
    private const val RECEIVER = "com.chiller3.basicsync.syncthing.RemoteControlReceiver"
    private const val P = "com.chiller3.basicsync"

    data class State(val mode: String, val running: Boolean, val blocked: Boolean, val busy: Int, val errored: Int, val idle: Int, val connected: Int) {
        /** Done syncing: running, nothing in progress or failing, and actually connected to a device. */
        val done get() = running && !blocked && busy == 0 && errored == 0 && idle > 0 && connected > 0
    }

    /** Asks BasicSync for its state; null if it didn't answer (remote control off, or too old). */
    fun state(c: Context): State? {
        val latch = CountDownLatch(1)
        var got: State? = null
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, i: Intent) {
                val busy = listOf("folders_scanning_count", "folders_syncing_count", "folders_cleaning_count",
                    "folders_starting_count", "devices_syncing_count", "devices_pending_count").sumOf { i.getIntExtra(it, 0) }
                got = State(
                    i.getStringExtra("mode") ?: return, i.getStringExtra("run_state") == "RUNNING",
                    !i.getStringArrayExtra("blocked_reasons").isNullOrEmpty(), busy,
                    i.getIntExtra("folders_errored_count", 0), i.getIntExtra("folders_idle_count", 0),
                    i.getIntExtra("devices_connected_count", 0)
                )
                latch.countDown()
            }
        }
        c.registerReceiver(r, IntentFilter("$P.STATE_CHANGED"), Context.RECEIVER_EXPORTED)
        try {
            send(c, P, RECEIVER, "$P.REQUEST_STATE")
            latch.await(3, TimeUnit.SECONDS)
        } finally {
            c.unregisterReceiver(r)
        }
        return got
    }

    private fun put(c: Context, mode: String) = send(c, P, RECEIVER, when (mode) {
        "AUTO_MODE" -> "$P.AUTO_MODE"
        "MANUAL_MODE_STARTED" -> "$P.START"
        else -> "$P.STOP"
    })

    override fun sleep(env: Env, note: (String) -> Unit): String? {
        val st = state(env.context) ?: return null
        if (st.mode == "MANUAL_MODE_STOPPED") return null
        note(st.mode)
        send(env.context, P, RECEIVER, "$P.STOP")
        return st.mode
    }

    override fun wake(env: Env, before: String): Boolean { put(env.context, before); return true }

    override fun syncBegin(env: Env): String? {
        val st = state(env.context) ?: return null
        send(env.context, P, RECEIVER, "$P.START")
        return st.mode
    }

    override fun syncEnd(env: Env, token: String) = put(env.context, token)

    override fun idle(env: Env) = state(env.context)?.done ?: false
}

/**
 * RAOfflineProxy: its Automation API (content://com.raofflineproxy.config, methods start/stop/status).
 * It isn't stopped while it is still caching or has achievements waiting to upload.
 */
object RaOfflineProxy : AppIntegration(
    "raoffline", "RAOfflineProxy", listOf("com.raofflineproxy"),
    "Needs RAOfflineProxy 2.0 or newer. Allow BetterSuspend to control it when asked, and set RAOfflineProxy's battery use to Unrestricted " +
        "so it can restart on wake. It's left running while it is caching or uploading achievements.",
) {
    private val URI = Uri.parse("content://com.raofflineproxy.config")
    const val PERMISSION = "com.raofflineproxy.permission.CONTROL_PROXY"

    private fun call(env: Env, method: String): Bundle? {
        val c = env.context
        val allowed = c.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED
        if (method == "status" || allowed) return runCatching { c.contentResolver.call(URI, method, null, null) }.getOrNull()
        // without the permission, a root shell may still call it (root holds every permission)
        val out = env.sh("content call --uri $URI --method $method")
        return if (out.ok && out.text.contains("result=ok")) Bundle().apply { putString("result", "ok") } else null
    }

    private fun status(env: Env) = call(env, "status")?.getString("status")?.let { runCatching { JSONObject(it) }.getOrNull() }

    private fun busy(s: JSONObject): Boolean {
        val queue = s.optJSONObject("queue")?.optString("state")
        val awards = s.optJSONObject("pendingAwards")?.optString("state")
        return queue == "caching" || queue == "waiting" || awards == "waiting" || awards == "syncing"
    }

    override fun sleep(env: Env, note: (String) -> Unit): String? {
        val s = status(env) ?: return null
        if (!s.optBoolean("running") || busy(s)) return null
        note("running")
        return if (call(env, "stop")?.getString("result") == "ok") "running" else null
    }

    override fun wake(env: Env, before: String): Boolean =
        before != "running" || call(env, "start")?.getString("result") == "ok"
}

/** Tailscale: CONNECT_VPN / DISCONNECT_VPN to its IPNReceiver; "connected" is its VPN service running. */
object Tailscale : AppIntegration(
    "tailscale", "Tailscale", listOf("com.tailscale.ipn"),
    "Nothing to set up (Tailscale 1.40 or newer). It disconnects while the Thor sleeps and reconnects on wake, only if it was connected.",
) {
    private const val P = "com.tailscale.ipn"
    private const val RECEIVER = "com.tailscale.ipn.IPNReceiver"
    private fun connected(env: Env) = serviceRunning(env, P, "com.tailscale.ipn.IPNService")

    override fun sleep(env: Env, note: (String) -> Unit): String? {
        if (!connected(env)) return null
        note("on")
        send(env.context, P, RECEIVER, "$P.DISCONNECT_VPN")
        return "on"
    }

    override fun wake(env: Env, before: String): Boolean {
        if (before == "on" && !connected(env)) send(env.context, P, RECEIVER, "$P.CONNECT_VPN")
        return true
    }
}

/**
 * RootlessJamesDSP (and its root build, package james.dsp): SET_POWER_STATE to its PowerStateReceiver.
 * There is no state query, so "on" means its processing service is running. The original JamesDSP
 * Manager (also james.dsp) has no such receiver and isn't supported.
 */
object JamesDsp : AppIntegration(
    "jamesdsp", "RootlessJamesDSP", listOf("me.timschneeberger.rootlessjamesdsp", "james.dsp"),
    "Needs RootlessJamesDSP 1.6.8 or newer (the original JamesDSP Manager has no remote control). Turning it back on " +
        "can ask for screen-capture consent; BetterSuspend allows that for RootlessJamesDSP when you switch this on.",
) {
    private const val RECEIVER = "me.timschneeberger.rootlessjamesdsp.receiver.PowerStateReceiver"
    private const val ACTION = "me.timschneeberger.rootlessjamesdsp.SET_POWER_STATE"

    override fun installed(c: Context) = packages.firstOrNull { hasReceiver(c, it, RECEIVER) }

    private fun power(env: Env, on: Boolean) =
        send(env.context, pkg(env), RECEIVER, ACTION, Bundle().apply { putBoolean("rootlessjamesdsp.enabled", on) })

    /** So switching it back on doesn't stop at a consent prompt (what its own setup suggests). */
    fun prepare(env: Env) { env.sh("appops set ${pkg(env)} PROJECT_MEDIA allow") }

    override fun sleep(env: Env, note: (String) -> Unit): String? {
        // only its audio processing service counts: it also has a tile and a notification listener
        if (!env.sh("dumpsys activity services ${pkg(env)}").text.contains("AudioProcessorService")) return null
        note("on")
        power(env, false)
        return "on"
    }

    override fun wake(env: Env, before: String): Boolean {
        if (before == "on") power(env, true)
        return true
    }
}

/**
 * Key Mapper: PAUSE/RESUME_MAPPINGS to its PauseMappingsBroadcastReceiver. From 4.7 it announces
 * whether mappings are paused (ACTION_MAPPINGS_STATE_CHANGED), which [KeyMapperStateReceiver] keeps.
 */
object KeyMapper : AppIntegration(
    "keymapper", "Key Mapper", listOf("io.github.sds100.keymapper"),
    "Nothing to set up (Key Mapper 4.7 or newer). Key maps are paused while the Thor sleeps and resumed on wake, only if they were running.",
) {
    private const val P = "io.github.sds100.keymapper"
    private const val RECEIVER = "io.github.sds100.keymapper.api.PauseMappingsBroadcastReceiver"

    override fun sleep(env: Env, note: (String) -> Unit): String? {
        // Pause only when Key Mapper has said, since this boot, that its mappings are running.
        // Unknown means leave it alone, or a pause the user made would be undone on wake.
        if (KeyMapperStateReceiver.paused(env.context) != false) return null
        note("running")
        send(env.context, P, RECEIVER, "$P.ACTION_PAUSE_MAPPINGS")
        return "running"
    }

    override fun wake(env: Env, before: String): Boolean {
        if (before == "running") send(env.context, P, RECEIVER, "$P.ACTION_RESUME_MAPPINGS")
        return true
    }
}

/**
 * Remembers Key Mapper's last announced state (it has no "request state" action), with the boot it
 * came from. Registered in the manifest and again by the service, in case Key Mapper's broadcast
 * isn't addressed to this app.
 */
class KeyMapperStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION || !intent.hasExtra(EXTRA)) return
        Store.of(context).prefs.edit()
            .putString("keymapper_state", if (intent.getBooleanExtra(EXTRA, false)) "paused" else "running")
            .putInt("keymapper_boot", boot(context))
            .apply()
    }

    companion object {
        const val ACTION = "io.github.sds100.keymapper.ACTION_MAPPINGS_STATE_CHANGED"
        private const val EXTRA = "io.github.sds100.keymapper.EXTRA_MAPPINGS_PAUSED"
        private fun boot(c: Context) = Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1)

        /** true paused, false running, null not known for this boot. */
        fun paused(c: Context): Boolean? {
            val p = Store.of(c).prefs
            if (p.getInt("keymapper_boot", -2) != boot(c)) return null
            return when (p.getString("keymapper_state", null)) { "paused" -> true; "running" -> false; else -> null }
        }
    }
}

object Apps {
    val all: List<AppIntegration> = listOf(SyncthingFork, BasicSync, RaOfflineProxy, Tailscale, JamesDsp, KeyMapper)
}
