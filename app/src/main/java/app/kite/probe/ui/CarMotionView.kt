package app.kite.probe.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.data.world.WorldCore
import kotlin.math.abs
import kotlin.math.roundToInt

/** Tilts are drawn this many times larger, so a 3° hill is visible on a small tile. */
private const val TILT_DRAWN = 3f

/**
 * The car's motion from the Rust core (MAP-PLAN M5), in 2D: a side view that
 * tilts with the hill, a rear view that leans in bends, and where the follow
 * camera of the 3D view (M6) would sit. Display only; nothing to tap.
 */
@Composable
internal fun CarMotionTile(m: WorldCore.CarMotion?) {
    val p = LocalPalette.current
    Column(Modifier.padding(start = 8.dp, top = 6.dp)) {
        Text("Car on the road (from the world core)", fontSize = 13.sp, color = p.muted.c())
        Row {
            Canvas(Modifier.width(120.dp).height(64.dp)) { sideView(m?.pitchDeg ?: 0f, p.text.c(), p.muted.c()) }
            Canvas(Modifier.width(72.dp).height(64.dp).padding(start = 8.dp)) { rearView(m?.rollDeg ?: 0f, p.text.c(), p.muted.c()) }
        }
        Text(motionWords(m), fontSize = 16.sp)
        if (m != null) {
            Text(
                "3D camera: ${m.cameraDownDeg.roundToInt()}° down, ${m.cameraBackM.roundToInt()} m back, ${f1(m.cameraUpM.toDouble())} m up" +
                    if (m.reversing) ", looking behind" else "",
                fontSize = 13.sp, color = p.muted.c(),
            )
        }
        Text("Tilts drawn ${TILT_DRAWN.toInt()}× larger.", fontSize = 12.sp, color = p.muted.c())
    }
}

internal fun motionWords(m: WorldCore.CarMotion?): String {
    if (m == null || m.noseDeg == null) return "Waiting for the car to move"
    val parts = ArrayList<String>()
    parts += when {
        m.reversing -> "Reversing"
        abs(m.speedMs) < 0.5f -> "Standing"
        else -> "Moving"
    }
    parts += when {
        m.pitchDeg > 0.3f -> "nose up ${f1(m.pitchDeg.toDouble())}°"
        m.pitchDeg < -0.3f -> "nose down ${f1((-m.pitchDeg).toDouble())}°"
        else -> "level"
    }
    if (abs(m.turnDps) >= 3f) parts += if (m.turnDps > 0) "turning right" else "turning left"
    if (abs(m.rollDeg) >= 0.5f) parts += "leaning ${f1(abs(m.rollDeg).toDouble())}° ${if (m.rollDeg > 0) "right" else "left"}"
    return parts.joinToString(", ")
}

/** Road and car body seen from the left side; the front is to the right. */
private fun DrawScope.sideView(pitchDeg: Float, body: Color, road: Color) {
    val c = Offset(size.width / 2, size.height * 0.62f)
    rotate(-pitchDeg * TILT_DRAWN, c) {
        drawLine(road, Offset(0f, c.y + 10f), Offset(size.width, c.y + 10f), strokeWidth = 3f)
        val w = size.width * 0.62f
        drawRect(body, Offset(c.x - w / 2, c.y - 12f), Size(w, 14f))
        drawRect(body, Offset(c.x - w * 0.28f, c.y - 24f), Size(w * 0.5f, 12f))
        drawCircle(road, 6f, Offset(c.x - w * 0.32f, c.y + 4f))
        drawCircle(road, 6f, Offset(c.x + w * 0.32f, c.y + 4f))
    }
}

/** The car from behind, leaning with [rollDeg] (right side down positive). */
private fun DrawScope.rearView(rollDeg: Float, body: Color, road: Color) {
    val c = Offset(size.width / 2, size.height * 0.62f)
    drawLine(road, Offset(0f, c.y + 10f), Offset(size.width, c.y + 10f), strokeWidth = 3f)
    rotate(rollDeg * TILT_DRAWN, c) {
        val w = size.width * 0.7f
        drawRect(body, Offset(c.x - w / 2, c.y - 12f), Size(w, 16f))
        drawRect(body, Offset(c.x - w * 0.34f, c.y - 26f), Size(w * 0.68f, 14f))
    }
}

/**
 * A line in the app log about once a minute of real driving (never the demo),
 * so the field report shows what the core made of the drive (MAP-PLAN M5).
 * Position is not logged here; the GPS log has it.
 */
internal object MotionLog {
    private var lastNs = 0L
    private var maxPitch = 0f
    private var maxRoll = 0f
    private var reverses = 0
    private var wasReversing = false

    fun note(m: WorldCore.CarMotion, ns: Long) {
        maxPitch = maxOf(maxPitch, abs(m.pitchDeg))
        maxRoll = maxOf(maxRoll, abs(m.rollDeg))
        if (m.reversing && !wasReversing) reverses++
        wasReversing = m.reversing
        if (lastNs == 0L) lastNs = ns
        if (ns - lastNs < 60_000_000_000L) return
        app.kite.probe.log.AppLog.i(
            "motion",
            "last minute: grade ${f1(m.gradePct.toDouble())}%, most pitch ${f1(maxPitch.toDouble())}°, most roll ${f1(maxRoll.toDouble())}°, " +
                "reversed $reverses times, camera ${m.cameraDownDeg.roundToInt()}° down",
        )
        lastNs = ns
        maxPitch = 0f
        maxRoll = 0f
        reverses = 0
    }
}
