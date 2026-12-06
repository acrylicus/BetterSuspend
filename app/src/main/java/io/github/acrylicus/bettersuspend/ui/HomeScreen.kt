package io.github.acrylicus.bettersuspend.ui

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.BatterySaver
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.acrylicus.bettersuspend.data.Config
import io.github.acrylicus.bettersuspend.data.Sessions
import io.github.acrylicus.bettersuspend.doze.DozeGate

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(model: Model, go: (Tab) -> Unit) {
    val cfg by model.config.collectAsState()
    val st by model.status.collectAsState()
    val sessions by model.sessions.collectAsState()
    val busy by model.busy.collectAsState()

    Page("BetterSuspend") {
        item { Hero(cfg, st, busy) { model.setEnabled(it) } }

        val last = sessions.firstOrNull { !it.charged && it.pctPerHour != null }
        val avg = Sessions.averageRate(sessions)  // same sessions as the Stats tab
        if (last != null || avg != null) item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), maxItemsInEachRow = 3) {
                val tile = Modifier.weight(1f)
                if (last != null) StatTile("Last sleep", hours(last.hours), tile, note = "%.2f %% an hour".format(last.pctPerHour))
                if (avg != null) StatTile("Average drain", "%.2f %%/h".format(avg), tile, note = "lid closed")
                if (avg != null && avg > 0) StatTile("Full-charge standby", hours(100 / avg), tile, note = "at that rate")
            }
        }

        warnings(cfg, st).forEach { (text, error) ->
            item { Notice(text, if (error) Icons.Outlined.ErrorOutline else Icons.Outlined.Info, error) }
        }

        item {
            Section("While asleep") {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    val on = buildList {
                        if (cfg.sleepWifi) add("Wi-Fi off" to Icons.Outlined.Wifi)
                        if (cfg.sleepBluetooth) add("Bluetooth off" to Icons.Outlined.Bluetooth)
                        if (cfg.sleepSaver) add("Battery Saver" to Icons.Outlined.BatterySaver)
                        if (cfg.sleepScan) add("Location off" to Icons.Outlined.LocationOff)
                        if (cfg.holdGms) add("Play services held" to Icons.Outlined.Snooze)
                        if (cfg.apps.isNotEmpty()) add("${cfg.apps.size} app${if (cfg.apps.size > 1) "s" else ""} paused" to Icons.Outlined.Apps)
                        if (cfg.closeApps.isNotEmpty()) add("${cfg.closeApps.size} closed" to Icons.Outlined.Block)
                        if (cfg.allowApps.isNotEmpty()) add("${cfg.allowApps.size} kept running" to Icons.Outlined.NotificationsActive)
                    }
                    Text(
                        if (on.isEmpty()) "Only deep sleep. Wi-Fi, Bluetooth and apps are left as they are."
                        else "Deep sleep, plus:",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (on.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        on.forEach { (label, icon) ->
                            AssistChip(onClick = { go(if (label.contains("app")) Tab.Apps else Tab.Sleep) }, label = { Text(label) },
                                leadingIcon = { Icon(icon, null, Modifier.size(AssistChipDefaults.IconSize)) })
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { go(Tab.Sleep) }) { Text("Change") }
                    }
                }
            }
        }
    }
}

@Composable
private fun Hero(cfg: Config, st: Status, busy: Boolean, onToggle: (Boolean) -> Unit) {
    val noRoot = st.loaded && st.root == null
    val problem = st.error.isNotEmpty() && (cfg.enabled || !noRoot)
    val (title, text) = when {
        !st.loaded -> "Checking…" to "Looking for root access."
        noRoot && !cfg.enabled -> "Needs root access" to ((st.rootProblem ?: "The Thor's built-in root service didn't answer.") +
            " Or start Shizuku and allow BetterSuspend (Settings › Root access).")
        problem -> (if (cfg.enabled) "Needs attention" else "Couldn't switch on") to st.error
        !cfg.enabled -> "Off" to "The Thor sleeps the stock way, with no deep sleep."
        cfg.forceDoze -> "Ready" to "Close the lid: deep sleep starts after ${grace(cfg.graceS)}, and your game stays put."
        else -> "Ready" to "Deep sleep starts on Android's own schedule, after about an hour."
    }
    val container = when {
        problem -> MaterialTheme.colorScheme.errorContainer
        cfg.enabled -> MaterialTheme.colorScheme.primaryContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val onContainer = when {
        problem -> MaterialTheme.colorScheme.onErrorContainer
        cfg.enabled -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(shape = MaterialTheme.shapes.extraLarge, color = container, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
            MoonBadge(size = 56, active = cfg.enabled)
            Spacer(Modifier.width(20.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.headlineSmall, color = onContainer)
                Text(text, style = MaterialTheme.typography.bodyMedium, color = onContainer.copy(alpha = 0.8f))
            }
            Spacer(Modifier.width(16.dp))
            if (busy) CircularProgressIndicator(Modifier.size(32.dp))
            else Switch(checked = cfg.enabled, onCheckedChange = onToggle, enabled = st.loaded && (cfg.enabled || !noRoot))
        }
    }
}

private fun grace(s: Int) = when {
    s <= 0 -> "a moment"
    s < 60 -> "$s seconds"
    else -> "${s / 60} minute${if (s >= 120) "s" else ""}"
}

/** The things worth telling the user about, as (text, isError). */
private fun warnings(cfg: Config, st: Status): List<Pair<String, Boolean>> = buildList {
    val g = st.gate
    if (!Build.MODEL.contains("Thor", ignoreCase = true)) add("This isn't an AYN Thor (${Build.MODEL}). Nothing here has been tested on it." to true)
    if (g != null && g.build !in DozeGate.TESTED_BUILDS) add("Untested firmware (${g.build}). The fixes may not work, or may not be needed." to false)
    if (!cfg.enabled) return@buildList
    if (cfg.enabled && !st.service && st.loaded) add("The background service isn't running. It restarts when you open BetterSuspend; if this stays, switch it off and on." to true)
    if (g != null && !g.protected) add("Not yet on Game Assistant's keep list, so its app cleaning could stop BetterSuspend." to false)
    if (g != null && g.standbyClean) add(
        "AYN's \"Clean process when standby\" is on. While the Thor sleeps, BetterSuspend keeps your game and the apps you keep running out of it" +
            (if (g.standbyCleanProtected) "." else ", but isn't on its ignore list itself yet, so it could be stopped mid-sleep.") to !g.standbyCleanProtected
    )
    if (cfg.deep && !cfg.blockRecompile) add("The recompile block is off, so only light sleep is used: deep sleep would close your game." to false)
    if (cfg.idleHours == 0 && cfg.useDeep) add("With Stock catch-up, Android's wake-ups have closed suspended games in testing." to false)
}
