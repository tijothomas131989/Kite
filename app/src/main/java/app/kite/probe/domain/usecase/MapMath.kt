package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.DemGrid
import app.kite.probe.domain.model.RoadClass
import app.kite.probe.domain.model.Shapes
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * A flat map around (lat0, lon0): metres east (x) and north (y). Good to about
 * 0.1% across 50 km, which is plenty for one map area (docs/MAP-PLAN.md).
 * The same formula and Earth radius as tools/map/build_pack.py.
 */
class LocalProjection(val lat0: Double, val lon0: Double) {
    private val k = PI / 180 * EARTH_R
    private val c = cos(lat0 * PI / 180)

    fun x(lon: Double): Float = ((lon - lon0) * c * k).toFloat()
    fun y(lat: Double): Float = ((lat - lat0) * k).toFloat()
    fun lat(y: Float): Double = lat0 + y / k
    fun lon(x: Float): Double = lon0 + x / (c * k)

    companion object {
        const val EARTH_R = 6371008.8
    }
}

/** Ground height from the map's DEM: bilinear between the four nearest points. */
object Ground {
    /** Metres above sea level, or null outside the grid or where it has no value. */
    fun heightM(g: DemGrid, lat: Double, lon: Double): Float? {
        val r = (g.lat - lat) / g.step
        val c = (lon - g.lon) / g.step
        if (r < 0 || c < 0 || r > g.rows - 1 || c > g.cols - 1) return null
        val r0 = floor(r).toInt().coerceAtMost(g.rows - 2).coerceAtLeast(0)
        val c0 = floor(c).toInt().coerceAtMost(g.cols - 2).coerceAtLeast(0)
        val fr = (r - r0).toFloat()
        val fc = (c - c0).toFloat()
        val a = g.dm[r0 * g.cols + c0]
        val b = g.dm[r0 * g.cols + c0 + 1]
        val d = g.dm[(r0 + 1) * g.cols + c0]
        val e = g.dm[(r0 + 1) * g.cols + c0 + 1]
        if (a == DemGrid.NONE || b == DemGrid.NONE || d == DemGrid.NONE || e == DemGrid.NONE) return null
        val top = a + (b - a) * fc
        val bottom = d + (e - d) * fc
        return (top + (bottom - top) * fr) * g.unitM
    }
}

/** How wide to draw a road. A mapped width wins; otherwise an estimate by class, marked as one. */
object RoadStyle {
    /** Typical carriageway widths in Kerala by class, in metres (an estimate for drawing only). */
    private val TYPICAL = floatArrayOf(14f, 10.5f, 9f, 7.5f, 6.5f, 5f, 4.5f, 3.5f, 3f, 1.5f)

    fun widthM(cls: Int, mappedDm: Int): Float = if (mappedDm > 0) mappedDm / 10f else TYPICAL[cls.coerceIn(0, RoadClass.COUNT - 1)]
    fun isEstimate(mappedDm: Int) = mappedDm <= 0

    /** Thinnest line on screen in pixels, so small roads never vanish when zoomed out. */
    fun minPx(cls: Int): Float = when {
        cls <= RoadClass.SECONDARY -> 3f
        cls <= RoadClass.RESIDENTIAL -> 1.6f
        else -> 1f
    }

    /** Hide small things when zoomed far out (pixels per metre), to keep drawing fast. */
    fun visible(cls: Int, pxPerM: Float): Boolean = when {
        cls <= RoadClass.TERTIARY -> true
        cls <= RoadClass.RESIDENTIAL -> pxPerM >= 0.06f
        else -> pxPerM >= 0.25f
    }
}

/** Building heights: mapped, else floors × a configurable floor height (an estimate), else unknown. */
object BuildingHeight {
    const val FLOOR_M = 3.2f

    enum class Source(val label: String) { MAPPED("mapped"), FROM_FLOORS("estimate from floors"), UNKNOWN("not known") }

    fun source(heightDm: Int, levels: Int) = when {
        heightDm > 0 -> Source.MAPPED
        levels > 0 -> Source.FROM_FLOORS
        else -> Source.UNKNOWN
    }

    fun heightM(heightDm: Int, levels: Int, floorM: Float = FLOOR_M): Float? = when (source(heightDm, levels)) {
        Source.MAPPED -> heightDm / 10f
        Source.FROM_FLOORS -> levels * floorM
        Source.UNKNOWN -> null
    }
}

/** Walking along one line of a map, for the demo car. */
object Along {
    fun lengthM(s: Shapes, i: Int): Float {
        var sum = 0f
        for (k in s.starts[i] until s.starts[i + 1] - 1) sum += seg(s.xy, k)
        return sum
    }

    /**
     * The point [d] metres along line [i] into [out] (x, y); returns the heading
     * in degrees from north. Past the end it stays at the end.
     */
    fun at(s: Shapes, i: Int, d: Float, out: FloatArray): Float {
        var left = d.coerceAtLeast(0f)
        val first = s.starts[i]
        val last = s.starts[i + 1] - 1
        for (k in first until last) {
            val len = seg(s.xy, k)
            if (left <= len || k == last - 1) {
                val f = if (len > 0f) (left / len).coerceIn(0f, 1f) else 0f
                val x0 = s.xy[k * 2]; val y0 = s.xy[k * 2 + 1]
                val x1 = s.xy[k * 2 + 2]; val y1 = s.xy[k * 2 + 3]
                out[0] = x0 + (x1 - x0) * f
                out[1] = y0 + (y1 - y0) * f
                return HeadingRules.norm((atan2((x1 - x0).toDouble(), (y1 - y0).toDouble()) * 180 / PI).toFloat())
            }
            left -= len
        }
        out[0] = s.xy[first * 2]; out[1] = s.xy[first * 2 + 1]
        return 0f
    }

    /** The longest line of the given classes (or any line if none match), or -1 if the layer is empty. */
    fun longest(s: Shapes, cls: ByteArray?, maxCls: Int): Int {
        var best = -1
        var bestLen = 0f
        for (pass in 0..1) {
            for (i in 0 until s.count) {
                if (pass == 0 && cls != null && cls[i] > maxCls) continue
                val l = lengthM(s, i)
                if (l > bestLen) { bestLen = l; best = i }
            }
            if (best >= 0) return best
        }
        return best
    }

    /**
     * The longest line of the given classes that passes within [radiusM] of the map's
     * centre (the town, not a country road at the edge); else [longest].
     */
    fun longestNearCentre(s: Shapes, cls: ByteArray?, maxCls: Int, radiusM: Float): Int {
        var best = -1
        var bestLen = 0f
        val r2 = radiusM * radiusM
        for (i in 0 until s.count) {
            if (cls != null && cls[i] > maxCls) continue
            var near = false
            for (k in s.starts[i] until s.starts[i + 1]) {
                val x = s.xy[k * 2]; val y = s.xy[k * 2 + 1]
                if (x * x + y * y <= r2) { near = true; break }
            }
            if (!near) continue
            val l = lengthM(s, i)
            if (l > bestLen) { bestLen = l; best = i }
        }
        return if (best >= 0) best else longest(s, cls, maxCls)
    }

    private fun seg(xy: FloatArray, k: Int): Float {
        val dx = xy[k * 2 + 2] - xy[k * 2]
        val dy = xy[k * 2 + 3] - xy[k * 2 + 1]
        return sqrt(dx * dx + dy * dy)
    }
}
