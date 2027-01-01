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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.acrylicus.bettersuspend.R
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

    val c = LocalContext.current
    Page(stringResource(R.string.app_name)) {
        item { Hero(cfg, st, busy) { model.setEnabled(it) } }

        val last = sessions.firstOrNull { !it.charged && it.pctPerHour != null }
        val avg = Sessions.averageRate(sessions)  // same sessions as the Stats tab
        if (last != null || avg != null) item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp), maxItemsInEachRow = 3) {
                val tile = Modifier.weight(1f)
                if (last != null) StatTile(stringResource(R.string.home_last_sleep), hours(last.hours), tile, note = stringResource(R.string.home_pct_per_hour_fmt).format(last.pctPerHour))
                if (avg != null) StatTile(stringResource(R.string.home_avg_drain), stringResource(R.string.home_pct_h_fmt).format(avg), tile, note = stringResource(R.string.home_lid_closed_note))
                if (avg != null && avg > 0) StatTile(stringResource(R.string.home_full_standby), hours(100 / avg), tile, note = stringResource(R.string.home_at_that_rate))
            }
        }

        warnings(c, cfg, st).forEach { (text, error) ->
            item { Notice(text, if (error) Icons.Outlined.ErrorOutline else Icons.Outlined.Info, error) }
        }

        item {
            Section(stringResource(R.string.home_while_asleep)) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    val on = buildList {
                        if (cfg.sleepWifi) add(Triple(stringResource(R.string.home_chip_wifi_off), Icons.Outlined.Wifi, Tab.Sleep))
                        if (cfg.sleepBluetooth) add(Triple(stringResource(R.string.home_chip_bt_off), Icons.Outlined.Bluetooth, Tab.Sleep))
                        if (cfg.sleepSaver) add(Triple(stringResource(R.string.home_chip_saver), Icons.Outlined.BatterySaver, Tab.Sleep))
                        if (cfg.sleepScan) add(Triple(stringResource(R.string.home_chip_location_off), Icons.Outlined.LocationOff, Tab.Sleep))
                        if (cfg.holdGms) add(Triple(stringResource(R.string.home_chip_gms), Icons.Outlined.Snooze, Tab.Sleep))
                        if (cfg.apps.isNotEmpty()) add(Triple(
                            if (cfg.apps.size == 1) stringResource(R.string.home_chip_apps_paused_one) else stringResource(R.string.home_chip_apps_paused_many, cfg.apps.size),
                            Icons.Outlined.Apps, Tab.Apps
                        ))
                        if (cfg.closeApps.isNotEmpty()) add(Triple(stringResource(R.string.home_chip_apps_closed, cfg.closeApps.size), Icons.Outlined.Block, Tab.Apps))
                        if (cfg.allowApps.isNotEmpty()) add(Triple(stringResource(R.string.home_chip_apps_kept, cfg.allowApps.size), Icons.Outlined.NotificationsActive, Tab.Apps))
                    }
                    Text(
                        if (on.isEmpty()) stringResource(R.string.home_only_deep_sleep)
                        else stringResource(R.string.home_deep_sleep_plus),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (on.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        on.forEach { (label, icon, dest) ->
                            AssistChip(onClick = { go(dest) }, label = { Text(label) },
                                leadingIcon = { Icon(icon, null, Modifier.size(AssistChipDefaults.IconSize)) })
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { go(Tab.Sleep) }) { Text(stringResource(R.string.action_change)) }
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
        !st.loaded -> stringResource(R.string.hero_checking_title) to stringResource(R.string.hero_checking_text)
        noRoot && !cfg.enabled -> stringResource(R.string.hero_needs_root_title) to
            ((st.rootProblem ?: stringResource(R.string.hero_root_default_problem)) + " " + stringResource(R.string.hero_root_shizuku_hint))
        problem -> stringResource(if (cfg.enabled) R.string.hero_needs_attention else R.string.hero_could_not_enable) to st.error
        !cfg.enabled -> stringResource(R.string.hero_off_title) to stringResource(R.string.hero_off_text)
        cfg.forceDoze -> stringResource(R.string.hero_ready_title) to stringResource(R.string.hero_ready_force_doze, grace(cfg.graceS))
        else -> stringResource(R.string.hero_ready_title) to stringResource(R.string.hero_ready_stock_doze)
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

@Composable
private fun grace(s: Int) = when {
    s <= 0 -> stringResource(R.string.grace_moment)
    s < 60 -> stringResource(R.string.grace_seconds, s)
    s < 120 -> stringResource(R.string.grace_minute)
    else -> stringResource(R.string.grace_minutes, s / 60)
}

/** The things worth telling the user about, as (text, isError). */
private fun warnings(c: android.content.Context, cfg: Config, st: Status): List<Pair<String, Boolean>> = buildList {
    val g = st.gate
    if (!Build.MODEL.contains("Thor", ignoreCase = true)) add(c.getString(R.string.warn_not_thor, Build.MODEL) to true)
    if (g != null && g.build !in DozeGate.TESTED_BUILDS) add(c.getString(R.string.warn_untested_fw, g.build) to false)
    if (!cfg.enabled) return@buildList
    if (cfg.enabled && !st.service && st.loaded) add(c.getString(R.string.warn_service_down) to true)
    if (g != null && !g.protected) add(c.getString(R.string.warn_not_protected) to false)
    if (g != null && g.standbyClean) add(
        c.getString(if (g.standbyCleanProtected) R.string.warn_standby_clean_protected else R.string.warn_standby_clean_unprotected) to !g.standbyCleanProtected
    )
    if (cfg.deep && !cfg.blockRecompile) add(c.getString(R.string.warn_recompile_off) to false)
    if (cfg.idleHours == 0 && cfg.useDeep) add(c.getString(R.string.warn_catchup_zero) to false)
}
