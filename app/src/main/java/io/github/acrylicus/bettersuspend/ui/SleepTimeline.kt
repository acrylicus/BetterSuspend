package io.github.acrylicus.bettersuspend.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.annotation.StringRes
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import io.github.acrylicus.bettersuspend.R
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.acrylicus.bettersuspend.data.Session
import java.text.SimpleDateFormat
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** How much the Stats timeline shows. Up to a week it is a timeline; beyond, a calendar. */
enum class Span(val days: Int, @StringRes val labelRes: Int) {
    Day(1, R.string.span_day), Days3(3, R.string.span_3days), Week(7, R.string.span_week), Month(30, R.string.span_month), Months3(91, R.string.span_3months);
    val calendar get() = days > 7
}

/** The days a span covers, ending on [end]; calendars start on a Monday so weeks line up. */
class Window(val span: Span, val end: LocalDate, private val zone: ZoneId = ZoneId.systemDefault()) {
    val start: LocalDate = end.minusDays(span.days - 1L).let { if (span.calendar) it.with(DayOfWeek.MONDAY) else it }
    val last: LocalDate = if (span.calendar) end.with(DayOfWeek.SUNDAY) else end
    val startMs = ms(start)
    val endMs = ms(end.plusDays(1))
    fun ms(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
    fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    val days: List<LocalDate> get() = generateSequence(start) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.toList()
    fun contains(s: Session) = s.end > startMs && s.start < endMs
    fun label(): String {
        val dm = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
        val first = if (span.calendar) end.minusDays(span.days - 1L) else start
        return when {
            span == Span.Day -> end.format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()))
            first.month == end.month -> "${first.dayOfMonth} – ${end.format(dm)}"
            else -> "${first.format(dm)} – ${end.format(dm)}"
        }
    }
}

/** A period (sleep or screen-on) cut at midnight: hours from that day's midnight. */
private class Seg(val s: Session, val day: LocalDate, val from: Float, val to: Float) {
    val h get() = (to - from).toDouble()
}

private fun Session.used(): Double? = pctPerHour?.takeIf { !charged }?.let { it * hours }

private fun segments(list: List<Session>, w: Window): List<Seg> {
    val out = mutableListOf<Seg>()
    for (s in list) {
        // screen-offs under 10 minutes aren't worth a band; screen-on periods show from 2 minutes
        if (s.hours < (if (s.awake) 2.0 else 10.0) / 60 || !w.contains(s)) continue
        var a = max(s.start, w.startMs)
        val end = min(s.end, w.endMs)
        while (a < end) {
            val day = w.day(a)
            val dayStart = w.ms(day)
            val b = min(end, w.ms(day.plusDays(1)))
            out += Seg(s, day, ((a - dayStart) / 3_600_000.0).toFloat(), ((b - dayStart) / 3_600_000.0).toFloat())
            a = b
        }
    }
    return out
}

/** Hours and battery for one kind of period on screen, clipped to the window. */
@Composable
private fun totals(segs: List<Seg>, awake: Boolean, what: String): String? {
    val l = segs.filter { it.s.awake == awake }
    if (l.isEmpty()) return null
    val m = l.filter { it.s.used() != null }
    val mh = m.sumOf { it.h }
    val used = m.sumOf { it.h * it.s.pctPerHour!! }
    return "$what ${hours(l.sumOf { it.h })}" + if (mh > 0) stringResource(R.string.timeline_totals_used_fmt).format(used, rateText(used / mh)) else ""
}

private fun rateText(r: Double) = if (r >= 10) "%.0f".format(r) else if (r >= 1) "%.1f".format(r) else "%.2f".format(r)

