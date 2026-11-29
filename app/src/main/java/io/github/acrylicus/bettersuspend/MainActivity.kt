package io.github.acrylicus.bettersuspend

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.preference.SwitchPreferenceCompat
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction().replace(android.R.id.content, SettingsFragment()).commit()
        }
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 2)
        }
    }
}

class SettingsFragment : PreferenceFragmentCompat(), SharedPreferences.OnSharedPreferenceChangeListener {
    private val worker = Executors.newSingleThreadExecutor()
    private val permissionListener = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }
    private val binderListener = Shizuku.OnBinderReceivedListener { refresh() }

    /** Settings that change what is applied to the system. */
    private val appliedKeys = setOf(
        "force_doze", "delay_s", "depth", "reforce", "block_recompile", "idle_hours", "fw_guard", "backend"
    )

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.prefs, rootKey)

        find<SwitchPreferenceCompat>("enabled").setOnPreferenceChangeListener { _, on ->
            onMasterToggled(on as Boolean)
            false // the switch follows the stored value once the work has finished
        }
        find<Preference>("grant_shizuku").setOnPreferenceClickListener {
            if (ShizukuBackend.running()) Shizuku.requestPermission(1)
            else toast("Shizuku is not running.")
            true
        }
        find<Preference>("revert").setOnPreferenceClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle("Revert everything to stock?")
                .setMessage("Doze goes off and the recompile and maintenance-window settings go back to the Thor's defaults. BetterSuspend is switched off.")
                .setPositiveButton("Revert") { _, _ -> onMasterToggled(false) }
                .setNegativeButton("Cancel", null)
                .show()
            true
        }
        find<Preference>("copy_diag").setOnPreferenceClickListener {
            worker.execute {
                val text = diagnostics()
                activity?.runOnUiThread {
                    requireContext().getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("BetterSuspend diagnostics", text))
                    toast("Diagnostics copied.")
                }
            }
            true
        }
        find<Preference>("clear_sessions").setOnPreferenceClickListener {
            Prefs.clearSessions(requireContext())
            refresh()
            true
        }
        Shizuku.addRequestPermissionResultListener(permissionListener)
        Shizuku.addBinderReceivedListenerSticky(binderListener)
    }

    override fun onResume() {
        super.onResume()
        val c = requireContext()
        PreferenceManager.getDefaultSharedPreferences(c).registerOnSharedPreferenceChangeListener(this)
        // The service may have been stopped (force-stopped by a cleaner, killed); opening the app
        // brings it back while BetterSuspend is switched on.
        if (Prefs.enabled(c)) c.startForegroundService(Intent(c, SuspendService::class.java))
        refresh()
    }

    override fun onPause() {
        PreferenceManager.getDefaultSharedPreferences(requireContext()).unregisterOnSharedPreferenceChangeListener(this)
        super.onPause()
    }

    override fun onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        Shizuku.removeBinderReceivedListener(binderListener)
        worker.shutdown()
        super.onDestroy()
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) {
        val c = context ?: return
        when (key) {
            // Un-ticking the acknowledgement switches everything off again.
            "risk_ack" -> if (prefs?.getBoolean("risk_ack", false) == false && prefs.getBoolean("enabled", false)) onMasterToggled(false)
            in appliedKeys -> if (Prefs.enabled(c)) {
                c.startForegroundService(Intent(c, SuspendService::class.java))
                worker.execute { Thread.sleep(1500); refresh() }
            }
        }
    }

    private fun <T : Preference> find(key: String): T = findPreference(key)!!

    private fun toast(text: String) = Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()

    private fun onMasterToggled(on: Boolean) {
        val c = requireContext().applicationContext
        worker.execute {
            val gate = Gate(Config.load(c))
            val message: String
            if (on) {
                val status = gate.status()
                if (status == null) {
                    message = "No root access. Check the status at the top."
                } else {
                    // Switching on records this firmware as the one the settings were applied on.
                    Prefs.setBuild(c, status.build)
                    val out = gate.enable()
                    message = if (out.ok) "" else "Could not switch on, Doze is off: ${out.text}"
                }
                Prefs.setEnabled(c, message.isEmpty())
                if (message.isEmpty()) c.startForegroundService(Intent(c, SuspendService::class.java))
            } else {
                Prefs.setEnabled(c, false)
                c.stopService(Intent(c, SuspendService::class.java))
                val out = gate.revert()
                message = if (out.ok) "" else "Revert incomplete: ${out.text}"
            }
            Prefs.setLastError(c, message)
            refresh()
        }
    }

    private fun statusLines(c: android.content.Context, cfg: Config, gate: Gate, status: Gate.Status?): List<String> {
        val lines = mutableListOf<String>()
        lines += when {
            gate.backend != null -> "Root access: ${gate.backend.label}"
            cfg.backend == "shizuku" || !PService.ready() ->
                if (ShizukuBackend.running()) "Root access: none. The AYN root service did not answer and Shizuku access is not granted (see Advanced)."
                else "Root access: none. The AYN root service did not answer and Shizuku is not running."
            else -> "Root access: none"
        }
        if (!Build.MODEL.contains("Thor", ignoreCase = true)) {
            lines += "⚠ This is not an AYN Thor (${Build.MODEL}). Nothing here has been tested on it."
        }
        if (status != null) {
            lines += "Firmware: ${status.build}" + if (status.build in Gate.TESTED_BUILDS) " (tested)" else ""
            if (status.build !in Gate.TESTED_BUILDS) lines += "⚠ Untested firmware. The fixes may not work, or may not be needed."
            lines += "Doze: " + when {
                status.deepEnabled -> "deep enabled"
                status.lightEnabled -> "light only"
                else -> "off"
            } + (if (status.forced) ", forced" else "") + " (${status.state})"
            lines += "Idle recompile blocked: ${if (status.bgDexopt == "speed" && status.cutoff == "0") "yes" else "no"}"
            lines += "Safe from AYN Game Assistant's app cleaning: ${if (status.protected) "yes" else "no"}"
            lines += "First maintenance window: " + (status.idleTo.toLongOrNull()?.let { "after ${it / 3_600_000} h" } ?: "stock (1 h)")
            if (Prefs.enabled(c) && cfg.fwGuard && status.build != Prefs.build(c)) {
                lines += "⚠ Firmware changed since BetterSuspend was switched on. Doze stays off until you switch it off and on again."
            }
        }
        if (Prefs.enabled(c) && cfg.deep && !cfg.blockRecompile) lines += "⚠ Recompile block is off, so only light Doze is used."
        if (Prefs.enabled(c) && cfg.idleHours == 0 && cfg.useDeep) lines += "⚠ Stock maintenance windows have killed suspended games in testing."
        Prefs.lastError(c).takeIf { it.isNotEmpty() }?.let { lines += "⚠ Last problem: $it" }
        lines += "Tip: leave the game on the top screen as the last thing you touched before closing the lid."
        return lines
    }

    private fun refresh() {
        val c = context?.applicationContext ?: return
        if (worker.isShutdown) return
        worker.execute {
            val cfg = Config.load(c)
            val gate = Gate(cfg)
            val status = gate.status()
            val lines = statusLines(c, cfg, gate, status)
            val sessions = Prefs.sessions(c).ifEmpty { listOf("None yet.") }
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                find<Preference>("status").summary = lines.joinToString("\n")
                find<SwitchPreferenceCompat>("enabled").isChecked = Prefs.enabled(c)
                find<Preference>("grant_shizuku").isVisible = ShizukuBackend.running() && !ShizukuBackend.ready()
                find<Preference>("sessions").summary = sessions.joinToString("\n")
            }
        }
    }

    private fun diagnostics(): String {
        val c = requireContext().applicationContext
        val cfg = Config.load(c)
        val gate = Gate(cfg)
        val version = c.packageManager.getPackageInfo(c.packageName, 0).versionName
        return buildString {
            appendLine("BetterSuspend $version on ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
            appendLine("Enabled: ${Prefs.enabled(c)}; switched on with firmware: ${Prefs.build(c)}")
            appendLine("Settings: $cfg")
            statusLines(c, cfg, gate, gate.status()).forEach { appendLine(it) }
            appendLine("Sleep sessions:")
            Prefs.sessions(c).forEach { appendLine("  $it") }
        }
    }
}
