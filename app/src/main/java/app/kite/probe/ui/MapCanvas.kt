package app.kite.probe.ui

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kite.probe.domain.model.AreaKind
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.RoadClass
import app.kite.probe.domain.model.Shapes
import app.kite.probe.domain.model.WaterwayKind
import app.kite.probe.domain.usecase.LocalProjection
import app.kite.probe.domain.usecase.MapLevels
import app.kite.probe.drive.RoutePath
import app.kite.probe.domain.usecase.RoadStyle
import app.kite.probe.domain.usecase.TrackBuffer
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Everything the map needs to draw fast, made once per map file off the main thread:
 * one android Path per layer and 250 m cell, and terrain shading from the DEM.
 * Each frame draws only the cells on screen and creates no objects.
 */
class MapDraw(val pack: MapPack) {
    val proj = LocalProjection(pack.lat0, pack.lon0)
    val minX = proj.x(pack.west)
    val maxX = proj.x(pack.east)
    val minY = proj.y(pack.south)
    val maxY = proj.y(pack.north)
    private val cols = max(1, ((maxX - minX) / CELL).toInt() + 1)
    private val rows = max(1, ((maxY - minY) / CELL).toInt() + 1)
    val cells = cols * rows

    /** Union of the features' boxes in each cell (minX, minY, maxX, maxY), for culling. */
    val cellBox = FloatArray(cells * 4).also { b ->
        for (i in 0 until cells) { b[i * 4] = Float.MAX_VALUE; b[i * 4 + 1] = Float.MAX_VALUE; b[i * 4 + 2] = -Float.MAX_VALUE; b[i * 4 + 3] = -Float.MAX_VALUE }
    }
    val paths: Array<Array<android.graphics.Path?>> = Array(GROUPS) { arrayOfNulls(cells) }
    var shade: Bitmap? = null
        private set
    val shadeRect = RectF()

    init {
        add(pack.areas, closed = true) { i -> G_AREA + pack.areas.kind[i].toInt().coerceIn(0, AreaKind.COUNT - 1) }
        add(pack.waterways, closed = false) { i -> G_WATERWAY + pack.waterways.kind[i].toInt().coerceIn(0, WaterwayKind.COUNT - 1) }
        add(pack.buildings, closed = true) { G_BUILDING }
        add(pack.roads, closed = false) { i -> G_ROAD + pack.roads.cls[i].toInt().coerceIn(0, RoadClass.COUNT - 1) }
        makeShade()
    }

    private inline fun add(s: Shapes, closed: Boolean, group: (Int) -> Int) {
        for (i in 0 until s.count) {
            val a = s.starts[i]
            val b = s.starts[i + 1]
            if (b - a < 2) continue
            var x0 = Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
            for (k in a until b) {
                val x = s.xy[k * 2]; val y = s.xy[k * 2 + 1]
                if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
            }
            val c = cellOf((x0 + x1) / 2, (y0 + y1) / 2)
            val g = group(i)
            val path = paths[g][c] ?: android.graphics.Path().also { paths[g][c] = it }
            path.moveTo(s.xy[a * 2], s.xy[a * 2 + 1])
            for (k in a + 1 until b) path.lineTo(s.xy[k * 2], s.xy[k * 2 + 1])
            if (closed) path.close()
            cellBox[c * 4] = min(cellBox[c * 4], x0); cellBox[c * 4 + 1] = min(cellBox[c * 4 + 1], y0)
            cellBox[c * 4 + 2] = max(cellBox[c * 4 + 2], x1); cellBox[c * 4 + 3] = max(cellBox[c * 4 + 3], y1)
        }
    }

    private fun cellOf(x: Float, y: Float): Int {
        val c = ((x - minX) / CELL).toInt().coerceIn(0, cols - 1)
        val r = ((y - minY) / CELL).toInt().coerceIn(0, rows - 1)
        return r * cols + c
    }

    /**
     * Hill shading from the ground heights, light from the north-west. Kept faint: the
     * 30 m surface model includes trees and roofs, which look like blotches on flat land.
     */
    private fun makeShade() {
        val g = pack.ground ?: return
        val dx = (g.step * PI / 180 * LocalProjection.EARTH_R * cos(pack.lat0 * PI / 180)).toFloat()
        val dy = (g.step * PI / 180 * LocalProjection.EARTH_R).toFloat()
        val px = IntArray(g.rows * g.cols)
        val lx = -0.5f; val ly = 0.5f; val lz = 0.7071f
        for (r in 1 until g.rows - 1) {
            for (c in 1 until g.cols - 1) {
                val e = g.dm[r * g.cols + c + 1]; val w = g.dm[r * g.cols + c - 1]
                val n = g.dm[(r - 1) * g.cols + c]; val s = g.dm[(r + 1) * g.cols + c]
                if (e == NONE || w == NONE || n == NONE || s == NONE) continue
                val gx = -EXAGGERATE * (e - w) * g.unitM / (2 * dx)
                val gy = -EXAGGERATE * (n - s) * g.unitM / (2 * dy)
                val len = sqrt(gx * gx + gy * gy + 1f)
                val d = (gx * lx + gy * ly + lz) / len - lz
                val alpha = (min(1f, kotlin.math.abs(d) * 1.6f) * 80).toInt()
                // Bitmap row 0 is the south edge: the map canvas has north up via a flipped y axis.
                val i = (g.rows - 1 - r) * g.cols + c
                px[i] = if (d < 0) (alpha shl 24) else (alpha shl 24) or 0xFFFFFF
            }
        }
        shade = Bitmap.createBitmap(px, g.cols, g.rows, Bitmap.Config.ARGB_8888)
        val half = g.step / 2
        shadeRect.set(
            proj.x(g.lon - half), proj.y(g.lat - (g.rows - 1) * g.step - half),
            proj.x(g.lon + (g.cols - 1) * g.step + half), proj.y(g.lat + half),
        )
    }

