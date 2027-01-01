package io.github.acrylicus.bettersuspend.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.acrylicus.bettersuspend.R
import io.github.acrylicus.bettersuspend.data.Session
import io.github.acrylicus.bettersuspend.data.Sessions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun StatsScreen(model: Model) {
    val sessions by model.sessions.collectAsState()
    val awake by model.awake.collectAsState()
    // the timeline's span and last day, kept across tab switches and rotation
    var spanName by rememberSaveable { mutableStateOf(Span.Week.name) }
    var endDay by rememberSaveable { mutableStateOf(java.time.LocalDate.now().toEpochDay()) }
    val window = Window(Span.valueOf(spanName), java.time.LocalDate.ofEpochDay(endDay))
    var confirm by remember { mutableStateOf(false) }
    val usable = Sessions.usable(sessions)
    val avg = Sessions.averageRate(sessions)
    val deep = usable.mapNotNull { it.deepSleepPct }.takeIf { it.isNotEmpty() }?.average()

    Page(stringResource(R.string.stats_title), stringResource(R.string.stats_subtitle)) {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile(stringResource(R.string.home_avg_drain), avg?.let { stringResource(R.string.home_pct_h_fmt).format(it) } ?: "—", Modifier.weight(1f))
                StatTile(stringResource(R.string.home_full_standby), avg?.takeIf { it > 0 }?.let { "≈ " + hours(100 / it) } ?: "—", Modifier.weight(1f))
                StatTile(stringResource(R.string.stats_cpu_asleep), deep?.let { "%.0f%%".format(it) } ?: "—", Modifier.weight(1f), note = stringResource(R.string.stats_of_sleep_time))
                StatTile(stringResource(R.string.stats_tracked), hours(usable.sumOf { it.hours }), Modifier.weight(1f), note = stringResource(R.string.stats_sleeps_count, usable.size))
            }
        }
        if (sessions.isNotEmpty() || awake.isNotEmpty()) item {
            SleepTimeline(sessions, awake, window) { sp, end -> spanName = sp.name; endDay = end.toEpochDay() }
        }
        val shown = sessions.filter { window.contains(it) }
        if (sessions.isEmpty()) item {
            Notice(stringResource(R.string.stats_empty), Icons.Outlined.Info)
        } else if (shown.isNotEmpty()) item {
            Section(stringResource(R.string.stats_sleeps_period)) {
                shown.take(60).forEachIndexed { i, s ->
                    if (i > 0) RowDivider()
                    SessionRow(s)
                }
            }
        }
        if (sessions.isNotEmpty()) item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { confirm = true }) { Text(stringResource(R.string.stats_clear_history)) }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        confirmButton = { TextButton(onClick = { model.clearSessions(); confirm = false }) { Text(stringResource(R.string.action_clear)) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.action_cancel)) } },
        title = { Text(stringResource(R.string.stats_clear_title)) },
        text = { Text(stringResource(R.string.stats_clear_text)) }
    )
}

@Composable
private fun SessionRow(s: Session) {
    val fmt = remember { SimpleDateFormat("EEE d MMM, HH:mm", Locale.getDefault()) }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(fmt.format(Date(s.start)), style = MaterialTheme.typography.bodyLarge)
            Text(
                listOfNotNull(
                    hours(s.hours),
                    if (s.charged) stringResource(R.string.stats_charged) else "%.0f mAh".format(s.usedMah),
                    s.deepSleepPct?.let { stringResource(R.string.stats_cpu_asleep_pct, it) },
                    s.reforces.takeIf { it > 0 }?.let { stringResource(R.string.stats_back_to_sleep_x, it) },
                ).joinToString("  ·  "),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(12.dp))
        when {
            s.charged -> Tag(stringResource(R.string.stats_charging))
            s.pctPerHour != null -> Text(stringResource(R.string.home_pct_h_fmt).format(s.pctPerHour), style = MaterialTheme.typography.titleMedium)
            else -> Text("—", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
