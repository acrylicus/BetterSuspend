package io.github.acrylicus.bettersuspend

import android.content.Context
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.Parcel
import androidx.preference.PreferenceManager
import rikka.shizuku.Shizuku

data class Out(val code: Int, val text: String) {
    val ok get() = code == 0
}

/** A way to run a shell command with root or adb rights. */
interface Backend {
    val label: String
    fun ready(): Boolean
    fun run(cmd: String): Out
}

/**
 * AYN's own root service, the one behind Thor Settings > Run script as Root. Nothing to install
 * and it is there straight after boot. Call format taken from AYN's settings app:
 * transaction 0, [command, wait] in, the command's output as a byte array out.
 */
object PService : Backend {
    override val label = "AYN root service"
    private var works = false

    private fun binder(): IBinder? = try {
        Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java).invoke(null, "PServerBinder") as? IBinder
    } catch (e: Throwable) { null }

    // Only a success is remembered: early in boot the service may not be up yet.
    override fun ready(): Boolean {
        if (!works) works = run("id -u").let { it.ok && it.text.trim() == "0" }
        return works
    }

    override fun run(cmd: String): Out {
        val b = binder() ?: return Out(-1, "AYN root service not found")
        val data = Parcel.obtain()
        val reply = Parcel.obtain()
        return try {
            // The service returns output only, so the exit status rides along on the last line.
            data.writeStringArray(arrayOf("{ $cmd ; } 2>&1; echo __rc=\$?", "true"))
            b.transact(0, data, reply, 0)
            val text = reply.createByteArray()?.let { String(it) } ?: return Out(-1, "no reply")
            val rc = text.substringAfterLast("__rc=", "").trim().toIntOrNull() ?: return Out(-1, text.trim())
            Out(rc, text.substringBeforeLast("__rc=").trim())
        } catch (e: Throwable) {
            Out(-1, e.toString())
        } finally {
            data.recycle()
            reply.recycle()
        }
    }
}

/** Shizuku, running as root or with adb rights. Has to be started again after every reboot. */
object ShizukuBackend : Backend {
    override val label get() = if (uid() == 0) "Shizuku (root)" else "Shizuku (adb)"

    // Shizuku keeps newProcess non-public; it is still the simplest way to run one command.
    private val newProcess by lazy {
        Shizuku::class.java.getDeclaredMethod(
            "newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java
        ).apply { isAccessible = true }
    }

    fun running(): Boolean = try { Shizuku.pingBinder() } catch (e: Throwable) { false }
    private fun uid(): Int = try { Shizuku.getUid() } catch (e: Throwable) { -1 }

    override fun ready(): Boolean = try {
        running() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (e: Throwable) { false }

    override fun run(cmd: String): Out {
        if (!ready()) return Out(-1, "Shizuku not available")
        return try {
            val p = newProcess.invoke(null, arrayOf("sh", "-c", "{ $cmd ; } 2>&1"), null, null) as Process
            val text = p.inputStream.bufferedReader().readText()
            Out(p.waitFor(), text.trim())
        } catch (e: Throwable) {
            Out(-1, e.cause?.toString() ?: e.toString())
        }
    }
}

/** The user's settings. Defaults here must match res/xml/prefs.xml. */
data class Config(
    val forceDoze: Boolean, val delayS: Int, val deep: Boolean, val reforce: Boolean,
    val blockRecompile: Boolean, val idleHours: Int, val fwGuard: Boolean, val backend: String
) {
    // Deep Doze without the recompile block is the combination that kills suspended games.
    val useDeep get() = deep && blockRecompile

    companion object {
        fun load(c: Context): Config {
            val p = PreferenceManager.getDefaultSharedPreferences(c)
            return Config(
                forceDoze = p.getBoolean("force_doze", true),
                delayS = p.getInt("delay_s", 10),
                deep = p.getString("depth", "deep") == "deep",
                reforce = p.getBoolean("reforce", true),
                blockRecompile = p.getBoolean("block_recompile", true),
                idleHours = p.getString("idle_hours", "24")?.toIntOrNull() ?: 24,
                fwGuard = p.getBoolean("fw_guard", true),
                backend = p.getString("backend", "auto") ?: "auto"
            )
        }
    }
}

/**
 * What keeps a suspended game alive under Doze on the AYN Thor.
 *
 * 1. Qualcomm's UxPerformance recompiles its "preferred apps" with dex2oat the first time deep
 *    Doze starts after each screen-off. It skips that when pm.dexopt.bg-dexopt is "speed".
 *    With that value Android's own background dexopt job would compile every app at "speed",
 *    so dalvik.vm.dexopt.thermal-cutoff=0 makes that job abort. The cutoff goes first, so a
 *    failure can't leave "speed" set with the job still able to run.
 * 2. Deep Doze opens a maintenance window after 1 h, 2 h, 4 h ... and releases all deferred
 *    jobs at once; the low-memory killer then kills the bottom-screen launcher and the game.
 *    A long idle period means no window opens while the device sleeps.
 *
 * Doze is only enabled or forced after the chosen settings read back; otherwise it is switched
 * off, which is the Thor's stock behaviour. Both properties reset at reboot. Only the literals
 * below may be written: an invalid bg-dexopt value crashes system_server.
 */
class Gate(private val cfg: Config) {
    val backend: Backend? = when (cfg.backend) {
        "pservice" -> PService.takeIf { it.ready() }
        "shizuku" -> ShizukuBackend.takeIf { it.ready() }
        else -> listOf(PService, ShizukuBackend).firstOrNull { it.ready() }
    }

