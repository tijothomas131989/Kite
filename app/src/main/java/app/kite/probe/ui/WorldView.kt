package app.kite.probe.ui

import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.withFrameNanos
import app.kite.probe.domain.usecase.CarColours
import app.kite.probe.domain.usecase.HeadingRules
import app.kite.probe.domain.usecase.WorldColors
import app.kite.probe.domain.usecase.WorldIndex
import app.kite.probe.domain.usecase.WorldScene
import app.kite.probe.location.GpsMonitor
import app.kite.probe.location.HeadingMonitor
import app.kite.probe.location.MapStore
import app.kite.probe.location.TrackStore
import app.kite.probe.obd.ObdManager
import app.kite.probe.trip.Drive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.LocalTime
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/**
 * The world view on Home (D76): the car seen from behind, driving through the offline map in 3D.
 * Roads, lane marks, buildings, roadside trees and the car are drawn from the map (no camera
 * pictures yet: docs/WORLD-PLAN.md). Needs a map that covers the car, or the demo car.
 */

/** Demo mode as the Map page has it: no real track and the demo OBD data. */
internal fun worldDemo(): Boolean = TrackStore.track.size < 2 && ObdManager.isDemo

/**
 * The loaded map, indexed for the world view (off the main thread, once per map file), or null.
 * Starts loading the map when Home opens.
 */
@Composable
fun rememberWorldIndex(): WorldIndex? {
    val context = LocalContext.current
    LaunchedEffect(Unit) { MapStore.ensureLoaded(context) }
    val fix = GpsMonitor.fix
    LaunchedEffect(fix?.latitude?.let { (it * 100).toInt() }, fix?.longitude?.let { (it * 100).toInt() }) {
        fix?.let { MapStore.focus(context, it.latitude, it.longitude) }
    }
    val pack = MapStore.pack
    val index by produceState<WorldIndex?>(null, pack) {
        value = pack?.let { withContext(Dispatchers.Default) { WorldIndex(it) } }
    }
    return index?.takeIf { it.pack === pack }
}

/** True when the world view has a car to follow: the demo car, or a GPS fix inside the map. */
fun worldHasCar(index: WorldIndex?, demo: Boolean): Boolean {
    if (index == null) return false
    if (demo) return true
    val f = GpsMonitor.fix ?: return false
    return index.pack.contains(f.latitude, f.longitude)
}

/** What the world view found under the car, for the signs over it. */
@Stable
class WorldInfo {
    /** Speed limit of the road from the map, km/h. */
    var limit by mutableStateOf<Int?>(null)
    var road by mutableStateOf<String?>(null)
}

/** The car's pose as drawn: eased toward the newest GPS fix (or demo step) so the view glides. */
private class PoseState {
    var tx = 0f; var ty = 0f; var th = 0f
    var mps = 0f
    var atNs = 0L
    var has = false
    var x = 0f; var y = 0f; var h = 0f
    var shown = false
    var night = false
}

/**
 * The 3D view. [horizonFrac] and [carFrac] place the horizon and the car's wheels on the screen
 * (fractions of the height), so the gauges over the picture never hide the car.
 */
