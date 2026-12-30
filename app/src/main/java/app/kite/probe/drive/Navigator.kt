package app.kite.probe.drive

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.usecase.Guidance
import app.kite.probe.domain.usecase.LocalProjection
import app.kite.probe.domain.usecase.MapLevels
import app.kite.probe.domain.usecase.RoadCheck
import app.kite.probe.domain.usecase.RoadGraph
import app.kite.probe.domain.usecase.TileGrid
import app.kite.probe.domain.usecase.TrackMath
import app.kite.probe.domain.usecase.Turn
import app.kite.probe.location.GpsFix
import app.kite.probe.location.GpsMonitor
import app.kite.probe.location.MapStore
import app.kite.probe.log.AppLog
import app.kite.probe.log.LogErrors
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A place to drive to. */
data class Destination(val name: String, val lat: Double, val lon: Double)

/** The route's line for drawing, in degrees. */
class RoutePath(val lat: DoubleArray, val lon: DoubleArray)

/**
 * Directions on the offline maps (docs/DRIVE-PLAN.md): finds the route, follows the car along it,
 * says the turns, and checks the road driven against the map. When the car is not on the maps
 * (planning at home) it shows a practice drive along the route instead.
 */
object Navigator {
    enum class Phase { OFF, FINDING, WAITING, GUIDING, ARRIVED, FAILED }

    var phase by mutableStateOf(Phase.OFF)
        private set
    var destination by mutableStateOf<Destination?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var path by mutableStateOf<RoutePath?>(null)
        private set
    var next by mutableStateOf<Turn?>(null)
        private set
    var nextM by mutableStateOf(0f)
        private set
    var remainingM by mutableStateOf(0f)
        private set
    var remainingS by mutableStateOf(0f)
        private set

    /** True while the car shown on the route is not the real one. */
    var practice by mutableStateOf(false)
        private set
    var practiceAt by mutableStateOf<Triple<Double, Double, Float>?>(null)
        private set

    /** What the road check found, in words, or null. */
    var warning by mutableStateOf<String?>(null)
        private set

