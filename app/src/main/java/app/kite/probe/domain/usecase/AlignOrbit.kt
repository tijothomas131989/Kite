package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.RoadPoint
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** A point of the world round our car: x right, y forward, z up, metres. */
data class Point3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: Point3) = Point3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Point3) = Point3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Float) = Point3(x * k, y * k, z * k)
    fun dot(o: Point3) = x * o.x + y * o.y + z * o.z
    fun unit(): Point3 = (sqrt(dot(this)).takeIf { it > 1e-9f } ?: 1f).let { this * (1f / it) }
}

/** A position on a picture, in its pixels, from the top left. */
data class ScreenPoint(val x: Float, val y: Float)

/**
 * The surround bowl the 3D views paint the cameras on (D129), with its fixed shape (the depth
 * model's standing shape is off, D164): flat road out to [SurroundShape.FLAT_M] from our car's
 * sides, then rising with the square of the distance. The same formula as the shader's.
 */
object Bowl {
    /**
     * The seam between an end camera and a side camera, from each corner of our car: at [SEAM_AT]
     * of the way between these angles (radians from straight ahead or behind), fixed (D171).
     */
    const val SEAM_MIN = 0.25f
    const val SEAM_MAX = 1.32f
    const val SEAM_AT = 0.5f
    const val SEAM = SEAM_MIN + (SEAM_MAX - SEAM_MIN) * SEAM_AT

    /**
     * The camera (front, rear, left, right) the 3D view paints the surface at (x, y) with, where
     * that camera can see it: ahead or behind within [SEAM] of straight from our car's nearest
     * corner, else the side.
     */
    fun painter(x: Float, y: Float): Int {
        val dx = max(kotlin.math.abs(x) - QuadRig.BODY_X, 0f)
        val dy = max(kotlin.math.abs(y) - QuadRig.BODY_Y, 0f)
        return if (kotlin.math.atan2(dx, max(dy, 1e-3f)) <= SEAM) { if (y > 0f) 0 else 1 } else { if (x < 0f) 2 else 3 }
    }

    /** Height of the bowl over the ground at (x, y), metres. */
    fun height(x: Float, y: Float): Float {
        val rr = hypot(max(kotlin.math.abs(x) - QuadRig.BODY_X, 0f), max(kotlin.math.abs(y) - QuadRig.BODY_Y, 0f))
        val far = max(rr - SurroundShape.FLAT_M, 0f)
        return SurroundShape.BOWL_RISE * far * far
    }

    /**
     * Where a ray from [eye] along the unit vector [dir] meets the bowl's surface from inside; null
     * when it never does. Seen from outside, the bowl's wall is looked through.
     */
    fun hit(eye: Point3, dir: Point3): Point3? {
        var inside = eye.z > height(eye.x, eye.y)
        if (inside && dir.z < -1e-4f) {
            // The bowl is convex: a straight way to flat road crosses nothing before it.
            val g = eye + dir * (-eye.z / dir.z)
            if (height(g.x, g.y) <= 0f) return Point3(g.x, g.y, 0f)
        }
        var t = 0f
        var before: Float
        for (k in 0 until 110) {
            before = t
            t += max(0.03f, t * 0.05f)
            if (t > 90f) return null
            val p = eye + dir * t
            val f = p.z - height(p.x, p.y)
            if (!inside) {
                inside = f > 0f
                continue
            }
            if (f <= 0f) {
                var a = before
                var b = t
                for (j in 0 until 20) {
                    val m = 0.5f * (a + b)
                    val q = eye + dir * m
                    if (q.z - height(q.x, q.y) > 0f) a = m else b = m
                }
                return eye + dir * b
            }
        }
        return null
    }

    private fun lens(camera: Int): Point3 = QuadRig.CAMS[camera].let { Point3(it.px, it.py, it.pz) }

    /**
     * Where on the bowl [camera]'s picture shows the road point [road]: the road itself while the
     * bowl is flat there, else where the line from the camera to it meets the wall.
     */
    fun shownAt(camera: Int, road: RoadPoint): Point3 {
        val ground = Point3(road.x, road.y, 0f)
        if (height(road.x, road.y) <= 0f) return ground
        val c = lens(camera)
        var a = 0f
        var b = 1f
        for (j in 0 until 30) {
            val m = 0.5f * (a + b)
            val q = c + (ground - c) * m
            if (q.z - height(q.x, q.y) > 0f) a = m else b = m
        }
        return c + (ground - c) * b
    }

    /**
     * Where on the bowl a dot kept at [place] shows: a place up on the wall is on the surface
     * already; a road point out past the flat shows where [camera] paints it.
     */
    fun shown(camera: Int, place: Point3): Point3 = if (place.z > 0.001f) place else shownAt(camera, RoadPoint(place.x, place.y))

    /**
     * The road point [camera] shows at the bowl point [surface]: the reverse of [shownAt]. Null
     * where the bowl is as high as the camera, which shows no road.
     */
    fun roadUnder(camera: Int, surface: Point3): RoadPoint? {
        if (surface.z <= 0.001f) return RoadPoint(surface.x, surface.y)
        val c = lens(camera)
        if (surface.z >= c.z - 0.05f) return null
        val s = c.z / (c.z - surface.z)
        return RoadPoint(c.x + (surface.x - c.x) * s, c.y + (surface.y - c.y) * s)
    }
}

/**
 * A pinhole view: from [eye] along [forward], with [right] and [up] across the picture (all unit
 * vectors), [halfX] and [halfY] the half widths of the picture one metre away.
 */
