package io.github.acrylicus.bettersuspend.ui

import androidx.compose.foundation.Canvas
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import io.github.acrylicus.bettersuspend.data.Session
import io.github.acrylicus.bettersuspend.data.Sessions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun StatsScreen(model: Model) {
    val sessions by model.sessions.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    val usable = Sessions.usable(sessions)
    val avg = Sessions.averageRate(sessions)
    val deep = usable.mapNotNull { it.deepSleepPct }.takeIf { it.isNotEmpty() }?.average()

    Page("Stats", "Lid-closed sleeps of an hour or more, without charging") {
        item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile("Average drain", avg?.let { "%.2f %%/h".format(it) } ?: "—", Modifier.weight(1f))
                StatTile("Full-charge standby", avg?.takeIf { it > 0 }?.let { "≈ " + hours(100 / it) } ?: "—", Modifier.weight(1f))
                StatTile("CPU asleep", deep?.let { "%.0f%%".format(it) } ?: "—", Modifier.weight(1f), note = "of sleep time")
                StatTile("Tracked", hours(usable.sumOf { it.hours }), Modifier.weight(1f), note = "${usable.size} sleeps")
            }
        }
        if (usable.size >= 2) item { Chart(usable.take(20).reversed()) }
        if (sessions.isEmpty()) item {
            Notice("No sleeps recorded yet. Close the lid with BetterSuspend on and they'll show up here.", Icons.Outlined.Info)
        } else item {
            Section("Recent") {
                sessions.take(40).forEachIndexed { i, s ->
                    if (i > 0) RowDivider()
                    SessionRow(s)
                }
            }
        }
        if (sessions.isNotEmpty()) item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { confirm = true }) { Text("Clear history") }
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        confirmButton = { TextButton(onClick = { model.clearSessions(); confirm = false }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        title = { Text("Clear sleep history?") },
        text = { Text("The averages start again from zero.") }
    )
}

@Composable
private fun Chart(list: List<Session>) {
    val bar = MaterialTheme.colorScheme.secondary
    val latest = MaterialTheme.colorScheme.primary
    val grid = MaterialTheme.colorScheme.outlineVariant
    val max = (list.maxOf { it.pctPerHour!! }).coerceAtLeast(0.5)
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(16.dp)) {
            Text("Battery used per hour asleep", style = MaterialTheme.typography.titleSmall)
            Text("Oldest to newest. Scale: 0 to %.1f %%/h".format(max), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Canvas(Modifier.fillMaxWidth().height(120.dp)) {
                drawLine(grid, Offset(0f, size.height), Offset(size.width, size.height), 2f)
                val slot = size.width / list.size
                val w = (slot * 0.6f).coerceAtMost(28.dp.toPx())
                list.forEachIndexed { i, s ->
                    val h = (s.pctPerHour!! / max * (size.height - 4.dp.toPx())).toFloat().coerceAtLeast(2f)
                    drawRoundRect(
                        if (i == list.lastIndex) latest else bar,
                        topLeft = Offset(i * slot + (slot - w) / 2, size.height - h), size = Size(w, h),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                }
            }
        }
    }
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
                    if (s.charged) "charged" else "%.0f mAh".format(s.usedMah),
                    s.deepSleepPct?.let { "CPU asleep $it%" },
                    s.reforces.takeIf { it > 0 }?.let { "back to sleep $it×" },
                ).joinToString("  ·  "),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(12.dp))
        when {
            s.charged -> Tag("Charging")
            s.pctPerHour != null -> Text("%.2f %%/h".format(s.pctPerHour), style = MaterialTheme.typography.titleMedium)
            else -> Text("—", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
