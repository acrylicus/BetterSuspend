package io.github.acrylicus.bettersuspend.ui

import android.app.TimePickerDialog
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BatteryChargingFull
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Battery3Bar
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.DirectionsWalk
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
fun SleepScreen(model: Model) {
    val cfg by model.config.collectAsState()
    Page("Sleep", "What happens when the screen turns off") {
        item {
            Section("Deep sleep") {
                SwitchRow("Deep sleep when the screen turns off", cfg.forceDoze, { model.set("force_doze", it) }, Icons.Outlined.Bedtime,
                    if (cfg.forceDoze) "Starts after the grace period below." else "Off: Android starts deep sleep on its own, after about an hour.")
                RowDivider()
                val presets = listOf(0 to "Now", 5 to "5 s", 10 to "10 s", 30 to "30 s", 60 to "1 min", 300 to "5 min")
                ChoiceRow(
                    // a value carried over from 0.3's slider shows as its own option
                    "Grace period", if (presets.any { it.first == cfg.graceS }) presets else (presets + (cfg.graceS to "${cfg.graceS} s")).sortedBy { it.first },
                    cfg.graceS, { model.set("grace_s", it) },
                    subtitle = "How long to wait after the screen turns off. Avoids acting on a quick tap of Power."
                )
                RowDivider()
                ChoiceRow("Depth", listOf(true to "Deep", false to "Light"), cfg.deep, { model.set("depth", if (it) "deep" else "light") },
                    subtitle = "Your game stays open with either. Deep saves the most battery. Light saves less and lets apps check in every few minutes.")
                RowDivider()
                SwitchRow("Back to sleep after movement", cfg.reforce, { model.set("reforce", it) }, Icons.Outlined.DirectionsWalk,
                    "A backup: if Android leaves deep sleep on its own while the Thor sleeps (movement can do that), this puts it straight back. It never wakes the Thor or turns the screen on.", enabled = cfg.forceDoze && cfg.useDeep)
            }
        }
        item {
            Section("While asleep", footer = "Each one is put back on wake, only if BetterSuspend changed it.") {
                SwitchRow("Turn off Wi-Fi", cfg.sleepWifi, { model.set("sleep_wifi", it) }, Icons.Outlined.Wifi,
                    "Wireless debugging is switched back on too, if it was on.")
                RowDivider()
                SwitchRow("Turn off Bluetooth", cfg.sleepBluetooth, { model.set("sleep_bt", it) }, Icons.Outlined.Bluetooth,
                    "Controllers and headphones disconnect while it sleeps.")
                RowDivider()
                SwitchRow("Turn off location and scanning", cfg.sleepScan, { model.set("sleep_scan", it) }, Icons.Outlined.LocationOff,
                    "Apps' location requests, and the Wi-Fi and Bluetooth scanning Android keeps doing even with them off.")
                RowDivider()
                SwitchRow("Hold Google Play services until wake", cfg.holdGms, { model.set("sleep_gms", it) }, Icons.Outlined.Snooze,
                    "Usually the busiest background waker. Its notifications and syncs arrive when it wakes instead.")
                RowDivider()
                SwitchRow("Turn on Battery Saver", cfg.sleepSaver, { model.set("sleep_saver", it) }, Icons.Outlined.BatterySaver,
                    "Its dark theme stays off: switching themes restarts open apps, including your game.")
            }
        }
        item {
            Section("Only do these when", footer = "Applies to the while-asleep list, paused apps and syncs. Deep sleep always runs.") {
                SwitchRow("Not charging", cfg.skipCharging, { model.set("cond_skip_charging", it) }, Icons.Outlined.BatteryChargingFull)
                RowDivider()
                BatteryRow(cfg.batteryBelow) { model.set("cond_battery_below", it) }
                RowDivider()
                SwitchRow("Battery Saver is already on", cfg.onlyWithSaver && !cfg.sleepSaver, { model.set("cond_saver_only", it) }, Icons.Outlined.BatterySaver,
                    if (cfg.sleepSaver) "Not with \"Turn on Battery Saver\" above: it would never turn on." else null, enabled = !cfg.sleepSaver)
                RowDivider()
                SwitchRow("Within a time window", cfg.schedule, { model.set("cond_schedule", it) }, Icons.Outlined.Schedule,
                    "${clock(cfg.scheduleFrom)} to ${clock(cfg.scheduleTo)}")
                if (cfg.schedule) Row(Modifier.fillMaxWidth().padding(start = 72.dp, end = 16.dp, bottom = 8.dp)) {
                    TimeButton("From ${clock(cfg.scheduleFrom)}", cfg.scheduleFrom) { model.set("cond_from", it) }
                    TimeButton("To ${clock(cfg.scheduleTo)}", cfg.scheduleTo) { model.set("cond_to", it) }
                }
            }
        }
        item {
            Section("When it wakes") {
                SwitchRow("Show a summary", cfg.wakeSummary, { model.set("wake_summary", it) }, Icons.Outlined.Notifications,
                    "How long it slept, battery used and what woke it, in a notification.")
            }
        }
        item {
            Section("Safety", footer = "Powering off closes the game, but Wi-Fi and everything else is put back first, so the Thor starts up normally.") {
                SwitchRow("Warn when the Thor can't sleep", cfg.keptAwakeWarn, { model.set("kept_awake_warn", it) }, Icons.Outlined.NotificationsActive,
                    "A notification with a sound when an app keeps the Thor awake for 5 minutes with the screen off, or the battery goes fast while asleep. Not while charging.")
                RowDivider()
                ChoiceRow(
                    "Close an app that keeps the Thor awake", listOf(0 to "Never", 30 to "30 min", 60 to "1 h", 120 to "2 h"),
                    cfg.keptAwakeClose, { model.set("kept_awake_close", it) },
                    subtitle = "A game that leaves its sound running stops the Thor sleeping all night. Closing it loses anything unsaved. " +
                        "Never closed: apps playing media, apps you keep running, apps that came with the Thor, and anything while charging."
                )
                RowDivider()
                ChoiceRow(
                    "Power off when the battery runs low", listOf(0 to "Never", 3 to "3%", 5 to "5%", 10 to "10%"),
                    cfg.lowBatteryOff, { model.set("low_battery_off", it) },
                    subtitle = "Only while asleep and not charging. Stops a forgotten Thor running down to empty."
                )
            }
        }
    }
}

@Composable
private fun BatteryRow(value: Int, onChange: (Int) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RowIcon(Icons.Outlined.Battery3Bar)
            Column(Modifier.padding(start = 16.dp).weight(1f)) {
                Text("Battery at or below", style = MaterialTheme.typography.bodyLarge)
                Text(if (v.roundToInt() in 1..99) "${v.roundToInt()}%" else "Any level",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Slider(v, { v = it }, valueRange = 0f..100f, steps = 19, onValueChangeFinished = { onChange(v.roundToInt().let { if (it >= 100) 0 else it }) },
            modifier = Modifier.padding(start = 56.dp))
    }
}

@Composable
private fun TimeButton(label: String, minutes: Int, onPick: (Int) -> Unit) {
    val c = LocalContext.current
    TextButton(onClick = {
        TimePickerDialog(c, { _, h, m -> onPick(h * 60 + m) }, minutes / 60, minutes % 60, true).show()
    }) { Text(label) }
}

fun clock(m: Int) = "%02d:%02d".format(m / 60, m % 60)
