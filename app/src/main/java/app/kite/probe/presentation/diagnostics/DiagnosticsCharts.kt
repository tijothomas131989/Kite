package app.kite.probe.presentation.diagnostics

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.domain.model.DayProblems
import app.kite.probe.domain.model.MemorySample
import app.kite.probe.domain.model.ProblemKind
import app.kite.probe.domain.model.RunEnd
import app.kite.probe.domain.usecase.DiagnosticsStats
import app.kite.probe.ui.LocalPalette
import app.kite.probe.ui.c
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * The colours of the kinds of problem (and of the two memory lines), in the order of [ProblemKind]:
 * checked for colour-blind viewers and contrast on every theme's cards, dark and light.
 */
@Composable
internal fun seriesColors(): List<Color> =
    if (LocalPalette.current.dark) listOf(Color(0xFF338CED), Color(0xFFE76624), Color(0xFF00A888), Color(0xFFD28E05))
    else listOf(Color(0xFF257DE0), Color(0xFFD9601F), Color(0xFF008F75), Color(0xFFA87400))

@Composable
internal fun ChartCard(title: String, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val p = LocalPalette.current
    Card(
        modifier.fillMaxWidth(),
        shape = RoundedCornerShape(minOf(p.corner, 16).dp),
        colors = CardDefaults.cardColors(containerColor = p.card.c(), contentColor = p.text.c()),
        border = BorderStroke(1.dp, p.lampOff.c()),
    ) {
        // Small text on close lines: the theme's line height is for body text.
        ProvideTextStyle(TextStyle(lineHeight = 16.sp)) {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                content()
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Legend(items: List<Pair<Color, String>>) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), modifier = Modifier.fillMaxWidth()) {
        for ((color, label) in items) Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).background(color, RoundedCornerShape(3.dp)))
            Text(label, fontSize = 12.sp, color = LocalPalette.current.muted.c(), modifier = Modifier.padding(start = 5.dp))
        }
    }
}

private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.getDefault())
private fun day(epochDay: Long) = DAY.format(LocalDate.ofEpochDay(epochDay))

/** Problems a day, stacked by kind. Tap a day for its numbers. */
@Composable
internal fun ProblemDaysChart(days: List<DayProblems>) {
    val p = LocalPalette.current
    val colors = seriesColors()
    var picked by remember(days) { mutableStateOf<Int?>(null) }
    val top = maxOf(days.maxOfOrNull { it.total } ?: 0, 1)
    val total = days.sumOf { it.total }
    // No empty chart: nothing happened, and one line says so.
    if (total == 0) {
        Text("None. All clear.", fontSize = 12.sp, color = p.muted.c(), textAlign = TextAlign.Center)
        return
    }
    Text(
        picked?.let { i ->
            val d = days[i]
            val parts = ProblemKind.entries.filter { d.byKind[it.ordinal] > 0 }.joinToString(" · ") { "${DiagnosticsStats.kindName(it)} ${d.byKind[it.ordinal]}" }
            "${day(d.epochDay)}: ${if (d.total == 0) "no problems" else parts}"
        } ?: "$total in all, at most $top a day. Tap a day.",
        fontSize = 12.sp, color = p.muted.c(), textAlign = TextAlign.Center,
    )
    Canvas(
        Modifier.fillMaxWidth().height(84.dp)
            .semantics { contentDescription = "Problems a day for ${days.size} days: $total in all" }
            .pointerInput(days) {
                detectTapGestures { at -> picked = (at.x / size.width * days.size).toInt().coerceIn(0, days.size - 1) }
            },
    ) {
        val slot = size.width / days.size
        val bar = minOf(slot * 0.62f, 24.dp.toPx())
        val gap = 2.dp.toPx()
        val round = 4.dp.toPx()
        drawLine(p.lampOff.c(), Offset(0f, size.height - 1), Offset(size.width, size.height - 1), strokeWidth = 1.dp.toPx())
        drawLine(p.lampOff.c().copy(alpha = 0.4f), Offset(0f, 1f), Offset(size.width, 1f), strokeWidth = 1.dp.toPx())
        picked?.let { drawRect(p.text.c().copy(alpha = 0.08f), Offset(it * slot, 0f), Size(slot, size.height)) }
        days.forEachIndexed { i, d ->
            val x = i * slot + (slot - bar) / 2
            var base = size.height - 1
            val last = d.byKind.indexOfLast { it > 0 }
            d.byKind.forEachIndexed { k, n ->
                if (n == 0) return@forEachIndexed
                val h = n.toFloat() / top * (size.height - 2)
                val y = base - h
                val shown = (h - if (base < size.height - 1) gap else 0f).coerceAtLeast(2f)
                // Only the top of a day's stack is rounded; it stands on the baseline.
                if (k == last) {
                    drawRoundRect(colors[k], Offset(x, y), Size(bar, shown), CornerRadius(round, round))
                    if (shown > round) drawRect(colors[k], Offset(x, y + round), Size(bar, shown - round))
                } else {
                    drawRect(colors[k], Offset(x, y), Size(bar, shown))
                }
                base = y
            }
        }
    }
    Row(Modifier.fillMaxWidth()) {
        Text(day(days.first().epochDay), fontSize = 11.sp, color = p.muted.c(), modifier = Modifier.weight(1f))
        Text("Today", fontSize = 11.sp, color = p.muted.c())
    }
    val kinds = ProblemKind.entries.filter { k -> days.any { it.byKind[k.ordinal] > 0 } }
    if (kinds.isNotEmpty()) Legend(kinds.map { colors[it.ordinal] to DiagnosticsStats.kindName(it) })
}