data class Pinhole(val eye: Point3, val forward: Point3, val right: Point3, val up: Point3, val halfX: Float, val halfY: Float) {
    /** The direction seen at picture position (sx, sy) of a w × h picture. */
    fun ray(sx: Float, sy: Float, w: Float, h: Float): Point3 {
        val nx = sx / w * 2f - 1f
        val ny = 1f - sy / h * 2f
        return (forward + right * (nx * halfX) + up * (ny * halfY)).unit()
    }

    /** Where [p] shows in a w × h picture; null when it is behind the eye. */
    fun project(p: Point3, w: Float, h: Float): ScreenPoint? {
        val v = p - eye
        val z = v.dot(forward)
        if (z <= 0.1f) return null
        return ScreenPoint((v.dot(right) / z / halfX + 1f) * 0.5f * w, (1f - v.dot(up) / z / halfY) * 0.5f * h)
    }

    /** A narrow look from the same eye at [at], [span] metres across a square picture: the close-up. */
    fun closeUp(at: Point3, span: Float): Pinhole {
        val f = (at - eye).unit()
        val r = Point3(f.y, -f.x, 0f).unit().takeIf { it.dot(it) > 0.5f } ?: right
        val u = Point3(r.y * f.z - r.z * f.y, r.z * f.x - r.x * f.z, r.x * f.y - r.y * f.x)
        val half = span / 2f / sqrt((at - eye).dot(at - eye)).coerceAtLeast(0.5f)
        return Pinhole(eye, f, r, u, half, half)
    }
}

/**
 * The editor's viewpoint over the 3D bowl: looking at ([x], [y]) on the road from [distance] metres,
 * [elevation]° up, turned [azimuth]° clockwise (0: from behind the car, looking forward).
 */
data class OrbitView(
    val azimuth: Float = 0f,
    val elevation: Float = 45f,
    val distance: Float = 12f,
    val x: Float = 0f,
    val y: Float = 0f,
) {
    fun pinhole(width: Float, height: Float): Pinhole {
        val a = Math.toRadians(azimuth.toDouble()).toFloat()
        val e = Math.toRadians(elevation.toDouble()).toFloat()
        val forward = Point3(sin(a) * cos(e), cos(a) * cos(e), -sin(e))
        val right = Point3(cos(a), -sin(a), 0f)
        val up = Point3(sin(a) * sin(e), cos(a) * sin(e), cos(e))
        val eye = Point3(x, y, 0f) - forward * distance
        val w = width.coerceAtLeast(1f)
        val h = height.coerceAtLeast(1f)
        // The smaller side of the picture takes in the same angle, however the screen is turned.
        return if (w >= h) Pinhole(eye, forward, right, up, HALF * w / h, HALF) else Pinhole(eye, forward, right, up, HALF, HALF * h / w)
    }

    /** After a finger dragged the empty picture by (dx, dy) of a w × h view: round the car and higher or lower. */
    fun turned(dx: Float, dy: Float, w: Float, h: Float): OrbitView = copy(
        azimuth = (azimuth - dx / w.coerceAtLeast(1f) * TURN_DEG).mod(360f),
        elevation = (elevation + dy / h.coerceAtLeast(1f) * TILT_DEG).coerceIn(MIN_ELEVATION, MAX_ELEVATION),
    )

    /** Nearer by [factor] (two fingers apart). */
    fun zoomed(factor: Float): OrbitView = copy(distance = (distance / factor.coerceIn(0.5f, 2f)).coerceIn(MIN_DISTANCE, MAX_DISTANCE))

    /** After two fingers dragged by (dx, dy): the road looked at moves with them. */
    fun panned(dx: Float, dy: Float, h: Float): OrbitView {
        val a = Math.toRadians(azimuth.toDouble()).toFloat()
        val m = 2f * HALF * distance / h.coerceAtLeast(1f)
        val sideways = -dx * m
        val ahead = dy * m
        return copy(
            x = (x + cos(a) * sideways + sin(a) * ahead).coerceIn(-ManualAlign.LIMIT_M, ManualAlign.LIMIT_M),
            y = (y - sin(a) * sideways + cos(a) * ahead).coerceIn(-ManualAlign.LIMIT_M, ManualAlign.LIMIT_M),
        )
    }

    /**
     * The road direction of an arrow press ([dirX] right, [dirY] up on the screen), turned to the
     * nearest of the car's own axes, so one press changes one number.
     */
    fun arrow(dirX: Int, dirY: Int): RoadPoint {
        val quarter = (azimuth / 90f).roundToInt().mod(4)
        val (fx, fy) = when (quarter) {
            0 -> 0 to 1
            1 -> 1 to 0
            2 -> 0 to -1
            else -> -1 to 0
        }
        return RoadPoint((dirX * fy + dirY * fx).toFloat(), (-dirX * fx + dirY * fy).toFloat())
    }

    companion object {
        /** tan of half the angle the smaller side of the picture takes in. */
        const val HALF = 0.55f
        const val TURN_DEG = 220f
        const val TILT_DEG = 100f
        const val MIN_ELEVATION = 12f
        const val MAX_ELEVATION = 89f
        const val MIN_DISTANCE = 3f
        const val MAX_DISTANCE = 16f

        /** The view that looks outward over [camera]'s dots from above the car. */
        fun facing(camera: Int, quad: List<RoadPoint>): OrbitView {
            var x = 0f
            var y = 0f
            for (p in quad) {
                x += p.x / quad.size
                y += p.y / quad.size
            }
            // Front, rear, left, right.
            val azimuth = floatArrayOf(0f, 180f, 270f, 90f)[camera]
            return OrbitView(azimuth, 52f, 11f, x.coerceIn(-6f, 6f), y.coerceIn(-6f, 6f))
        }
    }
}
