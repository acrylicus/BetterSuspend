package io.github.acrylicus.bettersuspend.lid

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import io.github.acrylicus.bettersuspend.root.Out

/**
 * The Thor's lid (the window manager's own lid state, read with root) and external displays.
 * Both built-in screens report as INTERNAL, so any EXTERNAL display is a monitor or dock.
 */
class Lid(private val c: Context, private val sh: (String) -> Out) {
    private val dm = c.getSystemService(DisplayManager::class.java)
    private val external = mutableSetOf<Int>()

    /** true closed, false open, null unknown (no root or no lid). */
    fun closed(): Boolean? {
        val t = sh("dumpsys window displays | grep -o 'mLidState=LID_[A-Z]*'").text
        return when { t.contains("LID_CLOSED") -> true; t.contains("LID_OPEN") -> false; else -> null }
    }

    fun externalDisplay(): Boolean = dm.displays.any { isExternal(it) }

    private fun isExternal(d: Display): Boolean = try {
        // Display.getType() is hidden; TYPE_EXTERNAL = 2
        (Display::class.java.getMethod("getType").invoke(d) as Int) == 2
    } catch (e: Throwable) {
        d.displayId != Display.DEFAULT_DISPLAY && d.flags and Display.FLAG_PRESENTATION != 0 &&
            listOf("hdmi", "dp screen", "external").any { d.name.contains(it, true) }
    }

    fun sleepNow() = sh("input keyevent KEYCODE_SLEEP")

    /** Calls [onDisconnect] when an external display goes away. */
    fun watchDisplays(onDisconnect: () -> Unit, onChange: () -> Unit): DisplayManager.DisplayListener {
        dm.displays.filter { isExternal(it) }.forEach { external += it.displayId }
        val l = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) {
                dm.getDisplay(id)?.let { if (isExternal(it)) external += id }
                onChange()
            }
            override fun onDisplayRemoved(id: Int) {
                if (external.remove(id)) onDisconnect()
                onChange()
            }
            override fun onDisplayChanged(id: Int) {}
        }
        dm.registerDisplayListener(l, Handler(Looper.getMainLooper()))
        return l
    }

    fun unwatch(l: DisplayManager.DisplayListener) = dm.unregisterDisplayListener(l)

    // ---- Charging Separation (AYN's bypass charging) ----
    fun chargeSeparation(): Boolean? = when (sh("settings get system is_charging_separation").text.trim()) {
        "1" -> true; "0" -> false; else -> null
    }
    fun setChargeSeparation(on: Boolean) = sh("settings put system is_charging_separation ${if (on) 1 else 0}")

    // ---- Power button watcher (docked, lid closed) ----
    /**
     * With the lid closed and a monitor attached the Thor stays awake; a press of Power should put
     * it to sleep. Android doesn't tell apps about the power key, so a small root script watches
     * the PMIC power key. It runs while docked and awake, and only acts on a press (key down) made
     * while the screen is on and the lid is closed, so the press that wakes the Thor is left alone.
     */
    fun startPowerWatcher(): Out = sh(
        "$STOP; " +
        "dev=\$(getevent -pl 2>/dev/null | awk '/add device/{d=\$4} /name:.*pmic_pwrkey/{print d; exit}'); " +
        "[ -n \"\$dev\" ] || { echo 'no power key device'; exit 1; }; " +
        "cat > $SCRIPT <<'EOS'\n" +
        "echo \$\$ > $PID\n" +
        "getevent -lq \"\$1\" | while read -r _ code value; do\n" +
        "  [ \"\$code\" = KEY_POWER ] && [ \"\$value\" = DOWN ] || continue\n" +
        "  dumpsys power | grep -q 'mWakefulness=Awake' || continue\n" +
        "  dumpsys window displays | grep -q LID_CLOSED && input keyevent KEYCODE_SLEEP\n" +
        "done\n" +
        "EOS\n" +
        "nohup sh $SCRIPT \"\$dev\" >/dev/null 2>&1 </dev/null &\n" +
        "sleep 0.5; [ -f $PID ] || { echo 'watcher did not start'; exit 1; }"
    )

    fun stopPowerWatcher(): Out = sh(STOP)

    companion object {
        private const val SCRIPT = "/data/local/tmp/bettersuspend-power.sh"
        private const val PID = "/data/local/tmp/bettersuspend-power.pid"
        // The watcher shell's children (getevent and the read loop), then the shell. The PID file
        // outlives a reboot, so the PID is only trusted while it is still the watcher script.
        private const val STOP = "if [ -f $PID ]; then p=\$(cat $PID); " +
            "if grep -q bettersuspend-power /proc/\$p/cmdline 2>/dev/null; then pkill -P \$p; kill \$p; fi; rm -f $PID; fi; true"
    }
}
