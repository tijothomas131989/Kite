package app.kite.probe.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.core.GaugeStyle
import app.kite.probe.core.Palette
import app.kite.probe.trip.Level
import kotlin.math.cos
import kotlin.math.sin

/** Status colours of the chosen theme, for code outside the gauges. */
object DashColors {
    private val p get() = ThemeStore.current
    val ok get() = p.ok.c()
    val warn get() = p.warn.c()
    val bad get() = p.bad.c()
    val cold get() = p.cold.c()
    val off get() = p.lampOff.c()
    val needle get() = p.needle.c()

    fun forLevel(level: Level, lowIsCold: Boolean = false): Color = when (level) {
        Level.NORMAL -> ok
        Level.LOW -> if (lowIsCold) cold else warn
        Level.HIGH -> bad
        Level.UNKNOWN -> off
    }
}

/**
 * A cluster gauge for speed or rpm, drawn in the theme's style: classic 240°
 * dial, half-moon, thick ring, digital segments or minimal arc. [value] null
 * draws an empty gauge with a dash.
 */
@Composable
fun DialGauge(
    value: Double?,
    min: Double,
    max: Double,
    step: Double,
    label: String,
    valueText: String,
    unit: String,
    size: Dp,
    redFrom: Double? = null,
    tickLabel: (Double) -> String = { it.toInt().toString() },
    secondary: String? = null,
    /** The speed on a picture: the theme's arc or segments around one large number, no ticks. */
    compact: Boolean = false,
) {
    val p = LocalPalette.current
    val measurer = rememberTextMeasurer()
    val tickStyle = TextStyle(color = p.muted.c(), fontSize = (size.value / 20).sp, fontFamily = MaterialTheme.typography.bodyLarge.fontFamily)
    fun frac(v: Double) = ((v - min) / (max - min)).coerceIn(0.0, 1.0).toFloat()
    val f = value?.let { frac(it) }
    val red = redFrom?.let { frac(it) }
    val ticks = generateSequence(min) { it + step }.takeWhile { it <= max + 1e-9 }.toList()

    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val marks = if (compact) emptyList() else ticks.map { frac(it) to tickLabel(it) }
            when (p.gauge) {
                GaugeStyle.CLASSIC -> arcDial(p, f, red, 150f, 240f, 0.05f, marks, measurer, tickStyle, needle = !compact, tickLabels = !compact)
                GaugeStyle.HALF -> arcDial(p, f, red, 180f, 180f, 0.06f, marks, measurer, tickStyle, needle = !compact, tickLabels = !compact)
                GaugeStyle.RING -> arcDial(p, f, red, 135f, 270f, 0.09f, marks, measurer, tickStyle, needle = false, tickLabels = !compact)
                GaugeStyle.MINIMAL -> arcDial(p, f, red, 120f, 300f, 0.015f, emptyList(), measurer, tickStyle, needle = false, tickLabels = false)
                GaugeStyle.DIGITAL -> segments(p, f, red)
            }
        }
        val digital = p.gauge == GaugeStyle.DIGITAL
        val half = p.gauge == GaugeStyle.HALF
        val down = when {
            digital -> 0.dp
            compact -> if (half) size * 0.12f else 0.dp
            half -> size * 0.30f
            else -> size * 0.42f
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = down)) {
            val big = when {
                compact -> size.value / 2.9
                digital || p.gauge == GaugeStyle.MINIMAL -> size.value / 4.2
                else -> size.value / 6.5
            }
            val small = if (compact) size.value / 11 else size.value / 18
            Text(
                valueText, fontSize = big.sp, lineHeight = big.sp, maxLines = 1, softWrap = false,
                fontWeight = if (p.gauge == GaugeStyle.MINIMAL) FontWeight.Light else FontWeight.Bold,
                color = if (digital) p.accent.c() else p.text.c(),
            )
            Text(unit, fontSize = small.sp, color = p.muted.c())
            if (label.isNotEmpty()) Text(label, fontSize = small.sp, color = p.muted.c())
            if (secondary != null) Text(secondary, fontSize = (size.value / 16).sp, color = p.accent.c())
        }
    }
}

