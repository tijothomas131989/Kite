package app.kite.probe.ui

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
import androidx.compose.ui.unit.sp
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
 * A compass rose, north up, with the car's heading as an arrow. No heading:
 * the rose alone. Untrusted sources (compass, last known, demo) draw the arrow
 * hollow, so the driver can tell a guess from a GPS reading.
 */
@Composable
fun CompassRose(heading: Heading?, size: Dp, modifier: Modifier = Modifier) {
    val p = LocalPalette.current
    val measurer = rememberTextMeasurer()
    val ring = p.lampOff.c()
    val tick = p.muted.c()
    val north = p.bad.c()
    val arrow = p.accent.c()
    val arrowPath = remember { Path() }
    Canvas(modifier.size(size)) {
        val r = this.size.minDimension / 2
        val c = Offset(r, r)
        drawCircle(ring, r - 2f, c, style = Stroke(3f))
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
        val style = TextStyle(fontSize = (r / 7f).toSp(), fontWeight = FontWeight.Bold)
        listOf("N" to 0f, "E" to 90f, "S" to 180f, "W" to 270f).forEach { (t, d) ->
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
                if (heading.source.trusted) {
                    drawPath(arrowPath, arrow)
                } else {
                    drawPath(arrowPath, arrow, style = Stroke(5f, cap = StrokeCap.Round))
                }
            }
        }
    }
}
