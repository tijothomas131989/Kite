package app.kite.probe.ui

import app.kite.probe.core.GaugeStyle
import androidx.compose.ui.geometry.Size
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import app.kite.probe.domain.model.Heading
import app.kite.probe.location.HeadingMonitor
import kotlin.math.cos
import kotlin.math.sin

/** Runs the device compass (if any) while the calling screen is shown. */
@Composable
fun HeadingSensorWhileShown() {
    val context = LocalContext.current
    DisposableEffect(Unit) {
        HeadingMonitor.acquire(context)
        onDispose { HeadingMonitor.release() }
    }
}

/**
 * A compass in the theme's gauge style, north up, with the car's heading as an
 * arrow. No heading: the rose alone. Untrusted sources (compass, last known,
 * demo) draw the arrow hollow, so the driver can tell a guess from a GPS reading.
 */
@Composable
fun CompassRose(heading: Heading?, size: Dp, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val measurer = rememberTextMeasurer()
    val ring = if (p.gauge == GaugeStyle.RING) p.track.c() else p.lampOff.c()
    val tick = p.muted.c()
    val north = p.bad.c()
    val arrow = p.accent.c()
    val font = MaterialTheme.typography.bodyLarge.fontFamily
    val arrowPath = remember { Path() }
    Canvas(modifier.size(size)) {
        val r = this.size.minDimension / 2
        val c = Offset(r, r)
        val width = when (p.gauge) {
            GaugeStyle.RING -> r * 0.16f
            GaugeStyle.MINIMAL -> r * 0.025f
            else -> r * 0.05f
        }
        // Digital themes: the ring is sixteen blocks, the one ahead lit.
        if (p.gauge == GaugeStyle.DIGITAL) {
            val ahead = heading?.let { ((it.degrees / 22.5f) + 0.5f).toInt() % 16 }
            for (i in 0 until 16) {
                drawArc(
                    if (i == ahead) arrow else ring, i * 22.5f - 90f - 8f, 16f, false,
                    Offset(r * 0.08f, r * 0.08f), Size(r * 1.84f, r * 1.84f), style = Stroke(r * 0.14f),
                )
            }
        } else if (p.gauge == GaugeStyle.HALF) {
            // Half-moon themes: an arc over the top, another under.
            val box = Size(r * 2 - width, r * 2 - width)
            drawArc(ring, 200f, 140f, false, Offset(width / 2, width / 2), box, style = Stroke(width, cap = StrokeCap.Round))
            drawArc(ring, 20f, 140f, false, Offset(width / 2, width / 2), box, style = Stroke(width, cap = StrokeCap.Round))
        } else {
            drawCircle(ring, r - width / 2 - 1f, c, style = Stroke(width))
        }
        if (p.gauge == GaugeStyle.CLASSIC) {
            for (i in 0 until 16) {
                val a = Math.toRadians(i * 22.5).toFloat()
                val long = i % 4 == 0
                val r1 = r * if (long) 0.78f else 0.86f
                drawLine(
                    tick,
                    Offset(c.x + r1 * sin(a), c.y - r1 * cos(a)),
                    Offset(c.x + (r - 6f) * sin(a), c.y - (r - 6f) * cos(a)),
                    if (long) 4f else 2f,
                )
            }
        }
        val style = TextStyle(fontSize = (r / 5.5f).toSp(), fontWeight = FontWeight.Bold, fontFamily = font)
        val letters = if (p.gauge == GaugeStyle.MINIMAL) listOf("N" to 0f) else listOf("N" to 0f, "E" to 90f, "S" to 180f, "W" to 270f)
        letters.forEach { (t, d) ->
            val a = Math.toRadians(d.toDouble()).toFloat()
            val layout = measurer.measure(t, style.copy(color = if (t == "N") north else tick))
            val rr = r * 0.6f
            drawText(
                layout,
                topLeft = Offset(
                    c.x + rr * sin(a) - layout.size.width / 2f,
                    c.y - rr * cos(a) - layout.size.height / 2f,
                ),
            )
        }
        if (heading != null) {
            rotate(heading.degrees, pivot = c) {
                arrowPath.reset()
                arrowPath.moveTo(c.x, c.y - r * 0.72f)
                arrowPath.lineTo(c.x + r * 0.2f, c.y + r * 0.3f)
                arrowPath.lineTo(c.x, c.y + r * 0.15f)
                arrowPath.lineTo(c.x - r * 0.2f, c.y + r * 0.3f)
                arrowPath.close()
                val colour = if (p.gauge == GaugeStyle.RING || p.gauge == GaugeStyle.MINIMAL) p.needle.c() else arrow
                if (heading.source.trusted) {
                    drawPath(arrowPath, colour)
                } else {
                    drawPath(arrowPath, colour, style = Stroke(5f, cap = StrokeCap.Round))
                }
            }
        }
    }
}
