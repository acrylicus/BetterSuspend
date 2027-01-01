package io.github.acrylicus.bettersuspend.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.acrylicus.bettersuspend.BuildConfig
import io.github.acrylicus.bettersuspend.R
import io.github.acrylicus.bettersuspend.update.Updater

/**
 * "Update available", with what every newer release brings, so people can tell whether it's worth
 * it. Update downloads and verifies it, then Android's installer asks to confirm.
 */
@Composable
fun UpdateDialog(state: UpdateState, onUpdate: (Updater.Release) -> Unit, onLater: () -> Unit, onSkip: (String) -> Unit) {
    val (target, since, progress) = when (state) {
        is UpdateState.Available -> Triple(state.r, state.since, null)
        is UpdateState.Downloading -> Triple(state.r, state.since, state.progress)
        else -> return
    }
    val error = (state as? UpdateState.Available)?.error
    Dialog(onDismissRequest = onLater, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(24.dp)) {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.update_title), style = MaterialTheme.typography.headlineSmall)
                Text("${BuildConfig.VERSION_NAME} → ${target.version}", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                // Notes take what's left once the title and buttons fit (the Thor's screens are short and wide).
                Column(Modifier.weight(1f, fill = false).heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    since.forEachIndexed { i, r ->
                        if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Text(stringResource(R.string.update_whats_new_in, r.version), style = MaterialTheme.typography.titleSmall)
                        Text(notes(Updater.whatsNew(r.notes)), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (error != null) Text(error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                if (progress != null) {
                    Text(stringResource(R.string.update_downloading), style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onSkip(target.version) }, enabled = progress == null) { Text(stringResource(R.string.update_skip)) }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onLater) { Text(stringResource(R.string.update_later)) }
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = { onUpdate(target) }, enabled = progress == null) { Text(stringResource(if (error != null) R.string.action_try_again else R.string.update_action)) }
                }
            }
        }
    }
}

/** Release notes are Markdown: bullets and **bold** are shown as such, the rest as plain text. */
private fun notes(md: String): AnnotatedString = buildAnnotatedString {
    val bold = Regex("""\*\*(.+?)\*\*""")
    md.lines().forEachIndexed { i, raw ->
        if (i > 0) append("\n")
        var line = raw.trimEnd()
        val bullet = Regex("""^\s*[-*] """).find(line)
        if (bullet != null) { append("•  "); line = line.substring(bullet.range.last + 1) }
        line = line.removePrefix("#").removePrefix("#").removePrefix("#").trimStart().replace("`", "")
        var at = 0
        for (m in bold.findAll(line)) {
            append(line.substring(at, m.range.first))
            pushStyle(SpanStyle(fontWeight = FontWeight.SemiBold)); append(m.groupValues[1]); pop()
            at = m.range.last + 1
        }
        append(line.substring(at))
    }
}