    companion object {
        const val CELL = 250f
        const val EXAGGERATE = 1.5f
        private const val NONE = app.kite.probe.domain.model.DemGrid.NONE
        const val G_AREA = 0
        const val G_WATERWAY = G_AREA + AreaKind.COUNT
        const val G_BUILDING = G_WATERWAY + WaterwayKind.COUNT
        const val G_ROAD = G_BUILDING + 1
        const val GROUPS = G_ROAD + RoadClass.COUNT
    }
}

/** Map colours: one set for dark themes, one for light ones. */
private class MapColors(dark: Boolean) {
    val land = if (dark) 0xFF17202A.toInt() else 0xFFF2EFE9.toInt()
    /** The world outline (D91): sea, land outside the downloaded tiles, borders, the downloaded area. */
    val sea = if (dark) 0xFF0D1B2A.toInt() else 0xFFB9D6E3.toInt()
    val worldLand = land
    val border = if (dark) 0xFF5C6B7D.toInt() else 0xFFA79BA8.toInt()
    val coverage = if (dark) 0xCC2E7D5B.toInt() else 0xCC7CC49A.toInt()
    val loading = if (dark) 0xFF1E2833.toInt() else 0xFFE9E5DC.toInt()
    val area = IntArray(AreaKind.COUNT).also { a ->
        a[AreaKind.WATER] = if (dark) 0xFF1D4E78.toInt() else 0xFFAAD3DF.toInt()
        a[AreaKind.WETLAND] = if (dark) 0xFF1E3F48.toInt() else 0xFFC8E3DC.toInt()
        a[AreaKind.PARK] = if (dark) 0xFF1E3A2A.toInt() else 0xFFC8FACC.toInt()
        a[AreaKind.FOREST] = if (dark) 0xFF183324.toInt() else 0xFFADD19E.toInt()
        a[AreaKind.FARMLAND] = if (dark) 0xFF243326.toInt() else 0xFFEEF0D5.toInt()
        a[AreaKind.GRASS] = if (dark) 0xFF20362A.toInt() else 0xFFCDEBB0.toInt()
        a[AreaKind.RESIDENTIAL] = if (dark) 0xFF1D2733.toInt() else 0xFFE0DFDF.toInt()
        a[AreaKind.COMMERCIAL] = if (dark) 0xFF2A2533.toInt() else 0xFFF2DAD9.toInt()
        a[AreaKind.INDUSTRIAL] = if (dark) 0xFF2A2A30.toInt() else 0xFFEBDBE8.toInt()
        a[AreaKind.OTHER] = if (dark) 0xFF1D242C.toInt() else 0xFFE8E6E1.toInt()
        a[AreaKind.PLANTATION] = if (dark) 0xFF1F3A26.toInt() else 0xFFAEDFA3.toInt()
    }
    val water = area[AreaKind.WATER]
    val building = if (dark) 0xFF4A586B.toInt() else 0xFFD9D0C9.toInt()
    val buildingEdge = if (dark) 0xFF627389.toInt() else 0xFFBCA9A1.toInt()
    val casing = if (dark) 0xFF0B1016.toInt() else 0xFF9A9A9A.toInt()
    val road = IntArray(RoadClass.COUNT).also { r ->
        r[RoadClass.MOTORWAY] = 0xFFE892A2.toInt()
        r[RoadClass.TRUNK] = if (dark) 0xFFE0904A.toInt() else 0xFFF9B29C.toInt()
        r[RoadClass.PRIMARY] = if (dark) 0xFFE0A84A.toInt() else 0xFFFCD6A4.toInt()
        r[RoadClass.SECONDARY] = if (dark) 0xFFD8C86A.toInt() else 0xFFF7FABF.toInt()
        for (c in RoadClass.TERTIARY..RoadClass.RESIDENTIAL) r[c] = if (dark) 0xFFC8D0DA.toInt() else 0xFFFFFFFF.toInt()
        r[RoadClass.SERVICE] = if (dark) 0xFF8C98A8.toInt() else 0xFFFFFFFF.toInt()
        r[RoadClass.TRACK] = if (dark) 0xFF8A7A5A.toInt() else 0xFFAC8327.toInt()
        r[RoadClass.PATH] = if (dark) 0xFF6E7A8A.toInt() else 0xFFFA8072.toInt()
    }
    val track = 0xFF64B5F6.toInt()
    val car = 0xFFFF7043.toInt()
    val label = if (dark) 0xFFE6EDF5.toInt() else 0xFF22303C.toInt()
    val halo = if (dark) 0xFF0B1016.toInt() else 0xFFFFFFFF.toInt()
}

