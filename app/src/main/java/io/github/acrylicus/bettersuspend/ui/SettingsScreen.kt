package io.github.acrylicus.bettersuspend.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.ListAlt
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.acrylicus.bettersuspend.BuildConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(model: Model, requestShizuku: () -> Unit) {
    val cfg by model.config.collectAsState()
    val st by model.status.collectAsState()
    val update by model.update.collectAsState()
    var showLog by remember { mutableStateOf(false) }
    var confirmRevert by remember { mutableStateOf(false) }
    val c = LocalContext.current

    Page("Settings") {
        item {
            Section("Protection", footer = "These keep a suspended game alive in deep sleep on the Thor.") {
                SwitchRow("Block the idle-time app recompile", cfg.blockRecompile, { model.set("block_recompile", it) }, Icons.Outlined.Build,
                    "When deep sleep starts, Qualcomm's software recompiles apps, and the memory that takes closes a suspended game. This stops it.")
                RowDivider()
                ChoiceRow("First catch-up after", listOf(24 to "24 h", 12 to "12 h", 6 to "6 h", 0 to "Stock"), cfg.idleHours,
                    { model.set("idle_hours", it.toString()) },
                    subtitle = "While asleep, Android wakes now and then to run everything it held back, and that rush can close your game. This sets when the first one comes. Stock is about an hour.")
                RowDivider()
                SwitchRow("Pause after a firmware update", cfg.fwGuard, { model.set("fw_guard", it) }, Icons.Outlined.Shield,
                    "The fixes depend on this firmware. After an update, deep sleep stays off until you switch it on again.")
                RowDivider()
                SwitchRow("Start at boot", cfg.startAtBoot, { model.set("start_at_boot", it) }, Icons.Outlined.PowerSettingsNew)
                RowDivider()
                InfoRow("Safe from Game Assistant's cleaning", if (st.gate?.protected == true) "Yes" else "No", Icons.Outlined.Security,
                    "AYN's Game Assistant stops background apps; BetterSuspend adds itself to its keep list.")
            }
        }
        item {
            Section("Root access") {
                ChoiceRow("How BetterSuspend gets root", listOf("auto" to "Automatic", "pservice" to "AYN service", "shizuku" to "Shizuku"),
                    cfg.backend, { model.set("backend", it) })
                RowDivider()
                InfoRow("Now using", st.root ?: "Nothing", Icons.Outlined.Security,
                    when {
                        st.root != null -> null
                        st.shizukuRunning -> "Shizuku is running but hasn't been granted to BetterSuspend."
                        else -> (st.rootProblem ?: "The AYN root service didn't answer.") + " Shizuku isn't running."
                    })
                if (st.root == null && st.shizukuRunning) Row(Modifier.padding(start = 72.dp, bottom = 12.dp)) {
                    Button(onClick = requestShizuku) { Text("Grant Shizuku access") }
                }
            }
        }
        item {
            Section("Updates") {
                SwitchRow("Check for updates when opened", cfg.checkUpdates, { model.set("check_updates", it) }, Icons.Outlined.SystemUpdate,
                    if (model.viaObtainium) "Installed with Obtainium, which tells you about new versions; BetterSuspend won't prompt as well."
                    else "Shows what's new and offers to update when there's a new version.")
                RowDivider()
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    when (val u = update) {
                        UpdateState.Idle -> OutlinedButton(onClick = { model.checkUpdate() }) { Text("Check now") }
                        UpdateState.Checking -> Text("Checking…", style = MaterialTheme.typography.bodyMedium)
                        UpdateState.UpToDate -> Row {
                            Text("Up to date (${BuildConfig.VERSION_NAME})", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(top = 10.dp))
                            TextButton(onClick = { model.checkUpdate() }) { Text("Check again") }
                        }
                        is UpdateState.Available -> Column {
                            Text("Version ${u.r.version} is available", style = MaterialTheme.typography.bodyLarge)
                            u.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp)) }
                            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Button(onClick = { model.installUpdate(u.r) }) { Text("Download and install") }
                                TextButton(onClick = { model.showWhatsNew() }, modifier = Modifier.padding(start = 8.dp)) { Text("What's new") }
                            }
                        }
                        is UpdateState.Downloading -> Column {
                            Text("Downloading ${u.r.version}…", style = MaterialTheme.typography.bodyMedium)
                            LinearProgressIndicator(progress = { u.progress }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                        }
                        is UpdateState.Failed -> Row {
                            Text(u.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f).padding(top = 10.dp))
                            TextButton(onClick = { model.checkUpdate() }) { Text("Try again") }
                        }
                    }
                }
            }
        }
        item {
            Section("Troubleshooting") {
                InfoRow("Activity log", null, Icons.Outlined.ListAlt, "What BetterSuspend did, newest first") { showLog = true }
                RowDivider()
                InfoRow("Copy diagnostics", null, Icons.Outlined.ContentCopy, "Settings, status and recent sleeps, for a bug report") { model.copyDiagnostics() }
                RowDivider()
                InfoRow("Revert everything to stock", null, Icons.Outlined.RestartAlt, "Switch off and put the Thor's own settings back") { confirmRevert = true }
            }
        }
        item {
            Section("About") {
                InfoRow("BetterSuspend ${BuildConfig.VERSION_NAME}", null, Icons.Outlined.Info, "MIT licence · github.com/acrylicus/BetterSuspend") {
                    c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/acrylicus/BetterSuspend")))
                }
                RowDivider()
                InfoRow("Grace period", "${cfg.graceS} s", Icons.Outlined.Timer, "Change it under Sleep")
            }
        }
    }

    if (showLog) LogDialog(model) { showLog = false }
    if (confirmRevert) AlertDialog(
        onDismissRequest = { confirmRevert = false },
        confirmButton = { TextButton(onClick = { model.revertToStock(); confirmRevert = false }) { Text("Revert") } },
        dismissButton = { TextButton(onClick = { confirmRevert = false }) { Text("Cancel") } },
        title = { Text("Revert everything to stock?") },
        text = { Text("BetterSuspend switches off, and every system setting it changed goes back to how the Thor shipped.") }
    )
}

@Composable
private fun LogDialog(model: Model, onClose: () -> Unit) {
    val log by model.log.collectAsState()
    val fmt = remember { SimpleDateFormat("d MMM HH:mm:ss", Locale.getDefault()) }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
        dismissButton = { TextButton(onClick = { model.clearLog() }) { Text("Clear") } },
        title = { Text("Activity log") },
        text = {
            if (log.isEmpty()) Text("Nothing yet.")
            else LazyColumn(Modifier.heightIn(max = 360.dp)) {
                items(log) { e ->
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(fmt.format(Date(e.time)), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(e.text, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    )
}