private val CLOCK = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.getDefault())
private fun moment(ms: Long) = CLOCK.format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

/** Free memory and the app's own, over the moments the recorder noted them. Drag to read one. */
@Composable
internal fun MemoryChart(samples: List<MemorySample>) {
    val p = LocalPalette.current
    val colors = seriesColors()
    if (samples.size < 2) {
        Text("No readings yet. The recorder notes memory every half minute while Kite runs.", fontSize = 12.sp, color = p.muted.c(), textAlign = TextAlign.Center)
        return
    }
    var picked by remember(samples) { mutableStateOf<Int?>(null) }
    val top = samples.maxOf { maxOf(it.freeMb, it.appMb) }.coerceAtLeast(1) * 1.1f
    val at = samples[picked ?: samples.lastIndex]
    Text(
        "${if (picked == null) "Latest" else moment(at.atMs)}: free ${at.freeMb} MB · Kite ${at.appMb} MB${if (at.low) " · Android was low" else ""}",
        fontSize = 12.sp, color = p.muted.c(), textAlign = TextAlign.Center,
    )
    // The scale's top, at the left where the line it names starts.
    Text("${(top / 1.1f).roundToInt()} MB", fontSize = 10.sp, color = p.muted.c(), modifier = Modifier.fillMaxWidth())
    Canvas(
        Modifier.fillMaxWidth().height(84.dp)
            .semantics { contentDescription = "Memory over time: lowest free ${samples.minOf { it.freeMb }} MB" }
            .pointerInput(samples) {
                awaitEachGesture {
                    var x = awaitFirstDown().position.x
                    while (true) {
                        picked = (x / size.width * (samples.size - 1)).roundToInt().coerceIn(0, samples.lastIndex)
                        val event = awaitPointerEvent()
                        val pressed = event.changes.firstOrNull { it.pressed } ?: break
                        x = pressed.position.x
                    }
                }
            },
    ) {
        val pad = 5.dp.toPx()
        fun x(i: Int) = pad + i.toFloat() / samples.lastIndex * (size.width - 2 * pad)
        fun y(mb: Int) = size.height - mb / top * size.height
        drawLine(p.lampOff.c(), Offset(0f, size.height - 1), Offset(size.width, size.height - 1), strokeWidth = 1.dp.toPx())
        drawLine(p.lampOff.c().copy(alpha = 0.4f), Offset(0f, y((top / 1.1f).roundToInt())), Offset(size.width, y((top / 1.1f).roundToInt())), strokeWidth = 1.dp.toPx())
        val values = listOf<(MemorySample) -> Int>({ it.freeMb }, { it.appMb })
        values.forEachIndexed { k, value ->
            val path = Path()
            samples.forEachIndexed { i, s -> if (i == 0) path.moveTo(x(i), y(value(s))) else path.lineTo(x(i), y(value(s))) }
            drawPath(path, colors[k], style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        val i = picked ?: samples.lastIndex
        if (picked != null) drawLine(p.muted.c().copy(alpha = 0.6f), Offset(x(i), 0f), Offset(x(i), size.height), strokeWidth = 1.dp.toPx())
        values.forEachIndexed { k, value ->
            val o = Offset(x(i), y(value(samples[i])))
            drawCircle(p.card.c(), radius = 6.dp.toPx(), center = o)
            drawCircle(colors[k], radius = 4.dp.toPx(), center = o)
        }
    }
    Row(Modifier.fillMaxWidth()) {
        Text(moment(samples.first().atMs), fontSize = 11.sp, color = p.muted.c(), modifier = Modifier.weight(1f))
        Text(moment(samples.last().atMs), fontSize = 11.sp, color = p.muted.c())
    }
    Legend(listOf(colors[0] to "Free on the device", colors[1] to "Kite uses"))
}

/** How the runs before ended: a bar each, the bad endings in the warning colour. */
@Composable
internal fun RunEndsChart(ends: Map<RunEnd, Int>) {
    val p = LocalPalette.current
    val rows = listOf(RunEnd.POWER_OFF, RunEnd.BACKGROUND, RunEnd.UPDATED, RunEnd.CRASH, RunEnd.UNEXPECTED)
    val top = maxOf(ends.values.maxOrNull() ?: 0, 1)
    if (ends.isEmpty()) {
        Text("Nothing yet: this shows from the second start of Kite.", fontSize = 12.sp, color = p.muted.c(), textAlign = TextAlign.Center)
        return
    }
    // As wide as is easy to read, in the middle of the card: name, bar, number.
    Column(Modifier.widthIn(max = 420.dp).fillMaxWidth()) {
        for (end in rows) {
            val n = ends[end] ?: 0
            val bad = end == RunEnd.CRASH || end == RunEnd.UNEXPECTED
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(DiagnosticsStats.endName(end), fontSize = 12.sp, lineHeight = 17.sp, textAlign = TextAlign.End, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.width(116.dp))
                Box(Modifier.weight(1f).padding(start = 8.dp).height(10.dp)) {
                    if (n > 0) {
                        Box(
                            Modifier.fillMaxWidth(n.toFloat() / top).fillMaxHeight()
                                .background(if (bad) p.bad.c() else p.accent.c(), RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp)),
                        )
                    }
                }
                Text(n.toString(), fontSize = 12.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(34.dp).padding(start = 8.dp))
            }
        }
    }
    Text("\"Switched off\" is normal in a car: the unit loses power with the ignition.", fontSize = 11.sp, color = p.muted.c(), textAlign = TextAlign.Center)
}