/** One hue per kind, light to strong as the drain gets faster: sleeps 0.2–0.8 %/h, screen on 5–30 %/h; charging green. */
private class Shades(val sleepLo: Color, val sleepHi: Color, val playLo: Color, val playHi: Color,
                     val onLo: Color, val onSleepHi: Color, val onPlayHi: Color, val charging: Color, val onCharging: Color) {
    fun of(s: Session, rate: Double? = s.pctPerHour): Pair<Color, Color> {
        if (s.charged) return charging to onCharging
        // too short to measure reliably: the battery reading is too coarse under an hour of sleep
        if (rate == null || (!s.awake && s.hours < 1 && s.end > 0)) return (if (s.awake) playLo else sleepLo) to onLo
        return if (s.awake) { val t = ((rate - 5) / 25).toFloat().coerceIn(0f, 1f); lerp(playLo, playHi, t) to if (t > 0.5f) onPlayHi else onLo }
        else { val t = ((rate - 0.2) / 0.6).toFloat().coerceIn(0f, 1f); lerp(sleepLo, sleepHi, t) to if (t > 0.5f) onSleepHi else onLo }
    }
}

@Composable
private fun shades(): Shades {
    val c = MaterialTheme.colorScheme
    return Shades(c.secondaryContainer, c.secondary, c.primaryContainer, c.primary,
        c.onSurface, c.onSecondary, c.onPrimary, c.tertiary, c.onTertiary)  // charging is green
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SleepTimeline(sleeps: List<Session>, awake: List<Session>, window: Window, onWindow: (Span, LocalDate) -> Unit) {
    val today = LocalDate.now()
    val segs = remember(sleeps, awake, window.startMs, window.endMs) { segments(sleeps + awake, window) }
    var selected by remember(window.startMs, window.endMs) { mutableStateOf<Session?>(null) }
    fun zoom(step: Int) {
        val i = (window.span.ordinal + step).coerceIn(0, Span.entries.lastIndex)
        if (i != window.span.ordinal) onWindow(Span.entries[i], window.end)
    }
    fun move(step: Int) {
        val next = window.end.plusDays(step.toLong() * window.span.days)
        onWindow(window.span, if (next.isAfter(today)) today else next)
    }
    val sh = shades()

    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.timeline_title), style = MaterialTheme.typography.titleSmall)
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                Span.entries.forEachIndexed { i, s ->
                    SegmentedButton(
                        selected = s == window.span, onClick = { onWindow(s, window.end) },
                        shape = SegmentedButtonDefaults.itemShape(i, Span.entries.size), icon = {},
                        label = { Text(stringResource(s.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { move(-1) }) { Icon(Icons.Outlined.ChevronLeft, stringResource(R.string.timeline_earlier)) }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(window.label(), style = MaterialTheme.typography.titleMedium)
                    val lines = listOfNotNull(
                        totals(segs, false, stringResource(R.string.timeline_asleep)),
                        totals(segs, true, stringResource(R.string.timeline_screen_on))
                    )
                    Text(lines.joinToString("\n").ifEmpty { stringResource(R.string.timeline_empty) },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (window.end != today) TextButton(onClick = { onWindow(window.span, today) }) { Text(stringResource(R.string.timeline_today)) }
                IconButton(onClick = { move(1) }, enabled = window.end.isBefore(today)) { Icon(Icons.Outlined.ChevronRight, stringResource(R.string.timeline_later)) }
            }
            val gestures = Modifier
                .pointerInput(window.span, window.end) {
                    // two fingers: pinch out to zoom in, pinch in to zoom out (one step per gesture)
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var z = 1f
                        do {
                            val e = awaitPointerEvent()
                            if (e.changes.size >= 2) { z *= e.calculateZoom(); e.changes.forEach { if (it.positionChanged()) it.consume() } }
                        } while (e.changes.any { it.pressed })
                        if (z > 1.25f) zoom(-1) else if (z < 0.8f) zoom(1)
                    }
                }
                .pointerInput(window.span, window.end) {
                    var dx = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { dx = 0f },
                        onDragEnd = { if (dx > 120f) move(-1) else if (dx < -120f && window.end.isBefore(today)) move(1) },
                    ) { _, d -> dx += d }
                }
            if (window.span.calendar) Calendar(segs, window, today, sh, gestures) { onWindow(Span.Day, it) }
            else Timeline(segs, window, selected, sh, gestures, onSelect = { selected = if (selected == it) null else it }, onDay = { onWindow(Span.Day, it) })
            Legend(sh)
            Text(
                stringResource(if (window.span.calendar) R.string.timeline_hint_calendar else R.string.timeline_hint_band),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            selected?.let { SessionDetail(it) }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun Legend(sh: Shades) {
    val c = MaterialTheme.colorScheme
    val small = MaterialTheme.typography.labelSmall
    @Composable fun ramp(lo: Color, hi: Color, from: String, to: String, name: String) = Row(verticalAlignment = Alignment.CenterVertically) {
        Text(name, style = small, color = c.onSurface)
        Spacer(Modifier.width(6.dp))
        Text(from, style = small, color = c.onSurfaceVariant)
        Spacer(Modifier.width(4.dp))
        Box(Modifier.width(56.dp).height(10.dp).clip(RoundedCornerShape(3.dp)).background(Brush.horizontalGradient(listOf(lo, hi))))
        Spacer(Modifier.width(4.dp))
        Text(to, style = small, color = c.onSurfaceVariant)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ramp(sh.sleepLo, sh.sleepHi, "0.2", "0.8 %/h", stringResource(R.string.timeline_asleep))
        ramp(sh.playLo, sh.playHi, "5", "30 %/h", stringResource(R.string.timeline_screen_on))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(22.dp).height(10.dp).clip(RoundedCornerShape(3.dp)).background(sh.charging))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.stats_charging), style = small, color = c.onSurfaceVariant)
        }
    }
}