private fun DrawScope.arcDial(
    p: Palette,
    f: Float?,
    red: Float?,
    start: Float,
    sweep: Float,
    strokeFrac: Float,
    ticks: List<Pair<Float, String>>,
    measurer: TextMeasurer,
    tickStyle: TextStyle,
    needle: Boolean,
    tickLabels: Boolean,
) {
    val w = size.width
    val stroke = w * strokeFrac
    val pad = maxOf(stroke, w * 0.03f) + (if (p.glow) w * 0.03f else 0f)
    val arcSize = Size(w - 2 * pad, w - 2 * pad)
    val topLeft = Offset(pad, pad)
    val cap = if (p.gauge == GaugeStyle.RING) StrokeCap.Butt else StrokeCap.Round
    drawArc(p.track.c(), start, sweep, false, topLeft, arcSize, style = Stroke(stroke, cap = cap))
    if (red != null) drawArc(p.bad.c(), start + sweep * red, sweep * (1 - red), false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Butt))
    if (f != null) {
        val colour = if (red != null && f >= red) p.bad.c() else p.accent.c()
        if (p.glow) drawArc(colour.copy(alpha = 0.25f), start, sweep * f, false, topLeft, arcSize, style = Stroke(stroke * 2.6f, cap = StrokeCap.Round))
        drawArc(colour, start, sweep * f, false, topLeft, arcSize, style = Stroke(stroke, cap = cap))
        if (p.gauge == GaugeStyle.MINIMAL) {
            val a = Math.toRadians((start + sweep * f).toDouble())
            val r = arcSize.width / 2
            drawCircle(p.needle.c(), radius = w * 0.025f, center = Offset(center.x + cos(a).toFloat() * r, center.y + sin(a).toFloat() * r))
        }
    }
    val c = center
    val r = arcSize.width / 2
    for ((tf, text) in ticks) {
        val a = Math.toRadians((start + sweep * tf).toDouble())
        val ca = cos(a).toFloat()
        val sa = sin(a).toFloat()
        val outer = r - stroke * 0.9f
        val inner = outer - w * 0.04f
        if (p.gauge == GaugeStyle.RING) {
            // Gaps cut into the ring instead of tick lines.
            drawLine(p.card.c(), Offset(c.x + ca * (r - stroke / 2), c.y + sa * (r - stroke / 2)), Offset(c.x + ca * (r + stroke / 2), c.y + sa * (r + stroke / 2)), strokeWidth = w * 0.012f)
        } else {
            drawLine(p.muted.c(), Offset(c.x + ca * inner, c.y + sa * inner), Offset(c.x + ca * outer, c.y + sa * outer), strokeWidth = w * 0.008f)
        }
        if (tickLabels) {
            val layout = measurer.measure(text, tickStyle)
            val lr = (if (p.gauge == GaugeStyle.RING) r - stroke else inner) - w * 0.07f
            drawText(layout, topLeft = Offset(c.x + ca * lr - layout.size.width / 2f, c.y + sa * lr - layout.size.height / 2f))
        }
    }
    if (needle && f != null) {
        val a = Math.toRadians((start + sweep * f).toDouble())
        val len = r * 0.74f
        drawLine(p.needle.c(), c, Offset(c.x + cos(a).toFloat() * len, c.y + sin(a).toFloat() * len), strokeWidth = w * 0.02f, cap = StrokeCap.Round)
        drawCircle(p.needle.c(), radius = w * 0.03f, center = c)
    }
}

/** Digital style: a row of lit segments under the number, red past the red line. */
private fun DrawScope.segments(p: Palette, f: Float?, red: Float?) {
    val n = 20
    val w = size.width
    val gap = w * 0.012f
    val segW = (w * 0.9f - gap * (n - 1)) / n
    val segH = w * 0.07f
    val left = w * 0.05f
    val top = size.height * 0.80f
    val lit = f?.let { (it * n + 0.5f).toInt() } ?: 0
    for (i in 0 until n) {
        val pos = (i + 0.5f) / n
        val base = if (red != null && pos >= red) p.bad.c() else p.accent.c()
        val colour = if (i < lit) base else base.copy(alpha = 0.15f)
        val x = left + i * (segW + gap)
        // Taller segments towards the top of the range.
        val h = segH * (0.5f + 0.5f * pos)
        if (p.glow && i < lit) drawRoundRect(base.copy(alpha = 0.25f), Offset(x - gap / 2, top - h - gap / 2), Size(segW + gap, h + gap), CornerRadius(segW / 3))
        drawRoundRect(colour, Offset(x, top - h), Size(segW, h), CornerRadius(segW / 4))
    }
}

/** Black or white, whichever reads better on [bg]. */
fun contentOn(bg: Color): Color = if (bg.red * 0.299f + bg.green * 0.587f + bg.blue * 0.114f > 0.55f) Color.Black else Color.White

/** A labelled horizontal bar: label and value on top, coloured fill below. */
@Composable
fun BarGauge(label: String, valueText: String, fraction: Float?, color: Color, modifier: Modifier = Modifier, detail: String? = null) {
    val p = LocalPalette.current
    val radius = minOf(p.corner, 6).dp
    Column(modifier.padding(8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(label, fontSize = 16.sp, color = p.muted.c(), modifier = Modifier.weight(1f))
            Text(valueText, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = p.text.c())
        }
        Box(
            Modifier
                .padding(top = 6.dp)
                .fillMaxWidth()
                .height(12.dp)
                .background(p.track.c(), RoundedCornerShape(radius)),
        ) {
            if (fraction != null) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction.coerceIn(0.02f, 1f))
                        .height(12.dp)
                        .background(color, RoundedCornerShape(radius)),
                )
            }
        }
        if (detail != null) Text(detail, fontSize = 14.sp, color = p.muted.c(), modifier = Modifier.padding(top = 4.dp))
    }
}

/** A warning lamp like on a real cluster: lit in its colour, dark when off, faded when unknown. */
@Composable
fun Lamp(text: String, lit: Boolean?, color: Color, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val bg = when (lit) {
        true -> color
        false -> p.lampOff.c()
        null -> p.lampOff.c().copy(alpha = 0.45f)
    }
    val fg = when (lit) {
        true -> contentOn(color)
        false -> p.muted.c()
        null -> p.muted.c().copy(alpha = 0.5f)
    }
    // Narrow phones: smaller letters so "BATTERY" fits instead of "BATTE".
    BoxWithConstraints(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .padding(3.dp)
            .background(bg, RoundedCornerShape(minOf(p.corner, 10).dp))
            .padding(horizontal = 2.dp, vertical = 10.dp),
    ) {
        val size = when {
            maxWidth < 56.dp -> 10.sp
            maxWidth < 72.dp -> 12.sp
            else -> 15.sp
        }
        Text(text, color = fg, fontSize = size, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis, letterSpacing = 0.sp)
    }
}