    var voice by mutableStateOf(true)
        private set
    var recent by mutableStateOf<List<Destination>>(emptyList())
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + LogErrors)
    private var app: Context? = null
    private var guide: Job? = null
    private var watcher: Job? = null

    private var graph: RoadGraph? = null
    private var route: RoadGraph.Route? = null
    private var turns: List<Turn> = emptyList()
    private var step = 0
    private var offCount = 0
    private var reroutedAt = 0L
    private var lastFixNs = 0L
    private var speaker = Guidance.Speaker()
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    // The road check's own small graph of the maps around the car.
    private var near: RoadGraph? = null
    private var nearPack: MapPack? = null
    private var check = RoadCheck()

    private fun prefs(context: Context) = context.getSharedPreferences("directions", Context.MODE_PRIVATE)

    fun load(context: Context) {
        app = context.applicationContext
        val p = prefs(context)
        voice = p.getBoolean("voice", true)
        recent = p.getString("recent", "").orEmpty().lines().mapNotNull { line ->
            val f = line.split('\t')
            val lat = f.getOrNull(1)?.toDoubleOrNull()
            val lon = f.getOrNull(2)?.toDoubleOrNull()
            if (lat == null || lon == null) null else Destination(f[0], lat, lon)
        }
        watcher?.cancel()
        watcher = scope.launch { watchRoad() }
    }

    fun updateVoice(on: Boolean) {
        voice = on
        app?.let { prefs(it).edit().putBoolean("voice", on).apply() }
        if (!on) tts?.stop()
    }

    private fun remember(d: Destination) {
        recent = (listOf(d) + recent.filterNot { it.name == d.name && TrackMath.distanceM(it.lat, it.lon, d.lat, d.lon) < 50 }).take(8)
        app?.let { c ->
            prefs(c).edit().putString("recent", recent.joinToString("\n") { "${it.name.replace('\t', ' ').replace('\n', ' ')}\t${it.lat}\t${it.lon}" }).apply()
        }
    }

    fun forgetRecent() {
        recent = emptyList()
        app?.let { prefs(it).edit().remove("recent").apply() }
    }

    fun start(context: Context, to: Destination) {
        app = context.applicationContext
        stop()
        destination = to
        remember(to)
        phase = Phase.FINDING
        message = "Finding the way…"
        guide = scope.launch { guideTo(to) }
    }

    fun stop() {
        guide?.cancel()
        guide = null
        graph = null
        route = null
        path = null
        next = null
        destination = null
        practice = false
        practiceAt = null
        message = null
        phase = Phase.OFF
        tts?.stop()
    }

    private fun fail(why: String) {
        phase = Phase.FAILED
        message = why
        AppLog.i(TAG, "no route: $why")
    }

    private suspend fun guideTo(to: Destination) {
        val context = app ?: return
        MapStore.ensureLoaded(context)
        var waited = 0
        while (MapStore.pack == null && MapStore.installedTiles.isEmpty()) {
            if (waited++ > 20) return fail("There is no offline map yet. Download one under Settings, Maps.")
            delay(500)
        }
        val fix = GpsMonitor.fix
        val from = fix?.let { it.latitude to it.longitude }?.takeIf { TrackMath.distanceM(it.first, it.second, to.lat, to.lon) <= MAX_ROUTE_M }
        if (fix != null && from == null && TileGrid.idAt(fix.latitude, fix.longitude) in MapStore.installedTiles) {
            return fail("That place is more than ${(MAX_ROUTE_M / 1000).toInt()} km away: too far for an offline route.")
        }
        var g = withContext(Dispatchers.Default) { build(context, from ?: (to.lat to to.lon), to.lat to to.lon) }
            ?: return fail("No map covers that place. Download the map of its district under Settings, Maps.")
        val goal = g.snap(g.proj.x(to.lon), g.proj.y(to.lat), 800f)
            ?: return fail("No road found near that place. Download the map of its district.")
        var car = fix?.takeIf { from != null }?.let { g.snap(g.proj.x(it.longitude), g.proj.y(it.latitude), 500f, it.bearingDeg) }
        if (car == null) {
            // Not on these maps (planning at home, or no GPS yet): drive the route on screen instead.
            practice = true
            val p = MapStore.pack
            var lat = p?.lat0 ?: to.lat - 0.02
            var lon = p?.lon0 ?: to.lon
            if (TrackMath.distanceM(lat, lon, to.lat, to.lon) < 500) lat -= 0.01
            if (TrackMath.distanceM(lat, lon, to.lat, to.lon) > 30_000) { lat = to.lat - 0.02; lon = to.lon }
            g = withContext(Dispatchers.Default) { build(context, lat to lon, to.lat to to.lon) } ?: return fail("No map covers that place.")
            car = g.snap(g.proj.x(lon), g.proj.y(lat), 3000f) ?: return fail("No road found to start the practice drive from.")
        }
        graph = g
        val goalNow = g.snap(g.proj.x(to.lon), g.proj.y(to.lat), 800f) ?: goal
        if (!use(g, car, goalNow, if (practice) null else fix?.bearingDeg)) {
            return fail("The roads on the maps do not connect to that place.")
        }
        if (practice) drivePractice() else follow(to)
    }

    /** Finds the way and makes it the current route. */
    private suspend fun use(g: RoadGraph, from: RoadGraph.Snap, to: RoadGraph.Snap, heading: Float?): Boolean {
        val r = withContext(Dispatchers.Default) { g.route(from, to, heading) } ?: return false
        route = r
        turns = withContext(Dispatchers.Default) { Guidance.turns(g, r) }
        path = RoutePath(DoubleArray(r.x.size) { g.proj.lat(r.y[it]) }, DoubleArray(r.x.size) { g.proj.lon(r.x[it]) })
        step = 0
        offCount = 0
        speaker = Guidance.Speaker()
        phase = Phase.GUIDING
        message = null
        update(0f, 0f)
        AppLog.i(TAG, "route ${r.length.toInt()} m, ${turns.size} turns${if (practice) " (practice)" else ""}")
        return true
    }

    private suspend fun follow(to: Destination) {
        while (true) {
            delay(500)
            val r = route ?: return
            val g = graph ?: return
            val fix = GpsMonitor.fix
            if (fix == null || fix.elapsedNs == lastFixNs) continue
            lastFixNs = fix.elapsedNs
            val x = g.proj.x(fix.longitude)
            val y = g.proj.y(fix.latitude)
            val at = Guidance.progress(r, x, y, step)
            step = at.step
            val speed = fix.speedKmh ?: 0f
            update(at.along, speed)
            if (remainingM < 30f && at.off < 60f) return arrive()
            val limit = max(50f, (fix.accuracyM ?: 10f) * 2f)
            offCount = if (at.off > limit && speed > 8f) offCount + 1 else 0
            val now = fix.elapsedNs / 1_000_000
            if (offCount >= 4 && now - reroutedAt > 10_000) {
                reroutedAt = now
                if (!reroute(to, fix)) message = "Off the route"
            }
        }
    }

    private suspend fun reroute(to: Destination, fix: GpsFix): Boolean {
        val context = app ?: return false
        var g = graph ?: return false
        var from = g.snap(g.proj.x(fix.longitude), g.proj.y(fix.latitude), 200f, fix.bearingDeg)
        if (from == null) {
            g = withContext(Dispatchers.Default) { build(context, fix.latitude to fix.longitude, to.lat to to.lon) } ?: return false
            from = g.snap(g.proj.x(fix.longitude), g.proj.y(fix.latitude), 200f, fix.bearingDeg) ?: return false
        }
        val goal = g.snap(g.proj.x(to.lon), g.proj.y(to.lat), 800f) ?: return false
        say("Finding a new way")
        graph = g
        return use(g, from, goal, fix.bearingDeg)
    }

    /** Runs a car along the route at town speed, so turns can be seen and heard at home. */
    private suspend fun drivePractice() {
        var along = 0f
        while (true) {
            val r = route ?: return
            val g = graph ?: return
            var i = 0
            while (i < r.x.size - 2 && r.along[i + 1] < along) i++
            val span = r.along[i + 1] - r.along[i]
            val t = if (span > 0f) ((along - r.along[i]) / span).coerceIn(0f, 1f) else 0f
            val x = r.x[i] + (r.x[i + 1] - r.x[i]) * t
            val y = r.y[i] + (r.y[i + 1] - r.y[i]) * t
            val way = RoadGraph.bearing(r.x[i], r.y[i], r.x[i + 1], r.y[i + 1])
            practiceAt = Triple(g.proj.lat(y), g.proj.lon(x), way)
            update(along, PRACTICE_KMH)
            if (remainingM < 10f) return arrive()
            delay(500)
            along = min(r.length, along + PRACTICE_KMH / 3.6f * 0.5f)
        }
    }

    private fun update(along: Float, speedKmh: Float) {
        val r = route ?: return
        val turn = turns.firstOrNull { it.at > along - 15f } ?: turns.lastOrNull() ?: return
        next = turn
        nextM = max(0f, turn.at - along)
        remainingM = max(0f, r.length - along)
        remainingS = if (r.length > 0f) r.seconds * remainingM / r.length else 0f
        speaker.say(turn, nextM, speedKmh)?.let(::say)
    }

    private fun arrive() {
        phase = Phase.ARRIVED
        message = "You have arrived"
        next = null
        path = null
        AppLog.i(TAG, "arrived")
    }

    private fun say(text: String) {
        if (!voice) return
        val context = app ?: return
        val engine = tts
        if (engine == null) {
            tts = TextToSpeech(context) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
                if (ttsReady) {
                    tts?.setAudioAttributes(
                        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
                    )
                    runCatching { tts?.language = Locale.ENGLISH }
                    tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "kite")
                } else {
                    AppLog.i(TAG, "no text-to-speech on this device")
                }
            }
        } else if (ttsReady) {
            engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "kite")
        }
    }

    /** The road driven against the map, while Kite is on screen or recording. */
    private suspend fun watchRoad() {
        while (true) {
            delay(1000)
            val context = app ?: continue
            if (!DriveController.visible && !RecorderService.recording && phase != Phase.GUIDING) continue
            val fix = GpsMonitor.fix ?: continue
            if ((fix.speedKmh ?: 0f) < 12f || practice) continue
            var g = graph.takeIf { phase == Phase.GUIDING }
            if (g == null) {
                val pack = MapStore.pack
                if (pack == null) {
                    MapStore.ensureLoaded(context)
                    continue
                }
                if (pack !== nearPack) {
                    nearPack = pack
                    near = withContext(Dispatchers.Default) { RoadGraph.Builder(LocalProjection(pack.lat0, pack.lon0)).apply { add(pack) }.build() }
                    check = RoadCheck()
                }
                if (!pack.contains(fix.latitude, fix.longitude)) {
                    warning = null
                    continue
                }
                g = near ?: continue
            }
            val state = check.update(
                g, g.proj.x(fix.longitude), g.proj.y(fix.latitude), fix.bearingDeg,
                fix.speedKmh ?: 0f, fix.accuracyM ?: 50f, fix.elapsedNs / 1_000_000,
            )
            val words = when (state) {
                RoadCheck.State.OK -> null
                RoadCheck.State.NOT_ON_MAP -> "This road is not on the map"
                RoadCheck.State.WRONG_WAY -> "Wrong way: this road is one-way"
            }
            if (words != warning) {
                warning = words
                AppLog.i(TAG, "road check: ${state.name}")
                if (state == RoadCheck.State.WRONG_WAY) say("Wrong way. This road is one way.")
            }
        }
    }

    /**
     * The graph between two places: every road within a tile of either end, main roads
     * in between. Null when no map is there. Call off the main thread.
     */
    private fun build(context: Context, from: Pair<Double, Double>, to: Pair<Double, Double>): RoadGraph? {
        val installed = MapStore.installedTiles
        val built = MapStore.pack?.takeIf { MapStore.tiles.isEmpty() }
        val proj = LocalProjection((from.first + to.first) / 2, (from.second + to.second) / 2)
        val builder = RoadGraph.Builder(proj)
        var any = false
        if (built != null && (built.contains(from.first, from.second) || built.contains(to.first, to.second))) {
            builder.add(built)
            any = true
        }
        val full = (TileGrid.block(from.first, from.second) + TileGrid.block(to.first, to.second)).distinct().filter { it in installed }
        for (t in full) MapStore.readTile(context, t, overview = false)?.let { builder.add(it); any = true }
        val between = MapLevels.visible(
            installed,
            min(from.first, to.first) - 0.05, min(from.second, to.second) - 0.05,
            max(from.first, to.first) + 0.05, max(from.second, to.second) + 0.05,
        ).filterNot { it in full }.take(MAX_BETWEEN)
        for (t in between) MapStore.readTile(context, t, overview = true)?.let { builder.add(it); any = true }
        if (!any) return null
        val g = builder.build()
        AppLog.i(TAG, "road graph: ${full.size} full and ${between.size} main-road tiles, ${g.nodes} points")
        return g.takeIf { it.segments > 0 }
    }

    private const val TAG = "nav"
    private const val PRACTICE_KMH = 40f
    private const val MAX_BETWEEN = 220
    private const val MAX_ROUTE_M = 200_000.0
}