@Composable
private fun Timeline(segs: List<Seg>, w: Window, selected: Session?, sh: Shades, gestures: Modifier,
                     onSelect: (Session) -> Unit, onDay: (LocalDate) -> Unit) {
    val c = MaterialTheme.colorScheme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val measurer = rememberTextMeasurer()
    val label = MaterialTheme.typography.labelSmall.copy(color = c.onSurfaceVariant)
    val bandText = MaterialTheme.typography.labelMedium
    val days = w.days
    val single = w.span == Span.Day
    val rowH = if (single) 64.dp else 36.dp
    val top = 20.dp
    val labelW = 58.dp
    // each period is labelled once, on its widest piece
    val widest = segs.groupBy { it.s }.mapValues { (_, l) -> l.maxBy { it.to - it.from } }
    val dayFmt = DateTimeFormatter.ofPattern("EEE d", Locale.getDefault())
    Canvas(
        Modifier.fillMaxWidth().height(top + rowH * days.size + 4.dp).then(gestures)
            .pointerInput(segs, w.startMs) {
                detectTapGestures { o ->
                    val lw = labelW.toPx()
                    val day = days.getOrNull(((o.y - top.toPx()) / rowH.toPx()).toInt()) ?: return@detectTapGestures
                    if (o.x < lw) { if (!single) onDay(day); return@detectTapGestures }
                    val h = (o.x - lw) / (size.width - lw) * 24f
                    segs.filter { it.day == day }
                        .minByOrNull { s -> if (h in s.from..s.to) 0f else min(abs(h - s.from), abs(h - s.to)) }
                        ?.takeIf { s -> h in (s.from - 0.4f)..(s.to + 0.4f) }?.let { onSelect(it.s) }
                }
            }
    ) {
        val lw = labelW.toPx()
        val x = { h: Float -> lw + h / 24f * (size.width - lw) }
        val step = if (single) 3 else 6
        for (hr in 0..24 step step) {
            val hx = x(hr.toFloat())
            drawLine(c.outlineVariant, Offset(hx, top.toPx()), Offset(hx, size.height), strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 8f)))
            val t = measurer.measure("%02d:00".format(hr % 24), label)
            drawText(t, topLeft = Offset((hx - t.size.width / 2).coerceIn(lw - t.size.width / 2, size.width - t.size.width), 0f))
        }
        days.forEachIndexed { i, d ->
            val t = measurer.measure(d.format(dayFmt), label)
            drawText(t, topLeft = Offset(0f, top.toPx() + i * rowH.toPx() + (rowH.toPx() - t.size.height) / 2))
        }
        val pad = 6.dp.toPx()
        val r = CornerRadius(4.dp.toPx())
        for (s in segs) {
            val row = days.indexOf(s.day).takeIf { it >= 0 } ?: continue
            val y = top.toPx() + row * rowH.toPx() + pad
            val x1 = x(s.from)
            val bw = max(2.dp.toPx(), x(s.to) - x1 - 1.dp.toPx())  // a hairline gap where periods meet
            val bh = rowH.toPx() - 2 * pad
            val (fill, ink) = sh.of(s.s)
            drawRoundRect(fill, Offset(x1, y), Size(bw, bh), r)
            if (s.s == selected) drawRoundRect(c.onSurface, Offset(x1 - 2.dp.toPx(), y - 2.dp.toPx()), Size(bw + 4.dp.toPx(), bh + 4.dp.toPx()),
                CornerRadius(6.dp.toPx()), style = Stroke(2.dp.toPx()))
            if (widest[s.s] === s) {
                val used = s.s.used()
                val text = when {
                    s.s.charged -> if (single) "${ctx.getString(R.string.stats_charging)} · ${hours(ctx, s.s.hours)}" else null
                    used == null -> null
                    single -> "%.1f%%  ·  %s".format(used, hours(ctx, s.s.hours))
                    else -> "%.1f%%".format(used)
                }
                if (text != null) {
                    val t = measurer.measure(text, bandText.copy(color = ink))
                    if (t.size.width + 8.dp.toPx() <= bw) drawText(t, topLeft = Offset(x1 + (bw - t.size.width) / 2, y + (bh - t.size.height) / 2))
                }
            }
        }
    }
}

