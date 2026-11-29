package io.github.acrylicus.bettersuspend.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import io.github.acrylicus.bettersuspend.sleep.InstalledApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class AppList(val key: String, val title: String, val other: String) {
    Keep("allow_apps", "Keep running while asleep", "close_apps"),
    Close("close_apps", "Close while asleep", "allow_apps"),
}

/** The Apps tab's "Any app" section: two hand-picked lists of installed apps. */
@Composable
fun AnyAppSection(model: Model) {
    val cfg by model.config.collectAsState()
    var open by remember { mutableStateOf<AppList?>(null) }
    Section("Any app", footer = "Deep sleep already holds back ordinary apps. Use these for the few that need to keep going, or that drain the battery anyway.") {
        InfoRow("Keep running while asleep", count(cfg.allowApps.size), Icons.Outlined.NotificationsActive,
            "Notifications, downloads and music keep working for these.") { open = AppList.Keep }
        RowDivider()
        InfoRow("Close while asleep", count(cfg.closeApps.size), Icons.Outlined.Block,
            "Closed when the Thor sleeps, and started again when you open them. Your game is never closed.") { open = AppList.Close }
    }
    open?.let { list ->
        val chosen = if (list == AppList.Keep) cfg.allowApps else cfg.closeApps
        val taken = if (list == AppList.Keep) cfg.closeApps else cfg.allowApps
        AppPickerDialog(list.title, chosen, taken, takenNote = if (list == AppList.Keep) "In Close while asleep" else "In Keep running while asleep",
            onDone = { model.set(list.key, it); open = null }, onCancel = { open = null })
    }
}

private fun count(n: Int) = when (n) { 0 -> "None"; 1 -> "1 app"; else -> "$n apps" }

@Composable
private fun AppPickerDialog(
    title: String, chosen: Set<String>, taken: Set<String>, takenNote: String,
    onDone: (Set<String>) -> Unit, onCancel: () -> Unit,
) {
    val c = LocalContext.current
    val apps by produceState<List<InstalledApps.App>?>(null) { value = withContext(Dispatchers.IO) { InstalledApps.list(c) } }
    var picked by remember { mutableStateOf(chosen) }
    var query by remember { mutableStateOf("") }
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().fillMaxHeight().padding(24.dp)) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(title, style = MaterialTheme.typography.headlineSmall)
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) }, placeholder = { Text("Search apps") })
                Box(Modifier.fillMaxWidth().weight(1f)) {  // the list takes what's left, so the buttons always show
                    val list = apps
                    if (list == null) CircularProgressIndicator(Modifier.align(Alignment.Center))
                    else LazyColumn(Modifier.fillMaxSize()) {
                        val shown = list.filter { query.isBlank() || it.label.contains(query, true) || it.pkg.contains(query, true) }
                            .sortedBy { it.pkg !in chosen }  // already-picked apps first
                        items(shown, key = { it.pkg }) { app ->
                            val blocked = app.pkg in taken
                            val on = app.pkg in picked
                            Row(
                                Modifier.fillMaxWidth().clickable(enabled = !blocked) { picked = if (on) picked - app.pkg else picked + app.pkg }
                                    .padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                AppIcon(app.pkg)
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(app.label, style = MaterialTheme.typography.bodyLarge)
                                    if (blocked) Text(takenNote, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Checkbox(on, { picked = if (it) picked + app.pkg else picked - app.pkg }, enabled = !blocked)
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onCancel) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { onDone(picked) }) { Text("Done") }
                }
            }
        }
    }
}

@Composable
private fun AppIcon(pkg: String) {
    val c = LocalContext.current
    val icon by produceState<ImageBitmap?>(null, pkg) {
        value = withContext(Dispatchers.IO) {
            runCatching { c.packageManager.getApplicationIcon(pkg).toBitmap(96, 96).asImageBitmap() }.getOrNull()
        }
    }
    Box(Modifier.size(36.dp)) { icon?.let { Image(it, null, Modifier.size(36.dp)) } }
}
