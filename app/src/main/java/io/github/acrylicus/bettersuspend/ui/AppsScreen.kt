package io.github.acrylicus.bettersuspend.ui

import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.SyncLock
import androidx.compose.material.icons.outlined.Update
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import io.github.acrylicus.bettersuspend.sleep.AppIntegration
import io.github.acrylicus.bettersuspend.sleep.Apps
import io.github.acrylicus.bettersuspend.sleep.RaOfflineProxy
import kotlin.math.roundToInt

@Composable
fun AppsScreen(model: Model) {
    val cfg by model.config.collectAsState()
    val c = LocalContext.current
    val status by model.status.collectAsState()  // refreshed every few seconds: picks up newly installed apps
    val list = remember(status) { Apps.all.map { it to it.installed(c) } }
    val syncers = list.filter { (a, pkg) -> a.syncs && a.id in cfg.apps && pkg != null }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    Page("Apps", "Pause background apps while the Thor sleeps") {
        item { AnyAppSection(model) }
        item {
            Section("Pause while asleep", footer = "Each app is put back exactly as it was on wake.") {
                list.sortedBy { it.second == null }.forEachIndexed { i, (a, pkg) ->
                    if (i > 0) RowDivider()
                    AppRow(a, pkg, a.id in cfg.apps) { on ->
                        if (on && a == RaOfflineProxy && c.checkSelfPermission(RaOfflineProxy.PERMISSION) != PackageManager.PERMISSION_GRANTED) {
                            askPermission.launch(RaOfflineProxy.PERMISSION)
                        }
                        model.setApp(a.id, on)
                    }
                }
            }
        }
        item {
            Section("Sync", footer = if (syncers.isEmpty()) "Turn on a sync app above to use these." else
                "Syncs: ${syncers.joinToString { it.first.label }}. Wi-Fi comes back for the sync if BetterSuspend turned it off.") {
                val on = syncers.isNotEmpty()
                SwitchRow("Sync before sleeping", cfg.syncBefore, { model.set("sync_before", it) }, Icons.Outlined.SyncLock,
                    "Lets them finish a sync after the screen turns off, then pauses them.", enabled = on)
                RowDivider()
                SwitchRow("Sync after waking", cfg.syncAfter, { model.set("sync_after", it) }, Icons.Outlined.Sync, enabled = on)
                RowDivider()
                SwitchRow("Sync while asleep", cfg.syncPeriodic, { model.set("sync_periodic", it) }, Icons.Outlined.Update,
                    "Every ${cfg.syncEveryH} h, leaves deep sleep briefly to sync.", enabled = on)
                if (cfg.syncPeriodic && on) NumberSlider("Every", cfg.syncEveryH, 1..24, "h") { model.set("sync_every_h", it) }
                if (on && (cfg.syncBefore || cfg.syncAfter || cfg.syncPeriodic)) {
                    RowDivider()
                    NumberSlider("Each sync runs for", cfg.syncMinutes, 1..30, "min") { model.set("sync_minutes", it) }
                }
            }
        }
    }
}

@Composable
private fun AppRow(a: AppIntegration, pkg: String?, on: Boolean, onChange: (Boolean) -> Unit) {
    val c = LocalContext.current
    var open by remember { mutableStateOf(false) }
    val icon = remember(pkg) { pkg?.let { runCatching { c.packageManager.getApplicationIcon(it).toBitmap(96, 96).asImageBitmap() }.getOrNull() } }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Image(icon, null, Modifier.size(40.dp)) else RowIcon(Icons.Outlined.Apps, enabled = false)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(a.label, style = MaterialTheme.typography.bodyLarge)
                Text(if (pkg == null) "Not installed" else "Installed" + (a.version(c)?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, "Setup", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(12.dp))
            Switch(on && pkg != null, onChange, enabled = pkg != null)
        }
        if (open) Text(a.setup, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 72.dp, end = 16.dp, bottom = 12.dp))
    }
}

@Composable
fun NumberSlider(title: String, value: Int, range: IntRange, unit: String, onChange: (Int) -> Unit) {
    var v by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(start = 72.dp, end = 16.dp, top = 4.dp, bottom = 8.dp)) {
        Text("$title ${v.roundToInt()} $unit", style = MaterialTheme.typography.bodyMedium)
        Slider(v, { v = it }, valueRange = range.first.toFloat()..range.last.toFloat(), steps = range.last - range.first - 1,
            onValueChangeFinished = { onChange(v.roundToInt()) })
    }
}
