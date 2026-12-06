package io.github.acrylicus.bettersuspend.doze

import io.github.acrylicus.bettersuspend.sleep.AynClean
import io.github.acrylicus.bettersuspend.data.Config
import io.github.acrylicus.bettersuspend.root.Backend
import io.github.acrylicus.bettersuspend.root.Out
import io.github.acrylicus.bettersuspend.root.Root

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
 * 3. AYN's Game Assistant cleans background apps (CleanProcessTask): it force-stops every
 *    non-system app except the one on top, and a force-stopped app stays dead until it is
 *    opened again. Packages in Settings.System app_whiteList (comma-separated, empty by
 *    default) only get killBackgroundProcesses, which leaves a foreground service running.
 *
 * Doze is only enabled or forced after the chosen settings read back; otherwise it is switched
 * off, which is the Thor's stock behaviour. Both properties reset at reboot. Only the literals
 * below may be written: an invalid bg-dexopt value crashes system_server.
 */
class DozeGate(private val cfg: Config) {
    val backend: Backend? = Root.pick(cfg.backend)

    fun sh(cmd: String): Out = backend?.run(cmd) ?: Out(-1, "No root access")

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
        val protected: Boolean, val lidClosed: Boolean?,
        // AYN's "Clean process when standby" (see AynClean): on, delay in minutes, whether it may
        // close the app in front, and whether BetterSuspend is on its ignore list
        val standbyClean: Boolean = false, val standbyCleanDelay: Int? = null,
        val standbyCleanForeground: Boolean = false, val standbyCleanProtected: Boolean = false,
    ) {
        val recompileBlocked get() = bgDexopt == "speed" && cutoff == "0"
    }

    fun status(): Status? {
        val out = sh(
            "echo bg=\$(getprop pm.dexopt.bg-dexopt); echo cut=\$(getprop dalvik.vm.dexopt.thermal-cutoff); " +
            "echo idle=\$(device_config get device_idle idle_to); echo build=\$(getprop ro.build.display.id); " +
            "echo keep=\$(settings get system $KEEP_LIST); " +
            "echo clean=\$(settings get system ${AynClean.ON}); echo cdelay=\$(settings get system ${AynClean.DELAY}); " +
            "echo cfg=\$(settings get system ${AynClean.FOREGROUND}); echo ckeep=\$(settings get system ${AynClean.IGNORED}); " +
            "dumpsys window displays | grep -o 'mLidState=LID_[A-Z]*'; " +
            "dumpsys deviceidle | grep -E 'mLightEnabled|mDeepEnabled|mForceIdle|mState='"
        )
        if (!out.ok) return null
        val t = out.text
        fun kv(key: String) = t.lineSequence().firstOrNull { it.startsWith("$key=") }?.substringAfter('=').orEmpty()
        return Status(
            bgDexopt = kv("bg"), cutoff = kv("cut"), idleTo = kv("idle"), build = kv("build"),
            lightEnabled = t.contains("mLightEnabled=true"), deepEnabled = t.contains("mDeepEnabled=true"),
            forced = t.contains("mForceIdle=true"),
            state = Regex("mState=(\\w+)").find(t)?.groupValues?.get(1).orEmpty(),
            protected = kv("keep").split(',').contains(PKG),
            lidClosed = when { t.contains("LID_CLOSED") -> true; t.contains("LID_OPEN") -> false; else -> null },
            standbyClean = kv("clean") == "1", standbyCleanDelay = kv("cdelay").toIntOrNull(),
            standbyCleanForeground = kv("cfg") == "1", standbyCleanProtected = PKG in AynClean.parseList(kv("ckeep")),
        )
    }

    /** Applies the settings, then enables Doze. On any failure Doze is switched off. */
    fun enable(): Out {
        sh(PROTECT)
        val out = sh("$setGate; $dozeOn >/dev/null")
        if (!out.ok) sh(DOZE_OFF)
        return out
    }

    /**
     * Re-asserts the settings and enables Doze (it may have been switched off since, or never
     * switched on if root came up late at boot), then forces it. On any failure Doze is switched
     * off. dumpsys exits 0 even when it refuses, so its "Unable to …" reply counts as a failure.
     */
    fun force(): Out {
        val out = sh("$setGate; $dozeOn >/dev/null; dumpsys deviceidle force-idle ${if (cfg.useDeep) "deep" else "light"}")
        val refused = out.text.contains("Unable")
        if (!out.ok || refused) sh(DOZE_OFF)
        return if (refused) Out(1, out.text) else out
    }

    private val dozeOn get() = if (cfg.useDeep) "dumpsys deviceidle enable all"
        else "dumpsys deviceidle disable deep; dumpsys deviceidle enable light"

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
        private const val KEEP_LIST = "app_whiteList"
        /** Adds BetterSuspend to a comma-separated list in Settings.System, once. */
        private fun addTo(list: String) = "k=\$(settings get system $list); case \",\$k,\" in *,$PKG,*) ;; " +
            "*) if [ -z \"\$k\" ] || [ \"\$k\" = null ]; then settings put system $list $PKG; " +
            "else settings put system $list \"\$k,$PKG\"; fi ;; esac"
        private fun removeFrom(list: String) = "k=\$(echo \",\$(settings get system $list),\" | sed 's/,$PKG,/,/g; s/^,//; s/,\$//'); " +
            "if [ -z \"\$k\" ] || [ \"\$k\" = null ]; then settings delete system $list; " +
            "else settings put system $list \"\$k\"; fi"
        // Game Assistant's keep list, AYN's standby clean-up ignore list, and Android's battery allow list
        private val PROTECT = "${addTo(KEEP_LIST)}; ${addTo(AynClean.IGNORED)}; dumpsys deviceidle whitelist +$PKG >/dev/null"
        private val UNPROTECT = "${removeFrom(KEEP_LIST)}; ${removeFrom(AynClean.IGNORED)}; dumpsys deviceidle whitelist -$PKG >/dev/null"

        /** Firmware builds the fixes have actually been tested on. */
        val TESTED_BUILDS = setOf("Thor_V1.0.0.377_20260206_165408_user")
    }
}
