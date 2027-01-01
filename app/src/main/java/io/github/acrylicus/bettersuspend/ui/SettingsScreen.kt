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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.acrylicus.bettersuspend.BuildConfig
import io.github.acrylicus.bettersuspend.R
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

    Page(stringResource(R.string.settings_title)) {
        item {
            Section(stringResource(R.string.settings_sec_protection), footer = stringResource(R.string.settings_sec_protection_footer)) {
                SwitchRow(stringResource(R.string.settings_block_recompile), cfg.blockRecompile, { model.set("block_recompile", it) }, Icons.Outlined.Build,
                    stringResource(R.string.settings_block_recompile_sub))
                RowDivider()
                ChoiceRow(stringResource(R.string.settings_first_catchup), listOf(
                    24 to stringResource(R.string.unit_h_int, 24),
                    12 to stringResource(R.string.unit_h_int, 12),
                    6 to stringResource(R.string.unit_h_int, 6),
                    0 to stringResource(R.string.settings_stock)
                ), cfg.idleHours,
                    { model.set("idle_hours", it.toString()) },
                    subtitle = stringResource(R.string.settings_first_catchup_sub))
                RowDivider()
                SwitchRow(stringResource(R.string.settings_fw_guard), cfg.fwGuard, { model.set("fw_guard", it) }, Icons.Outlined.Shield,
                    stringResource(R.string.settings_fw_guard_sub))
                RowDivider()
                SwitchRow(stringResource(R.string.settings_start_at_boot), cfg.startAtBoot, { model.set("start_at_boot", it) }, Icons.Outlined.PowerSettingsNew)
                RowDivider()
                InfoRow(stringResource(R.string.settings_safe_from_ga), stringResource(if (st.gate?.protected == true) R.string.common_yes else R.string.common_no), Icons.Outlined.Security,
                    stringResource(R.string.settings_safe_from_ga_sub))
            }
        }
        item {
            Section(stringResource(R.string.settings_sec_root)) {
                ChoiceRow(stringResource(R.string.settings_root_how), listOf(
                    "auto" to stringResource(R.string.settings_root_auto),
                    "pservice" to stringResource(R.string.settings_root_ayn),
                    "shizuku" to stringResource(R.string.settings_root_shizuku)
                ),
                    cfg.backend, { model.set("backend", it) })
                RowDivider()
                InfoRow(stringResource(R.string.settings_root_using), st.root ?: stringResource(R.string.settings_root_nothing), Icons.Outlined.Security,
                    when {
                        st.root != null -> null
                        st.shizukuRunning -> stringResource(R.string.settings_root_shizuku_ungranted)
                        else -> (st.rootProblem ?: stringResource(R.string.hero_root_default_problem)) + " " + stringResource(R.string.settings_root_shizuku_stopped)
                    })
                if (st.root == null && st.shizukuRunning) Row(Modifier.padding(start = 72.dp, bottom = 12.dp)) {
                    Button(onClick = requestShizuku) { Text(stringResource(R.string.settings_grant_shizuku)) }
                }
            }
        }
        item {
            Section(stringResource(R.string.settings_sec_updates)) {
                SwitchRow(stringResource(R.string.settings_check_updates), cfg.checkUpdates, { model.set("check_updates", it) }, Icons.Outlined.SystemUpdate,
                    stringResource(if (model.viaObtainium) R.string.settings_updates_obtainium else R.string.settings_updates_sub))
                RowDivider()
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    when (val u = update) {
                        UpdateState.Idle -> OutlinedButton(onClick = { model.checkUpdate() }) { Text(stringResource(R.string.settings_check_now)) }
                        UpdateState.Checking -> Text(stringResource(R.string.settings_checking), style = MaterialTheme.typography.bodyMedium)
                        UpdateState.UpToDate -> Row {
                            Text(stringResource(R.string.settings_up_to_date, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(top = 10.dp))
                            TextButton(onClick = { model.checkUpdate() }) { Text(stringResource(R.string.settings_check_again)) }
                        }
                        is UpdateState.Available -> Column {
                            Text(stringResource(R.string.settings_version_available, u.r.version), style = MaterialTheme.typography.bodyLarge)
                            u.error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp)) }
                            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Button(onClick = { model.installUpdate(u.r) }) { Text(stringResource(R.string.settings_download_install)) }
                                TextButton(onClick = { model.showWhatsNew() }, modifier = Modifier.padding(start = 8.dp)) { Text(stringResource(R.string.settings_whats_new)) }
                            }
                        }
                        is UpdateState.Downloading -> Column {
                            Text(stringResource(R.string.settings_downloading, u.r.version), style = MaterialTheme.typography.bodyMedium)
                            LinearProgressIndicator(progress = { u.progress }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                        }
                        is UpdateState.Failed -> Row {
                            Text(u.message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f).padding(top = 10.dp))
                            TextButton(onClick = { model.checkUpdate() }) { Text(stringResource(R.string.action_try_again)) }
                        }
                    }
                }
            }
        }
        item {
            Section(stringResource(R.string.settings_sec_troubleshoot)) {
                InfoRow(stringResource(R.string.settings_activity_log), null, Icons.Outlined.ListAlt, stringResource(R.string.settings_activity_log_sub)) { showLog = true }
                RowDivider()
                InfoRow(stringResource(R.string.settings_copy_diag), null, Icons.Outlined.ContentCopy, stringResource(R.string.settings_copy_diag_sub)) { model.copyDiagnostics() }
                RowDivider()
                InfoRow(stringResource(R.string.settings_revert), null, Icons.Outlined.RestartAlt, stringResource(R.string.settings_revert_sub)) { confirmRevert = true }
            }
        }
        item {
            Section(stringResource(R.string.settings_sec_about)) {
                InfoRow("${stringResource(R.string.app_name)} ${BuildConfig.VERSION_NAME}", null, Icons.Outlined.Info, stringResource(R.string.settings_about_sub)) {
                    c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/acrylicus/BetterSuspend")))
                }
                RowDivider()
                InfoRow(stringResource(R.string.sleep_grace_period), stringResource(R.string.unit_s_int, cfg.graceS), Icons.Outlined.Timer, stringResource(R.string.settings_grace_sub))
            }
        }
    }

    if (showLog) LogDialog(model) { showLog = false }
    if (confirmRevert) AlertDialog(
        onDismissRequest = { confirmRevert = false },
        confirmButton = { TextButton(onClick = { model.revertToStock(); confirmRevert = false }) { Text(stringResource(R.string.settings_revert_confirm)) } },
        dismissButton = { TextButton(onClick = { confirmRevert = false }) { Text(stringResource(R.string.action_cancel)) } },
        title = { Text(stringResource(R.string.settings_revert_title)) },
        text = { Text(stringResource(R.string.settings_revert_text)) }
    )
}

@Composable
private fun LogDialog(model: Model, onClose: () -> Unit) {
    val log by model.log.collectAsState()
    val fmt = remember { SimpleDateFormat("d MMM HH:mm:ss", Locale.getDefault()) }
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_close)) } },
        dismissButton = { TextButton(onClick = { model.clearLog() }) { Text(stringResource(R.string.action_clear)) } },
        title = { Text(stringResource(R.string.settings_activity_log)) },
        text = {
            if (log.isEmpty()) Text(stringResource(R.string.settings_activity_empty))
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