@Composable
fun WorldCanvas(
    index: WorldIndex,
    info: WorldInfo,
    modifier: Modifier,
    horizonFrac: Float = 0.27f,
    carFrac: Float = 0.5f,
) {
    val demo = worldDemo()
    val scene = remember(index) { WorldScene(index) }
    val painter = remember { WorldPainter() }
    val pose = remember(index) { PoseState() }
    var frame by remember { mutableIntStateOf(0) }
    val demoCar = rememberMapDemo(index.pack, demo)
    val fix = GpsMonitor.fix
    val sensor = HeadingMonitor.shown(demo)?.degrees
    val hex = Drive.profile.colourHex
    scene.carColor = hex?.let { runCatching { CarColours.argb(it).toInt() }.getOrNull() } ?: 0xFFB8BEC6.toInt()

    // The newest target: the demo car, or GPS (heading from GPS while moving, else the compass).
    SideEffect {
        if (demoCar != null) {
            pose.tx = demoCar.x; pose.ty = demoCar.y; pose.th = demoCar.heading ?: pose.th
            pose.mps = DEMO_MPS
            pose.atNs = SystemClock.elapsedRealtimeNanos()
            pose.has = true
        } else if (fix != null && index.pack.contains(fix.latitude, fix.longitude)) {
            pose.tx = index.proj.x(fix.longitude); pose.ty = index.proj.y(fix.latitude)
            val moving = (fix.speedKmh ?: 0f) >= 5f
            pose.th = (if (moving) fix.bearingDeg else null) ?: sensor ?: pose.th
            pose.mps = if (moving) (fix.speedKmh ?: 0f) / 3.6f else 0f
            pose.atNs = fix.elapsedNs
            pose.has = true
        }
    }

    LaunchedEffect(scene) {
        var last = 0L
        var lastNight = -1L
        while (true) {
            val now = withFrameNanos { it }
            if (last != 0L && now - last < FRAME_NS) continue
            val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtMost(0.25f)
            last = now
            if (!pose.has) { delay(200); continue }
            // Day or night by the clock (the demo is always by day, for the screenshots).
            if (now - lastNight > 30_000_000_000L || lastNight < 0) {
                val hour = LocalTime.now().hour
                pose.night = !demo && (hour < 6 || hour >= 19)
                lastNight = now
            }
            // Dead reckoning since the fix (at most 1.5 s), then ease toward it.
            val ahead = ((SystemClock.elapsedRealtimeNanos() - pose.atNs) / 1e9f).coerceIn(0f, 1.5f) * pose.mps
            val hr = pose.th * PI.toFloat() / 180f
            val gx = pose.tx + sin(hr) * ahead
            val gy = pose.ty + cos(hr) * ahead
            val moved: Boolean
            if (!pose.shown) {
                pose.x = gx; pose.y = gy; pose.h = pose.th; pose.shown = true
                moved = true
            } else {
                val k = 1f - exp(-dt / EASE_S)
                val dx = (gx - pose.x) * k; val dy = (gy - pose.y) * k
                val turn = WorldScene.turn(pose.h, pose.th) * k
                // A jump of more than 200 m (new map, first fix after a tunnel): go there at once.
                if (abs(gx - pose.x) > 200f || abs(gy - pose.y) > 200f) {
                    pose.x = gx; pose.y = gy; pose.h = pose.th
                    moved = true
                } else {
                    pose.x += dx; pose.y += dy; pose.h = HeadingRules.norm(pose.h + turn)
                    moved = abs(dx) > 0.002f || abs(dy) > 0.002f || abs(turn) > 0.02f
                }
            }
            if (moved || scene.colors.night != pose.night) {
                if (scene.colors.night != pose.night) scene.colors = WorldColors(pose.night)
                scene.place(pose.x, pose.y, pose.h)
                if (info.limit != scene.speedLimit) info.limit = scene.speedLimit
                val name = scene.roadName
                if (info.road != name) info.road = name
                frame++
            } else {
                // Parked: look again a few times a second only.
                delay(250)
            }
        }
    }

    Canvas(modifier.semantics { contentDescription = "3D view of the road around the car" }) {
        if (frame < 0 || !pose.shown) return@Canvas
        scene.build(size.width, size.height, horizonFrac, carFrac)
        drawIntoCanvas { painter.paint(it.nativeCanvas, scene) }
    }
}

/** Paints the scene's polygons with one reused path and paint. */
private class WorldPainter {
    private val path = android.graphics.Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val sky = Paint()
    private var skyFor = Float.NaN
    private var skyNight = false

    fun paint(canvas: android.graphics.Canvas, scene: WorldScene) {
        val cam = scene.camera
        val c = scene.colors
        if (cam.horizonY != skyFor || c.night != skyNight) {
            sky.shader = LinearGradient(0f, 0f, 0f, cam.horizonY + 2f, c.skyTop, c.skyLow, Shader.TileMode.CLAMP)
            skyFor = cam.horizonY; skyNight = c.night
        }
        canvas.drawRect(0f, 0f, cam.width, cam.horizonY + 2f, sky)
        val dl = scene.out
        for (i in 0 until dl.count) {
            val a = dl.start[i]
            val b = dl.start[i + 1]
            path.rewind()
            path.moveTo(dl.xy[a * 2], dl.xy[a * 2 + 1])
            for (k in a + 1 until b) path.lineTo(dl.xy[k * 2], dl.xy[k * 2 + 1])
            path.close()
            fill.color = dl.color[i]
            canvas.drawPath(path, fill)
        }
    }
}

/** About 20 pictures a second: smooth enough, and kind to a budget tablet's battery. */
private const val FRAME_NS = 45_000_000L
/** How quickly the view catches up with a new position, seconds. */
private const val EASE_S = 0.35f