/** Draw order of the area kinds: land use first, green next, water on top. */
private val AREA_ORDER = intArrayOf(
    AreaKind.OTHER, AreaKind.RESIDENTIAL, AreaKind.COMMERCIAL, AreaKind.INDUSTRIAL, AreaKind.FARMLAND,
    AreaKind.PLANTATION, AreaKind.GRASS, AreaKind.PARK, AreaKind.FOREST, AreaKind.WETLAND, AreaKind.WATER,
)
private val WATERWAY_WIDTH = floatArrayOf(12f, 8f, 3f, 1.5f)

/** Where the car is on the map, in map metres. Null x means unknown or outside the map. */
class CarOnMap(val x: Float, val y: Float, val heading: Float?)

/**
 * The real map (docs/MAP-PLAN.md M1): land use, water, rivers, buildings, roads
 * and places from OpenStreetMap, hill shading from the DEM, the drive track and
 * the car. Pinch or + / − to zoom, drag to look around, ◎ to follow the car again.
 * Heading up turns the map so the car points up. Nothing here needs a tap while driving.
 */
@Composable
fun RealMap(
    /** The world outline, the downloaded tiles and the map in use, in one projection (D91). */
    scene: MapScene,
    /** Reads the downloaded tiles on screen; null when there are none. */
    cache: MapTileCache?,
    car: CarOnMap?,
    track: TrackBuffer?,
    headingUp: Boolean,
    showBuildings: Boolean,
    showTerrain: Boolean,
    /** Satellite pictures instead of the map's land colours (when the tiles have them). */
    showSatellite: Boolean,
    /** Phones: one finger drags the map. Swipe-page screens: one finger turns pages, two move the map. */
    oneFingerPan: Boolean,
    modifier: Modifier,
    /** Full screen (owner, 17 Dec): no rounded corners, see-through buttons. */
    fullBleed: Boolean = false,
    /** Room kept free for the page's own buttons over the map (top row, page dots). */
    chrome: PaddingValues = PaddingValues(0.dp),
    /** The route of the directions, in degrees. */
    route: RoutePath? = null,
    /** A spot pressed and held: latitude and longitude. */
    onHold: ((Double, Double) -> Unit)? = null,
) {
    val pal = LocalPalette.current
    val colors = remember(pal.dark) { MapColors(pal.dark) }
    // View: centre in the frame's metres and zoom in pixels per metre (0 = fit on first draw).
    // A new frame (other maps on the device) starts the view again.
    val frameKey = "${scene.frame.lat0},${scene.frame.lon0}"
    var cx by rememberSaveable(frameKey) { mutableFloatStateOf(0f) }
    var cy by rememberSaveable(frameKey) { mutableFloatStateOf(0f) }
    var scale by rememberSaveable(frameKey) { mutableFloatStateOf(0f) }
    var follow by rememberSaveable { mutableStateOf(true) }
    val tools = remember { DrawTools() }
    val rot = if (headingUp && car?.heading != null) car.heading else 0f
    val following = follow && car != null
    val carNow by rememberUpdatedState(car)
    val rotNow by rememberUpdatedState(rot)
    val holdNow by rememberUpdatedState(onHold)
    val frameNow by rememberUpdatedState(scene.frame)
    // The route in the frame's metres, made again only when the route or the frame changes.
    val routeXy = remember(route, frameKey) {
        route?.let { r -> FloatArray(r.lat.size * 2) { i -> if (i % 2 == 0) scene.frame.x(r.lon[i / 2]) else scene.frame.y(r.lat[i / 2]) } }
    }

    Box(modifier.clipToBounds().background(androidx.compose.ui.graphics.Color(colors.sea), RoundedCornerShape(if (fullBleed) 0.dp else 16.dp))) {
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(oneFingerPan) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        do {
                            val event = awaitPointerEvent()
                            val fingers = event.changes.count { it.pressed }
                            if (scale > 0f && (fingers >= 2 || (oneFingerPan && fingers == 1))) {
                                val zoom = event.calculateZoom()
                                val pan = event.calculatePan()
                                scale = (scale * zoom).coerceIn(MIN_SCALE, MAX_SCALE)
                                if (pan.x != 0f || pan.y != 0f) {
                                    // Screen drag to map metres: undo the turn, then the zoom (y points south on screen).
                                    val r = rotNow * PI.toFloat() / 180f
                                    val sx = pan.x * cos(r) - pan.y * sin(r)
                                    val sy = pan.x * sin(r) + pan.y * cos(r)
                                    val c = carNow
                                    if (follow && c != null) { cx = c.x; cy = c.y }
                                    follow = false
                                    cx -= sx / scale
                                    cy += sy / scale
                                }
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            }
                        } while (event.changes.any { it.pressed })
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(onLongPress = { at ->
                        val hold = holdNow ?: return@detectTapGestures
                        val back = android.graphics.Matrix()
                        if (!tools.m.invert(back)) return@detectTapGestures
                        val pt = floatArrayOf(at.x, at.y)
                        back.mapPoints(pt)
                        hold(frameNow.lat(pt[1]), frameNow.lon(pt[0]))
                    })
                }
                .semantics { contentDescription = "Offline map" },
        ) {
            // Reading the version draws again when a tile is ready.
            if ((cache?.version ?: 0) < 0) return@Canvas
            val w = size.width
            val h = size.height
            if (scale <= 0f) {
                val f = scene.fitBox
                scale = min(w / max(f.width(), 1f), h / max(f.height(), 1f)).coerceIn(MIN_SCALE, MAX_SCALE)
                if (car != null) scale = max(scale, w / 1500f)
                cx = f.centerX(); cy = f.centerY()
            }
            val vx = if (following) car!!.x else cx
            val vy = if (following) car!!.y else cy
            drawIntoCanvas { canvas ->
                tools.drawScene(
                    canvas.nativeCanvas, scene, cache, colors, density, w, h, vx, vy, scale, rot, showBuildings, showTerrain, track, car,
                    showSatellite, routeXy,
                )
            }
        }
        // Zoom and follow buttons: reachable with a TV remote. Full screen: bare icons, close together.
        Column(
            Modifier.align(Alignment.CenterEnd).padding(chrome).padding(if (fullBleed) 4.dp else 8.dp),
            verticalArrangement = Arrangement.spacedBy(if (fullBleed) 0.dp else 8.dp),
        ) {
            if (fullBleed) {
                BareIcon(Icons.Filled.Add, "Zoom in", size = 30.dp) { if (scale > 0f) scale = (scale * 1.6f).coerceAtMost(MAX_SCALE) }
                BareIcon(KiteIcons.Remove, "Zoom out", size = 30.dp) { if (scale > 0f) scale = (scale / 1.6f).coerceAtLeast(MIN_SCALE) }
                if (car != null) BareIcon(KiteIcons.MyLocation, "Follow the car", tint = if (following) pal.accent.c() else MapInk) { follow = true }
            } else {
                MapButton("+", "Zoom in") { if (scale > 0f) scale = (scale * 1.6f).coerceAtMost(MAX_SCALE) }
                MapButton("−", "Zoom out") { if (scale > 0f) scale = (scale / 1.6f).coerceAtLeast(MIN_SCALE) }
                if (car != null) MapButton(if (following) "◉" else "◎", "Follow the car") { follow = true }
            }
        }
        // Full screen: the page's compass button says north up or heading up.
        if (!fullBleed) {
            Text(
                if (headingUp && car?.heading != null) "heading up" else "N ↑",
                fontSize = 14.sp, fontWeight = FontWeight.Bold, color = androidx.compose.ui.graphics.Color(colors.label),
                modifier = Modifier.align(Alignment.TopStart).padding(10.dp),
            )
        }
        ScaleBar(scale, colors, fullBleed, Modifier.align(Alignment.BottomEnd).padding(chrome).padding(end = 10.dp, bottom = 26.dp))
        // The credit line is required by the data licences: always visible, short. A tap opens the full licence lines.
        var credits by remember { mutableStateOf(false) }
        val maps = scene.installed.isNotEmpty() || scene.base != null
        val imagery = scene.baseImagery
        val sat = cache?.anySatellite == true || imagery?.hasSatellite == true
        val short = (if (maps) "© OpenStreetMap · Copernicus" else "Natural Earth") +
            (if (!(showSatellite && sat) && (imagery?.hasLand == true || cache != null)) " · ESA" else "") + "  ⓘ"
        Text(
            short,
            style = if (fullBleed) mapText(11.sp) else androidx.compose.ui.text.TextStyle(fontSize = 11.sp, color = androidx.compose.ui.graphics.Color(colors.label)),
            maxLines = 1,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(chrome)
                .padding(start = 6.dp, top = 6.dp, bottom = 6.dp, end = 100.dp)
                .then(if (fullBleed) Modifier else Modifier.background(androidx.compose.ui.graphics.Color(colors.halo).copy(alpha = 0.85f), RoundedCornerShape(4.dp)))
                .focusRing(RoundedCornerShape(4.dp))
                .clickable { credits = true }
                .padding(horizontal = 6.dp, vertical = 2.dp)
                .semantics { contentDescription = "Map data credits and licences" },
        )
        if (credits) {
            MapPopup("Map data and licences", onClose = { credits = false }) {
                if (maps) {
                    Text("Map data © OpenStreetMap contributors, under the Open Database Licence (ODbL).", fontSize = 15.sp)
                    Text(
                        (scene.base?.pack?.sources ?: cache?.sources)?.trim()
                            ?: ("Ground height: produced using Copernicus WorldDEM-30 © DLR e.V. 2010-2014 and © Airbus Defence and Space GmbH 2014-2018 " +
                                "provided under COPERNICUS by the European Union and ESA; all rights reserved. The organisations in charge of the " +
                                "Copernicus programme by law or by delegation do not incur any liability for any use of the Copernicus WorldDEM-30."),
                        fontSize = 14.sp, color = pal.muted.c(),
                    )
                }
                val more = imageryCredits(sat, imagery?.hasLand == true || cache != null, showSatellite).trim()
                if (more.isNotEmpty()) Text(more, fontSize = 14.sp, color = pal.muted.c())
                Text("World outline: Made with Natural Earth (public domain), India's own borders.", fontSize = 14.sp, color = pal.muted.c())
            }
        }
    }
}

