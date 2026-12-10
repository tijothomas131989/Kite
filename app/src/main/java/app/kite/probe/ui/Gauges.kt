package app.kite.probe.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.trip.Level
import kotlin.math.cos
import kotlin.math.sin

object DashColors {
    val ok = Color(0xFF2E9E5B)
    val warn = Color(0xFFE0A526)
    val bad = Color(0xFFD9483B)
    val cold = Color(0xFF5B8DEF)
    val off = Color(0xFF3A3A44)
    val needle = Color(0xFFFF6B3D)

    fun forLevel(level: Level, lowIsCold: Boolean = false): Color = when (level) {
        Level.NORMAL -> ok
        Level.LOW -> if (lowIsCold) cold else warn
        Level.HIGH -> bad
        Level.UNKNOWN -> off
    }
}

/**
 * A round cluster-style gauge: 240° arc, tick labels, red zone, needle, big
 * number in the middle. [value] null draws an empty dial with a dash.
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
) {
    val measurer = rememberTextMeasurer()
    val track = MaterialTheme.colorScheme.surfaceVariant
    val arcColor = MaterialTheme.colorScheme.primary
    val tickColor = MaterialTheme.colorScheme.onSurfaceVariant
    val tickStyle = TextStyle(color = tickColor, fontSize = (size.value / 20).sp)
    fun frac(v: Double) = ((v - min) / (max - min)).coerceIn(0.0, 1.0).toFloat()

    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = this.size.width
            val stroke = w * 0.05f
            val pad = stroke
            val arcSize = Size(w - 2 * pad, w - 2 * pad)
            val topLeft = Offset(pad, pad)
            val style = Stroke(width = stroke, cap = StrokeCap.Round)
            drawArc(track, 150f, 240f, false, topLeft, arcSize, style = style)
            if (redFrom != null) {
                val f = frac(redFrom)
                drawArc(DashColors.bad, 150f + 240f * f, 240f * (1 - f), false, topLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Butt))
            }
            if (value != null) drawArc(arcColor, 150f, 240f * frac(value), false, topLeft, arcSize, style = style)

            val c = center
            val r = arcSize.width / 2
            var t = min
            while (t <= max + 1e-9) {
                val a = Math.toRadians((150.0 + 240.0 * frac(t)))
                val ca = cos(a).toFloat()
                val sa = sin(a).toFloat()
                val outer = r - stroke * 0.9f
                val inner = outer - w * 0.04f
                drawLine(tickColor, Offset(c.x + ca * inner, c.y + sa * inner), Offset(c.x + ca * outer, c.y + sa * outer), strokeWidth = w * 0.008f)
                val layout = measurer.measure(tickLabel(t), tickStyle)
                val lr = inner - w * 0.07f
                drawText(layout, topLeft = Offset(c.x + ca * lr - layout.size.width / 2f, c.y + sa * lr - layout.size.height / 2f))
                t += step
            }
            if (value != null) {
                val a = Math.toRadians(150.0 + 240.0 * frac(value))
                val len = r * 0.72f
                drawLine(
                    DashColors.needle, c, Offset(c.x + cos(a).toFloat() * len, c.y + sin(a).toFloat() * len),
                    strokeWidth = w * 0.02f, cap = StrokeCap.Round,
                )
                drawCircle(DashColors.needle, radius = w * 0.03f, center = c)
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = size * 0.42f)) {
            Text(valueText, fontSize = (size.value / 6.5).sp, fontWeight = FontWeight.Bold)
            Text(unit, fontSize = (size.value / 18).sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(label, fontSize = (size.value / 18).sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (secondary != null) Text(secondary, fontSize = (size.value / 16).sp, color = MaterialTheme.colorScheme.primary)
        }
    }
}

/** A labelled horizontal bar: label and value on top, coloured fill below. */
@Composable
fun BarGauge(label: String, valueText: String, fraction: Float?, color: Color, modifier: Modifier = Modifier, detail: String? = null) {
    Column(modifier.padding(8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(label, fontSize = 16.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            Text(valueText, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        }
        Box(
            Modifier
                .padding(top = 6.dp)
                .fillMaxWidth()
                .height(12.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(6.dp)),
        ) {
            if (fraction != null) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction.coerceIn(0.02f, 1f))
                        .height(12.dp)
                        .background(color, RoundedCornerShape(6.dp)),
                )
            }
        }
        if (detail != null) Text(detail, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
    }
}

/** A warning lamp like on a real cluster: lit in its colour, dark when off, dim grey when unknown. */
@Composable
fun Lamp(text: String, lit: Boolean?, color: Color, modifier: Modifier = Modifier) {
    val bg = when (lit) {
        true -> color
        false -> DashColors.off
        null -> Color(0xFF26262E)
    }
    val fg = when (lit) {
        true -> Color.Black
        false -> Color(0xFF9A9AA6)
        null -> Color(0xFF5A5A66)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .padding(4.dp)
            .background(bg, RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 12.dp),
    ) {
        Text(text, color = fg, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