    private fun sh(cmd: String): Out = backend?.run(cmd) ?: Out(-1, "No root access. Check the status at the top.")

    private fun verify(get: String, want: String, name: String) =
        "[ \"\$($get)\" = $want ] || { echo '$name did not stick'; exit 1; }"

    private val setGate: String get() {
        val recompile = if (cfg.blockRecompile) listOf(
            "setprop dalvik.vm.dexopt.thermal-cutoff 0",
            verify("getprop dalvik.vm.dexopt.thermal-cutoff", "0", "thermal-cutoff"),
            "setprop pm.dexopt.bg-dexopt speed",
            verify("getprop pm.dexopt.bg-dexopt", "speed", "bg-dexopt")
        ) else listOf(
            "setprop pm.dexopt.bg-dexopt speed-profile",
            "setprop dalvik.vm.dexopt.thermal-cutoff 2"
        )
        val idle = if (cfg.idleHours > 0) (cfg.idleHours * 3_600_000L).let {
            listOf("device_config put device_idle idle_to $it", verify("device_config get device_idle idle_to", "$it", "idle_to"))
        } else listOf("device_config delete device_idle idle_to")
        return (recompile + idle).joinToString("; ")
    }

    data class Status(
        val bgDexopt: String, val cutoff: String, val idleTo: String, val build: String,
        val lightEnabled: Boolean, val deepEnabled: Boolean, val forced: Boolean, val state: String,
        val protected: Boolean
    )

    fun status(): Status? {
        val out = sh(
            "echo bg=\$(getprop pm.dexopt.bg-dexopt); echo cut=\$(getprop dalvik.vm.dexopt.thermal-cutoff); " +
            "echo idle=\$(device_config get device_idle idle_to); echo build=\$(getprop ro.build.display.id); " +
            "echo keep=\$(settings get system $KEEP_LIST); " +
            "dumpsys deviceidle | grep -E 'mLightEnabled|mForceIdle|mState='"
        )
        if (!out.ok) return null
        val t = out.text
        fun kv(key: String) = t.lineSequence().firstOrNull { it.startsWith("$key=") }?.substringAfter('=').orEmpty()
        return Status(
            bgDexopt = kv("bg"), cutoff = kv("cut"), idleTo = kv("idle"), build = kv("build"),
            lightEnabled = t.contains("mLightEnabled=true"), deepEnabled = t.contains("mDeepEnabled=true"),
            forced = t.contains("mForceIdle=true"),
            state = Regex("mState=(\\w+)").find(t)?.groupValues?.get(1).orEmpty(),
            protected = kv("keep").split(',').contains(PKG)
        )
    }

    /** Applies the settings, then enables Doze. On any failure Doze is switched off. */
    fun enable(): Out {
        sh(PROTECT)
        val doze = if (cfg.useDeep) "dumpsys deviceidle enable all"
        else "dumpsys deviceidle disable deep; dumpsys deviceidle enable light"
        val out = sh("$setGate; $doze >/dev/null")
        if (!out.ok) sh(DOZE_OFF)
        return out
    }

    /** Re-asserts the settings, then forces Doze. On any failure Doze is switched off. */
    fun force(): Out {
        val out = sh("$setGate; dumpsys deviceidle force-idle ${if (cfg.useDeep) "deep" else "light"}")
        if (!out.ok) sh(DOZE_OFF)
        return out
    }

    fun unforce(): Out = sh("dumpsys deviceidle unforce")

    fun dozeOff(): Out = sh(DOZE_OFF)

    /** Back to the Thor's stock behaviour: Doze off, stock dexopt properties, stock idle period. */
    fun revert(): Out = sh(
        "$DOZE_OFF; setprop pm.dexopt.bg-dexopt speed-profile; " +
        "setprop dalvik.vm.dexopt.thermal-cutoff 2; device_config delete device_idle idle_to; $UNPROTECT"
    )

    companion object {
        private const val DOZE_OFF = "dumpsys deviceidle unforce; dumpsys deviceidle disable all"
        const val PKG = "io.github.acrylicus.bettersuspend"

        /**
         * AYN's Game Assistant cleans background apps (CleanProcessTask): it force-stops every
         * non-system app except the one on top, and a force-stopped app stays dead until it is
         * opened again. Packages in Settings.System app_whiteList (comma-separated, empty by
         * default) only get killBackgroundProcesses, which leaves a foreground service running.
         */
        private const val KEEP_LIST = "app_whiteList"
        private const val PROTECT = "k=\$(settings get system $KEEP_LIST); case \",\$k,\" in *,$PKG,*) ;; " +
            "*) if [ -z \"\$k\" ] || [ \"\$k\" = null ]; then settings put system $KEEP_LIST $PKG; " +
            "else settings put system $KEEP_LIST \"\$k,$PKG\"; fi ;; esac"
        private const val UNPROTECT = "k=\$(echo \",\$(settings get system $KEEP_LIST),\" | sed 's/,$PKG,/,/g; s/^,//; s/,\$//'); " +
            "if [ -z \"\$k\" ] || [ \"\$k\" = null ]; then settings delete system $KEEP_LIST; " +
            "else settings put system $KEEP_LIST \"\$k\"; fi"

        /** Firmware builds the fixes have actually been tested on. */
        val TESTED_BUILDS = setOf("Thor_V1.0.0.377_20260206_165408_user")
    }
}