/** Full credit lines for the pictures on the map (Copernicus Sentinel data notice; WorldCover CC BY 4.0). */
private fun imageryCredits(hasSatellite: Boolean, hasLand: Boolean, satellite: Boolean): String {
    val sb = StringBuilder()
    if (satellite && hasSatellite) sb.append("\nSatellite pictures: contains modified Copernicus Sentinel data 2023–2025.")
    if (hasLand && !(satellite && hasSatellite)) {
        sb.append("\nLand cover: © ESA WorldCover project 2021 / Contains modified Copernicus Sentinel data (2021) processed by ESA WorldCover consortium (CC BY 4.0).")
    }
    return sb.toString()
}

@Composable
private fun MapButton(text: String, description: String, onClick: () -> Unit) {
    val p = LocalPalette.current
    val shape = RoundedCornerShape(12.dp)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(48.dp)
            .background(p.card.c().copy(alpha = 0.92f), shape)
            .focusRing(shape)
            .clickable(onClick = onClick)
            .semantics { contentDescription = description },
    ) {
        Text(text, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = p.text.c())
    }
}

/** A round-number distance and a bar that long. */
@Composable
private fun ScaleBar(pxPerM: Float, colors: MapColors, bare: Boolean, modifier: Modifier) {
    if (pxPerM <= 0f) return
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val metres = niceMetres(120f * density / pxPerM)
    val widthDp = (metres * pxPerM / density).dp
    Column(modifier, horizontalAlignment = Alignment.End) {
        val ink = if (bare) MapInk else androidx.compose.ui.graphics.Color(colors.label)
        val label = if (metres >= 1000) "${(metres / 1000).toInt()} km" else "${metres.toInt()} m"
        if (bare) Text(label, style = mapText(11.sp)) else Text(label, fontSize = 11.sp, color = ink)
        Box(Modifier.size(widthDp, 3.dp).background(ink))
    }
}

