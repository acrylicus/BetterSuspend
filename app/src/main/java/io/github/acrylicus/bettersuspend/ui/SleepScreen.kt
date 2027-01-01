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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.acrylicus.bettersuspend.R
import kotlin.math.roundToInt

@Composable
fun SleepScreen(model: Model) {
    val cfg by model.config.collectAsState()
    Page(stringResource(R.string.sleep_title), stringResource(R.string.sleep_subtitle)) {
        item {
            Section(stringResource(R.string.sleep_sec_deep)) {
                SwitchRow(stringResource(R.string.sleep_force_doze), cfg.forceDoze, { model.set("force_doze", it) }, Icons.Outlined.Bedtime,
                    stringResource(if (cfg.forceDoze) R.string.sleep_force_doze_on else R.string.sleep_force_doze_off))
                RowDivider()
                val presets = listOf(
                    0 to stringResource(R.string.sleep_grace_now),
                    5 to stringResource(R.string.unit_s_int, 5),
                    10 to stringResource(R.string.unit_s_int, 10),
                    30 to stringResource(R.string.unit_s_int, 30),
                    60 to stringResource(R.string.unit_min_int, 1),
                    300 to stringResource(R.string.unit_min_int, 5)
                )
                ChoiceRow(
                    // a value carried over from 0.3's slider shows as its own option
                    stringResource(R.string.sleep_grace_period),
                    if (presets.any { it.first == cfg.graceS }) presets else (presets + (cfg.graceS to stringResource(R.string.unit_s_int, cfg.graceS))).sortedBy { it.first },
                    cfg.graceS, { model.set("grace_s", it) },
                    subtitle = stringResource(R.string.sleep_grace_subtitle)
                )
                RowDivider()
                ChoiceRow(stringResource(R.string.sleep_depth), listOf(true to stringResource(R.string.sleep_depth_deep), false to stringResource(R.string.sleep_depth_light)), cfg.deep, { model.set("depth", if (it) "deep" else "light") },
                    subtitle = stringResource(R.string.sleep_depth_subtitle))
                RowDivider()
                SwitchRow(stringResource(R.string.sleep_reforce), cfg.reforce, { model.set("reforce", it) }, Icons.Outlined.DirectionsWalk,
                    stringResource(R.string.sleep_reforce_sub), enabled = cfg.forceDoze && cfg.useDeep)
            }
        }
        item {
            Section(stringResource(R.string.sleep_sec_while), footer = stringResource(R.string.sleep_sec_while_footer)) {
                SwitchRow(stringResource(R.string.sleep_wifi), cfg.sleepWifi, { model.set("sleep_wifi", it) }, Icons.Outlined.Wifi,
                    stringResource(R.string.sleep_wifi_sub))
                RowDivider()
                SwitchRow(stringResource(R.string.sleep_bt), cfg.sleepBluetooth, { model.set("sleep_bt", it) }, Icons.Outlined.Bluetooth,
                    stringResource(R.string.sleep_bt_sub))
                RowDivider()
                SwitchRow(stringResource(R.string.sleep_scan), cfg.sleepScan, { model.set("sleep_scan", it) }, Icons.Outlined.LocationOff,
                    stringResource(R.string.sleep_scan_sub))
                RowDivider()
                SwitchRow(stringResource(R.string.sleep_gms), cfg.holdGms, { model.set("sleep_gms", it) }, Icons.Outlined.Snooze,
                    stringResource(R.string.sleep_gms_sub))
                RowDivider()
                SwitchRow(stringResource(R.string.sleep_saver), cfg.sleepSaver, { model.set("sleep_saver", it) }, Icons.Outlined.BatterySaver,
                    stringResource(R.string.sleep_saver_sub))
            }
        }
        item {
            Section(stringResource(R.string.sleep_sec_cond), footer = stringResource(R.string.sleep_sec_cond_footer)) {
                SwitchRow(stringResource(R.string.sleep_cond_not_charging), cfg.skipCharging, { model.set("cond_skip_charging", it) }, Icons.Outlined.BatteryChargingFull)
                RowDivider()
                BatteryRow(cfg.batteryBelow) { model.set("cond_battery_below", it) }
                RowDivider()
                SwitchRow(stringResource(R.string.sleep_cond_saver), cfg.onlyWithSaver && !cfg.sleepSaver, { model.set("cond_saver_only", it) }, Icons.Outlined.BatterySaver,
                    if (cfg.sleepSaver) stringResource(R.string.sleep_cond_saver_conflict) else null, enabled = !cfg.sleepSaver)
                RowDivider()
                SwitchRow(stringResource(R.string.sleep_cond_window), cfg.schedule, { model.set("cond_schedule", it) }, Icons.Outlined.Schedule,
                    stringResource(R.string.sleep_cond_window_val, clock(cfg.scheduleFrom), clock(cfg.scheduleTo)))
                if (cfg.schedule) Row(Modifier.fillMaxWidth().padding(start = 72.dp, end = 16.dp, bottom = 8.dp)) {
                    TimeButton(stringResource(R.string.sleep_cond_from, clock(cfg.scheduleFrom)), cfg.scheduleFrom) { model.set("cond_from", it) }
                    TimeButton(stringResource(R.string.sleep_cond_to, clock(cfg.scheduleTo)), cfg.scheduleTo) { model.set("cond_to", it) }
                }
            }
        }
        item {
            Section(stringResource(R.string.sleep_sec_wake)) {
                SwitchRow(stringResource(R.string.sleep_wake_summary), cfg.wakeSummary, { model.set("wake_summary", it) }, Icons.Outlined.Notifications,
                    stringResource(R.string.sleep_wake_summary_sub))
            }
        }
        item {
            Section(stringResource(R.string.sleep_sec_safety), footer = stringResource(R.string.sleep_sec_safety_footer)) {
                SwitchRow(stringResource(R.string.sleep_warn_awake), cfg.keptAwakeWarn, { model.set("kept_awake_warn", it) }, Icons.Outlined.NotificationsActive,
                    stringResource(R.string.sleep_warn_awake_sub))
                RowDivider()
                ChoiceRow(
                    stringResource(R.string.sleep_close_awake), listOf(
                        0 to stringResource(R.string.sleep_close_never),
                        30 to stringResource(R.string.unit_min_int, 30),
                        60 to stringResource(R.string.unit_h_int, 1),
                        120 to stringResource(R.string.unit_h_int, 2)
                    ),
                    cfg.keptAwakeClose, { model.set("kept_awake_close", it) },
                    subtitle = stringResource(R.string.sleep_close_awake_sub)
                )
                RowDivider()
                ChoiceRow(
                    stringResource(R.string.sleep_low_battery), listOf(0 to stringResource(R.string.sleep_close_never), 3 to "3%", 5 to "5%", 10 to "10%"),
                    cfg.lowBatteryOff, { model.set("low_battery_off", it) },
                    subtitle = stringResource(R.string.sleep_low_battery_sub)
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
                Text(stringResource(R.string.sleep_cond_battery), style = MaterialTheme.typography.bodyLarge)
                Text(if (v.roundToInt() in 1..99) "${v.roundToInt()}%" else stringResource(R.string.sleep_cond_battery_any),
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