@Composable
private fun Calendar(segs: List<Seg>, w: Window, today: LocalDate, sh: Shades, gestures: Modifier, onDay: (LocalDate) -> Unit) {
    val c = MaterialTheme.colorScheme
    val measurer = rememberTextMeasurer()
    val label = MaterialTheme.typography.labelSmall.copy(color = c.onSurfaceVariant)
    val cellText = MaterialTheme.typography.labelSmall
    val weeks = w.days.chunked(7)
    val month = w.span == Span.Month
    val cellH = if (month) 48.dp else 32.dp
    val top = 20.dp
    val labelW = 58.dp
    // per day: hours asleep (shaded by the measured drain) and screen-on hours (the strip at the bottom)
    class Agg(val sleepH: Double, val usedH: Double, val used: Double, val playH: Double)
    val agg = segs.groupBy { it.day }.mapValues { (_, l) ->
        val sl = l.filter { !it.s.awake }
        val m = sl.filter { it.s.used() != null }
        Agg(sl.sumOf { it.h }, m.sumOf { it.h }, m.sumOf { it.h * it.s.pctPerHour!! }, l.filter { it.s.awake }.sumOf { it.h })
    }
    val probe = remember { Session(0, 0, 0.0, null, null) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val wkFmt = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
    Canvas(
        Modifier.fillMaxWidth().height(top + cellH * weeks.size + 4.dp).then(gestures)
            .pointerInput(w.startMs) {
                detectTapGestures { o ->
                    val lw = labelW.toPx()
                    if (o.x < lw) return@detectTapGestures
                    val col = ((o.x - lw) / ((size.width - lw) / 7f)).toInt().coerceIn(0, 6)
                    weeks.getOrNull(((o.y - top.toPx()) / cellH.toPx()).toInt())?.getOrNull(col)?.takeIf { !it.isAfter(today) }?.let(onDay)
                }
            }
    ) {
        val lw = labelW.toPx()
        val cw = (size.width - lw) / 7f
        val gap = 3.dp.toPx()
        DayOfWeek.entries.forEachIndexed { i, d ->
            val t = measurer.measure(d.getDisplayName(TextStyle.SHORT, Locale.getDefault()), label)
            drawText(t, topLeft = Offset(lw + i * cw + (cw - t.size.width) / 2, 0f))
        }
        weeks.forEachIndexed { r, week ->
            val t = measurer.measure(week.first().format(wkFmt), label)
            drawText(t, topLeft = Offset(0f, top.toPx() + r * cellH.toPx() + (cellH.toPx() - t.size.height) / 2))
            week.forEachIndexed { col, d ->
                if (d.isAfter(today)) return@forEachIndexed
                val x0 = lw + col * cw + gap / 2
                val y0 = top.toPx() + r * cellH.toPx() + gap / 2
                val sz = Size(cw - gap, cellH.toPx() - gap)
                val cr = CornerRadius(5.dp.toPx())
                val a = agg[d]
                val (fill, ink) = when {
                    a == null || a.sleepH == 0.0 -> c.outlineVariant.copy(alpha = 0.25f) to c.onSurfaceVariant
                    a.usedH > 0 -> sh.of(probe, a.used / a.usedH)
                    else -> sh.charging to sh.onCharging
                }
                drawRoundRect(fill, Offset(x0, y0), sz, cr)
                if (a != null && a.playH > 0) {
                    // screen-on time: a gold strip along the bottom, its length the share of the day
                    val stripH = 4.dp.toPx()
                    drawRoundRect(sh.playHi, Offset(x0 + 3.dp.toPx(), y0 + sz.height - stripH - 3.dp.toPx()),
                        Size(((sz.width - 6.dp.toPx()) * (a.playH / 24).toFloat()).coerceAtLeast(3.dp.toPx()), stripH), CornerRadius(2.dp.toPx()))
                }
                if (d == today) drawRoundRect(c.primary, Offset(x0, y0), sz, cr, style = Stroke(2.dp.toPx()))
                if (a != null && a.sleepH > 0) {
                    val txt = if (month && a.usedH > 0) "${hours(ctx, a.sleepH)}\n%.1f%%".format(a.used) else hours(ctx, a.sleepH)
                    val tl = measurer.measure(txt, cellText.copy(color = ink))
                    if (tl.size.width <= sz.width && tl.size.height <= sz.height - 6.dp.toPx())
                        drawText(tl, topLeft = Offset(x0 + (sz.width - tl.size.width) / 2, y0 + (sz.height - 6.dp.toPx() - tl.size.height) / 2))
                }
            }
        }
    }
}

/** The details of one period, under the timeline. */
@Composable
fun SessionDetail(s: Session) {
    val day = remember { SimpleDateFormat("EEE d MMM", Locale.getDefault()) }
    val time = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val sameDay = day.format(Date(s.start)) == day.format(Date(s.end))
    val span = (if (s.awake) "${stringResource(R.string.timeline_screen_on)}: " else "${stringResource(R.string.timeline_asleep)}: ") + "${day.format(Date(s.start))}, ${time.format(Date(s.start))} – " +
        (if (sameDay) "" else "${day.format(Date(s.end))}, ") + time.format(Date(s.end))
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(span, style = MaterialTheme.typography.titleSmall)
            Text(
                listOfNotNull(
                    s.used()?.let { stringResource(R.string.timeline_used_fmt).format(it) },
                    s.pctPerHour?.takeIf { !s.charged }?.let { stringResource(R.string.timeline_rate_per_hour, rateText(it)) },
                    hours(s.hours),
                    if (s.charged) stringResource(R.string.stats_charging) else null,
                    s.deepSleepPct?.let { stringResource(R.string.stats_cpu_asleep_pct, it) },
                    s.reforces.takeIf { it > 0 }?.let { stringResource(R.string.timeline_sent_back_x, it) },
                ).joinToString("  ·  "),
                style = MaterialTheme.typography.bodyMedium, color = dim
            )
            s.wakes?.let { n ->
                Text(listOfNotNull(
                    stringResource(R.string.timeline_woke_x, n) + if (s.wakeReasons.isEmpty()) "" else ": ${s.wakeReasons.joinToString()}",
                    s.blocked?.takeIf { it > 0 }?.let { stringResource(R.string.timeline_sleep_blocked_x, it) },
                ).joinToString("  ·  "), style = MaterialTheme.typography.bodyMedium, color = dim)
            }
            if (s.appWakes.isNotEmpty()) Text(stringResource(R.string.timeline_woken_by, s.appWakes.joinToString()), style = MaterialTheme.typography.bodyMedium, color = dim)
            if (s.closed.isNotEmpty()) Text(stringResource(R.string.timeline_closed_asleep, s.closed.joinToString("; ")), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            if (s.keptAwake.isNotEmpty()) Text(stringResource(R.string.timeline_woken_by, s.keptAwake.joinToString()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            if (s.actions.isNotEmpty()) Text("${stringResource(R.string.home_while_asleep)}: ${s.actions.joinToString()}", style = MaterialTheme.typography.bodyMedium, color = dim)
        }
    }
}