internal fun niceMetres(m: Float): Float {
    if (m <= 0f) return 1f
    val p = 10f.pow(floor(ln(m.toDouble()) / ln(10.0)).toFloat())
    val f = m / p
    return p * when {
        f >= 5f -> 5f
        f >= 2f -> 2f
        else -> 1f
    }
}

/** The whole world fits on a phone (D91). */
private const val ROUTE_COLOUR = 0xFF1A73E8.toInt()
private const val MIN_SCALE = 0.00001f
private const val MAX_SCALE = 12f

/** Paints, matrix and buffers kept between frames, so drawing creates no objects. */
private class DrawTools {
    val m = Matrix()
    val pt = FloatArray(2)
    var visible = BooleanArray(0)
    val trackPath = android.graphics.Path()
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 30f; isFakeBoldText = true }
    val carPath = android.graphics.Path()

    /** Tile pictures on screen, mirrored because the canvas has y pointing north. */
    private fun pictures(c: android.graphics.Canvas, rects: Array<RectF>, bitmaps: Array<Bitmap?>, x0: Float, y0: Float, x1: Float, y1: Float) {
        for (i in rects.indices) {
            val b = bitmaps[i] ?: continue
            val r = rects[i]
            if (r.left > x1 || r.right < x0 || r.top > y1 || r.bottom < y0) continue
            c.save()
            c.scale(1f, -1f, 0f, r.centerY())
            c.drawBitmap(b, null, r, bitmapPaint)
            c.restore()
        }
    }

    private val tileList = ArrayList<String>()
    private var tileListKey = ""
    private var names = 0

    /**
     * One frame of the map page (D91): the world outline, the map in use where no downloaded
     * tile covers it, every downloaded tile on screen in its own place, then the track, the car
     * and the labels. Creates no objects once the tiles are read.
     */
    fun drawScene(
        c: android.graphics.Canvas, sc: MapScene, cache: MapTileCache?, col: MapColors, u: Float, w: Float, h: Float,
        vx: Float, vy: Float, s: Float, rot: Float, buildings: Boolean, terrain: Boolean, track: TrackBuffer?, car: CarOnMap?,
        satelliteWanted: Boolean,
        route: FloatArray? = null,
    ) {
        m.reset()
        m.preTranslate(w / 2, h / 2)
        m.preRotate(-rot)
        m.preScale(s, -s)
        m.preTranslate(-vx, -vy)
        // What part of the frame is on screen: a box around the turned view.
        val r = sqrt(w * w + h * h) / 2 / s
        val vx0 = vx - r; val vx1 = vx + r; val vy0 = vy - r; val vy1 = vy + r
        val fr = sc.frame
        // Downloaded tiles on screen, nearest the middle first (worked out again only when the view moves a lot).
        val key = "${(vx0 / 2000).toInt()},${(vy0 / 2000).toInt()},${(vx1 / 2000).toInt()},${(vy1 / 2000).toInt()},${sc.installed.size}"
        if (key != tileListKey) {
            tileListKey = key
            tileList.clear()
            tileList.addAll(MapLevels.visible(sc.installed, fr.lat(vy0).coerceAtLeast(-90.0), fr.lon(vx0).coerceAtLeast(-180.0), fr.lat(vy1).coerceAtMost(90.0), fr.lon(vx1).coerceAtMost(180.0)))
        }
        val zoom = MapLevels.zoom(s, tileList.size)
        cache?.want(if (zoom == MapLevels.Zoom.WORLD) emptyList() else tileList, zoom == MapLevels.Zoom.DETAIL)
        val satellite = satelliteWanted && (cache?.anySatellite == true || sc.baseImagery?.hasSatellite == true)

        c.save()
        c.concat(m)
        // 1. The world: countries over the sea, then their borders.
        val wp = sc.world
        if (wp != null) {
            val lv = wp.levels[if (s < 0.0002f || wp.levels.size == 1) 0 else wp.levels.size - 1]
            fill.color = col.worldLand
            for (i in lv.indices) if (inView(wp.boxes, i, vx0, vy0, vx1, vy1)) c.drawPath(lv[i], fill)
            stroke.color = col.border
            stroke.strokeWidth = 1.2f * u / s
            for (i in lv.indices) if (inView(wp.boxes, i, vx0, vy0, vx1, vy1)) c.drawPath(lv[i], stroke)
        }
        // 2. The map in use (built in, or a file), except where a downloaded tile covers it.
        val base = sc.base
        val ba = sc.baseAffine
        if (base != null && ba != null) {
            c.save()
            for (t in tileList) sc.tileRects[t]?.let { c.clipOutRect(it) }
            c.translate(ba[1], ba[2])
            c.scale(ba[0], 1f)
            layer(c, base, sc.baseImagery, (vx0 - ba[1]) / ba[0], vy0 - ba[2], (vx1 - ba[1]) / ba[0], vy1 - ba[2], col, s, buildings, terrain, satellite)
            c.restore()
        }
        // 3. Downloaded tiles: far out a coloured patch, closer their roads and rivers, close in everything.
        if (zoom == MapLevels.Zoom.WORLD || cache == null) {
            fill.color = col.coverage
            for (t in tileList) sc.tileRects[t]?.let { c.drawRect(it, fill) }
        } else {
            val full = zoom == MapLevels.Zoom.DETAIL
            for (t in tileList) {
                val tr = sc.tileRects[t] ?: continue
                val tl = cache.get(t, full)
                if (tl == null) {
                    fill.color = col.loading
                    c.drawRect(tr, fill)
                    continue
                }
                val a = layerAffine(tl.draw, fr)
                c.save()
                c.clipRect(tr)
                c.translate(a[1], a[2])
                c.scale(a[0], 1f)
                layer(c, tl.draw, tl.imagery, (vx0 - a[1]) / a[0], vy0 - a[2], (vx1 - a[1]) / a[0], vy1 - a[2], col, s, buildings, terrain, satellite)
                c.restore()
            }
        }
        // The way to the destination, under the drive so far.
        if (route != null && route.size >= 4) {
            trackPath.rewind()
            trackPath.moveTo(route[0], route[1])
            for (i in 1 until route.size / 2) trackPath.lineTo(route[2 * i], route[2 * i + 1])
            stroke.color = col.halo
            stroke.strokeWidth = 11f * u / s
            c.drawPath(trackPath, stroke)
            stroke.color = ROUTE_COLOUR
            stroke.strokeWidth = 7f * u / s
            c.drawPath(trackPath, stroke)
            fill.color = ROUTE_COLOUR
            c.drawCircle(route[route.size - 2], route[route.size - 1], 9f * u / s, fill)
        }
        // The drive so far.
        if (track != null && track.size >= 2) {
            trackPath.rewind()
            for (i in 0 until track.size) {
                val x = fr.x(track.lon(i)); val y = fr.y(track.lat(i))
                if (i == 0) trackPath.moveTo(x, y) else trackPath.lineTo(x, y)
            }
            stroke.color = col.track
            stroke.strokeWidth = 4f / s
            c.drawPath(trackPath, stroke)
        }
        c.restore()

        // The downloaded area as a dot when it is too small to see (the whole world on screen).
        val box = sc.installedBox
        if (box != null && box.width() * s < 14f * u) {
            pt[0] = box.centerX(); pt[1] = box.centerY()
            m.mapPoints(pt)
            fill.color = col.halo
            c.drawCircle(pt[0], pt[1], 8f * u, fill)
            fill.color = col.coverage or (0xFF shl 24)
            c.drawCircle(pt[0], pt[1], 6f * u, fill)
        }
        // Country names far out; place names close in.
        if (wp != null && s < 0.004f) countryNames(c, wp, col, u, w, h, s)
        names = 0
        if (s >= 1.5f) {
            if (base != null && ba != null) placeNames(c, base, ba, col, u, w, h)
            if (cache != null && zoom == MapLevels.Zoom.DETAIL) {
                for (t in tileList) {
                    val tl = cache.get(t, true) ?: continue
                    if (!tl.overview) placeNames(c, tl.draw, layerAffine(tl.draw, fr), col, u, w, h)
                }
            }
        }

        // The car: an arrow if the heading is known, a dot if not. Same size at every zoom.
        if (car != null) {
            pt[0] = car.x; pt[1] = car.y
            m.mapPoints(pt)
            fill.color = col.halo
            c.drawCircle(pt[0], pt[1], 13f * u, fill)
            fill.color = col.car
            if (car.heading == null) {
                c.drawCircle(pt[0], pt[1], 9f * u, fill)
            } else {
                c.save()
                c.translate(pt[0], pt[1])
                c.rotate(car.heading - rot)
                carPath.rewind()
                carPath.moveTo(0f, -15f * u); carPath.lineTo(9.5f * u, 10f * u); carPath.lineTo(0f, 5f * u); carPath.lineTo(-9.5f * u, 10f * u); carPath.close()
                c.drawPath(carPath, fill)
                c.restore()
            }
        }
    }

    private val affineOut = FloatArray(3)
    private var affineFor: MapDraw? = null
    private var affineFrame: LocalProjection? = null

    /** A layer's metres to the frame's (cached for the last layer asked). */
    private fun layerAffine(d: MapDraw, fr: LocalProjection): FloatArray {
        if (affineFor !== d || affineFrame !== fr) {
            MapLevels.affine(d.pack.lat0, d.pack.lon0, fr.lat0, fr.lon0).copyInto(affineOut)
            affineFor = d; affineFrame = fr
        }
        return affineOut
    }

    private fun inView(b: FloatArray, i: Int, x0: Float, y0: Float, x1: Float, y1: Float) =
        b[i * 4] <= x1 && b[i * 4 + 2] >= x0 && b[i * 4 + 1] <= y1 && b[i * 4 + 3] >= y0

    /** One map file or tile, in its own metres; the canvas already places it in the frame. */
    private fun layer(
        c: android.graphics.Canvas, d: MapDraw, img: ImageryDraw?, vx0: Float, vy0: Float, vx1: Float, vy1: Float,
        col: MapColors, s: Float, buildings: Boolean, terrain: Boolean, satelliteWanted: Boolean,
    ) {
        if (visible.size < d.cells) visible = BooleanArray(d.cells)
        val cells = d.cells
        for (i in 0 until cells) {
            visible[i] = d.cellBox[i * 4] <= vx1 && d.cellBox[i * 4 + 2] >= vx0 && d.cellBox[i * 4 + 1] <= vy1 && d.cellBox[i * 4 + 3] >= vy0
        }
        val satellite = satelliteWanted && img?.hasSatellite == true
        if (satellite) {
            // Satellite pictures instead of the land colours; roads and rivers on top.
            pictures(c, img!!.rects, img.satellite, vx0, vy0, vx1, vy1)
        } else {
            // Land cover where the tile has it (it knows the sea); else the world outline shows through.
            if (img != null && img.hasLand) pictures(c, img.rects, img.land, vx0, vy0, vx1, vy1)
            for (k in AREA_ORDER) {
                fill.color = col.area[k]
                group(c, d, MapDraw.G_AREA + k, cells, fill)
            }
            // Hill shading, over the land and under the roads.
            val shade = d.shade
            if (terrain && shade != null) c.drawBitmap(shade, null, d.shadeRect, bitmapPaint)
        }
        // Rivers, canals and streams.
        stroke.color = col.water
        for (k in 0 until WaterwayKind.COUNT) {
            if (k == WaterwayKind.DRAIN && s < 0.5f) continue
            stroke.strokeWidth = max(WATERWAY_WIDTH[k], 1.2f / s)
            group(c, d, MapDraw.G_WATERWAY + k, cells, stroke)
        }
        // Buildings: only when near enough to see them; on the satellite view as outlines, close in.
        if (buildings && satellite && s >= 1.2f) {
            stroke.color = col.buildingEdge
            stroke.strokeWidth = 1.5f / s
            group(c, d, MapDraw.G_BUILDING, cells, stroke)
        } else if (buildings && !satellite && s >= 0.18f) {
            fill.color = col.building
            group(c, d, MapDraw.G_BUILDING, cells, fill)
            if (s >= 1.2f) {
                stroke.color = col.buildingEdge
                stroke.strokeWidth = 1f / s
                group(c, d, MapDraw.G_BUILDING, cells, stroke)
            }
        }
        // Roads, small first so main roads stay on top; a dark edge on the bigger ones.
        for (k in RoadClass.PATH downTo RoadClass.MOTORWAY) {
            if (!RoadStyle.visible(k, s)) continue
            val width = max(RoadStyle.widthM(k, 0), RoadStyle.minPx(k) / s)
            if (k <= RoadClass.RESIDENTIAL && s >= 0.12f) {
                stroke.color = col.casing
                stroke.strokeWidth = width + 2f / s
                group(c, d, MapDraw.G_ROAD + k, cells, stroke)
            }
            stroke.color = col.road[k]
            stroke.strokeWidth = width
            group(c, d, MapDraw.G_ROAD + k, cells, stroke)
        }
        // Places as small dots.
        if (s >= 0.4f) {
            val pl = d.pack.places
            for (i in 0 until pl.count) {
                val x = pl.x[i]; val y = pl.y[i]
                if (x < vx0 || x > vx1 || y < vy0 || y > vy1) continue
                fill.color = PLACE_COLORS[pl.kind[i].toInt().coerceIn(0, PLACE_COLORS.size - 1)]
                c.drawCircle(x, y, 5f / s, fill)
            }
        }
    }

    /** Place names of one layer, upright on screen; at most 40 on screen in all. */
    private fun placeNames(c: android.graphics.Canvas, d: MapDraw, a: FloatArray, col: MapColors, u: Float, w: Float, h: Float) {
        val pl = d.pack.places
        text.textSize = 13f * u
        for (i in 0 until pl.count) {
            if (names >= 40) return
            val name = d.pack.names[pl.name[i]]
            if (name.isEmpty()) continue
            pt[0] = pl.x[i] * a[0] + a[1]; pt[1] = pl.y[i] + a[2]
            m.mapPoints(pt)
            if (pt[0] < 0 || pt[0] > w || pt[1] < 0 || pt[1] > h) continue
            label(c, name, pt[0] + 6f * u, pt[1] + 4.5f * u, col, u)
            names++
        }
    }

    /** Country names far out: the big ones first, smaller ones as the map comes closer. */
    private fun countryNames(c: android.graphics.Canvas, wp: WorldPaths, col: MapColors, u: Float, w: Float, h: Float, s: Float) {
        val maxRank = when {
            s < 0.00003f -> 2
            s < 0.0001f -> 3
            s < 0.0004f -> 5
            else -> 7
        }
        text.textSize = 12f * u
        var shown = 0
        for (i in wp.names.indices) {
            if (wp.rank[i] > maxRank) continue
            pt[0] = wp.labelX[i]; pt[1] = wp.labelY[i]
            m.mapPoints(pt)
            if (pt[0] < 0 || pt[0] > w || pt[1] < 0 || pt[1] > h) continue
            val half = text.measureText(wp.names[i]) / 2
            label(c, wp.names[i], pt[0] - half, pt[1], col, u)
            if (++shown >= 60) return
        }
    }

    private fun label(c: android.graphics.Canvas, t: String, x: Float, y: Float, col: MapColors, u: Float) {
        text.style = Paint.Style.STROKE; text.strokeWidth = 3f * u; text.color = col.halo
        c.drawText(t, x, y, text)
        text.style = Paint.Style.FILL; text.color = col.label
        c.drawText(t, x, y, text)
    }

    private fun group(c: android.graphics.Canvas, d: MapDraw, g: Int, cells: Int, paint: Paint) {
        val row = d.paths[g]
        for (i in 0 until cells) {
            if (!visible[i]) continue
            val p = row[i] ?: continue
            c.drawPath(p, paint)
        }
    }
}

private val PLACE_COLORS = intArrayOf(
    0xFFE53935.toInt(), // fuel
    0xFFD81B60.toInt(), // hospital
    0xFF3949AB.toInt(), // police
    0xFF8E24AA.toInt(), // school
    0xFF6D4C41.toInt(), // worship
    0xFFFB8C00.toInt(), // food
    0xFF00897B.toInt(), // shop
    0xFF43A047.toInt(), // bank
    0xFF00ACC1.toInt(), // pharmacy
    0xFF1E88E5.toInt(), // bus
    0xFF7CB342.toInt(), // charging
)
