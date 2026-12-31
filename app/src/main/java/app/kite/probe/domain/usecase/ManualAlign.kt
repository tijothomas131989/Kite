package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.AlignPicture
import app.kite.probe.domain.model.AlignPin
import app.kite.probe.domain.model.CameraAlignment
import app.kite.probe.domain.model.RoadPoint
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * The maths of the manual alignment (docs/MANUAL-ALIGN.md, D168). A camera's picture is placed by
 * the four dots of [CameraAlignment]: the perspective warp of the road that takes the starting dots to
 * them. As a warp of the directions seen from the camera it is linear, so it folds into the three
 * vectors the views already use for each camera ([Rig]), and the raw picture has its own matrix.
 * The dots added inside a picture (D175) then bend where it is read ([PinWarp]).
 */
object ManualAlign {
    const val CAMERAS = 4
    const val CORNERS = 4
    /** Handles of a camera: 0..3 its corner dots, 4..7 its sides (far, right, near, left). */
    const val HANDLES = 8
    /** Handles from here on are the eight round the camera's outline ([Outlines]), D180. */
    const val OUTLINE = 100
    /** No dot goes farther than this from the middle of the car, metres. */
    const val LIMIT_M = 12f
    /** A side of a camera's picture is at least this long, metres. */
    const val MIN_SIDE_M = 0.3f

    /**
     * Where the dots start: well inside each camera's view, clear of our car, and near enough
     * (4 m at most) for the picture to still show the road's grain. Seen from above, front up.
     */
    val DEFAULTS: List<List<RoadPoint>> = listOf(
        listOf(RoadPoint(-2.2f, 4.0f), RoadPoint(2.2f, 4.0f), RoadPoint(1.4f, 2.5f), RoadPoint(-1.4f, 2.5f)),
        listOf(RoadPoint(-1.4f, -2.5f), RoadPoint(1.4f, -2.5f), RoadPoint(2.2f, -4.0f), RoadPoint(-2.2f, -4.0f)),
        listOf(RoadPoint(-2.6f, 1.7f), RoadPoint(-1.2f, 1.7f), RoadPoint(-1.2f, -1.7f), RoadPoint(-2.6f, -1.7f)),
        listOf(RoadPoint(1.2f, 1.7f), RoadPoint(2.6f, 1.7f), RoadPoint(2.6f, -1.7f), RoadPoint(1.2f, -1.7f)),
    )

    /** The cameras that share ground with camera i: its neighbours round the car. */
    val NEIGHBOURS = listOf(intArrayOf(2, 3), intArrayOf(2, 3), intArrayOf(0, 1), intArrayOf(0, 1))

    fun initial(): CameraAlignment = CameraAlignment(on = false, picture = AlignPicture.CORRECTED, corrected = DEFAULTS, fisheye = DEFAULTS)

    /** Where handle [h] of a quad is: a corner, or the middle of a side. */
    fun handle(quad: List<RoadPoint>, h: Int): RoadPoint {
        if (h < CORNERS) return quad[h]
        val a = quad[h - CORNERS]; val b = quad[(h - CORNERS + 1) % CORNERS]
        return RoadPoint((a.x + b.x) / 2f, (a.y + b.y) / 2f)
    }

    /**
     * The quad with handle [h] moved by ([dx], [dy]) metres: a corner alone, or both ends of a side.
     * Unchanged when the move would fold the picture or make it vanishingly small.
     */
    fun move(quad: List<RoadPoint>, h: Int, dx: Float, dy: Float): List<RoadPoint> {
        val moved = if (h < CORNERS) intArrayOf(h) else intArrayOf(h - CORNERS, (h - CORNERS + 1) % CORNERS)
        val next = quad.mapIndexed { i, p ->
            if (i in moved) RoadPoint((p.x + dx).coerceIn(-LIMIT_M, LIMIT_M), (p.y + dy).coerceIn(-LIMIT_M, LIMIT_M)) else p
        }
        return if (usable(next)) next else quad
    }

    /** Four dots that still make a picture: going round the same way (clockwise from above), never folded. */
    fun usable(quad: List<RoadPoint>): Boolean {
        if (quad.size != CORNERS) return false
        for (i in 0 until CORNERS) {
            val a = quad[i]; val b = quad[(i + 1) % CORNERS]; val c = quad[(i + 2) % CORNERS]
            if (!a.x.isFinite() || !a.y.isFinite() || hypot(b.x - a.x, b.y - a.y) < MIN_SIDE_M) return false
            // Every corner turns right, clearly: convex and not mirrored.
            if ((b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x) > -0.02f) return false
        }
        return true
    }

    /**
     * The homography (row-major 3×3) with h(from[k]) ∝ to[k], scaled so that its third row is
     * positive at the four points; null when the points do not give one.
     */
    fun homography(from: List<RoadPoint>, to: List<RoadPoint>): DoubleArray? {
        val a = Array(8) { DoubleArray(9) }
        for (k in 0 until CORNERS) {
            val x = from[k].x.toDouble(); val y = from[k].y.toDouble()
            val u = to[k].x.toDouble(); val v = to[k].y.toDouble()
            a[2 * k] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
            a[2 * k + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
        }
        // Gauss-Jordan with the largest pivot of each column.
        for (col in 0 until 8) {
            var best = col
            for (r in col + 1 until 8) if (abs(a[r][col]) > abs(a[best][col])) best = r
            if (abs(a[best][col]) < 1e-9) return null
            val t = a[col]; a[col] = a[best]; a[best] = t
            for (r in 0 until 8) {
                if (r == col) continue
                val f = a[r][col] / a[col][col]
                for (c in col until 9) a[r][c] -= f * a[col][c]
            }
        }
        val h = DoubleArray(9) { if (it < 8) a[it][8] / a[it][it] else 1.0 }
        var sign = 0
        for (p in from) {
            val w = h[6] * p.x + h[7] * p.y + h[8]
            val s = if (w > 0) 1 else -1
            if (abs(w) < 1e-9 || (sign != 0 && s != sign)) return null
            sign = s
        }
        if (sign < 0) for (i in h.indices) h[i] = -h[i]
        return h
    }

    /** What the camera shader is given: 4 × 3 directions each, and 4 × 9 raw-picture matrices (row-major). */
    class Rig {
        val d = FloatArray(12)
        val r = FloatArray(12)
        val u = FloatArray(12)
        val raw = FloatArray(36)
        /** True: the raw fisheye picture is placed, by [raw]. */
        var fisheye = false
        /** The added dots' bend, a grid of [PinWarp.FLOATS] a camera; null when there are none. */
        var bend: FloatArray? = null
    }

    /** The app's own placing. */
    fun builtIn(): Rig = Rig().also { out ->
        QuadRig.CAMS.forEachIndexed { i, c ->
            for (k in 0..2) { out.d[i * 3 + k] = c.d[k]; out.r[i * 3 + k] = c.r[k]; out.u[i * 3 + k] = c.u[k] }
        }
    }

    /** What the views use: the dots' placing when switched on, else null (the app's own). */
    fun activeRig(alignment: CameraAlignment): Rig? = if (alignment.on) rig(alignment) else null

    /** The placing by [alignment]'s dots (whether or not it is switched on). */
    fun rig(alignment: CameraAlignment): Rig {
        val out = builtIn()
        out.fisheye = alignment.picture == AlignPicture.FISHEYE
        for (i in 0 until CAMERAS) {
            placeCorners(out, i, alignment.quads[i])
            val warp = warp(out, i, alignment.pins[i]) ?: continue
            val grid = out.bend ?: FloatArray(CAMERAS * PinWarp.FLOATS).also { out.bend = it }
            warp.bake(grid, i * PinWarp.FLOATS)
        }
        return out
    }

    /** Camera [i] of [out] placed by its four corner dots. */
    private fun placeCorners(out: Rig, i: Int, quad: List<RoadPoint>) {
        val c = QuadRig.CAMS[i]
        val dots = quad.takeIf { usable(it) } ?: DEFAULTS[i]
        val cx = c.px.toDouble(); val cy = c.py.toDouble(); val cz = c.pz.toDouble()
        // Direction from the camera of a road point (x, y, 1), and back.
        val m = doubleArrayOf(1.0, 0.0, -cx, 0.0, 1.0, -cy, 0.0, 0.0, -cz)
        val mi = doubleArrayOf(1.0, 0.0, -cx / cz, 0.0, 1.0, -cy / cz, 0.0, 0.0, -1.0 / cz)
        if (out.fisheye) {
            // Road to raw pixel: at the starting dots, what the lens shows there.
            val pixels = startPixels(i)
            val f = homography(dots, pixels) ?: return
            val raw = mul(f, mi)
            for (k in 0 until 9) out.raw[i * 9 + k] = raw[k].toFloat()
        } else {
            // Road back to road: a dot shows what the app's own placing shows at its starting point.
            val g = homography(dots, DEFAULTS[i]) ?: return
            val n = mul(mul(m, g), mi)
            for ((src, dst) in listOf(c.d to out.d, c.r to out.r, c.u to out.u)) {
                // Nᵀ × vector.
                for (k in 0..2) dst[i * 3 + k] = (n[k] * src[0] + n[3 + k] * src[1] + n[6 + k] * src[2]).toFloat()
            }
        }
    }

    /** The pixels of camera [i]'s own picture its four corner dots hold. */
    private fun startPixels(i: Int): List<RoadPoint> {
        val c = QuadRig.CAMS[i]
        val pix = FloatArray(3)
        return DEFAULTS[i].map { p ->
            QuadRig.project(c, p.x, p.y, 0f, pix)
            RoadPoint(pix[0] - c.offX, pix[1] - c.offY)
        }
    }

    /**
     * The pixel of camera [i]'s 640×360 picture the corner dots' placing reads at the place
     * (x, y, z), before the added dots' bend, as the shader does it; false when that place is out
     * of the lens's sight.
     */
    private fun placedPixel(rig: Rig, i: Int, x: Float, y: Float, z: Float, out: FloatArray): Boolean {
        val c = QuadRig.CAMS[i]
        val vx = x - c.px; val vy = y - c.py; val vz = z - c.pz
        if (rig.fisheye) {
            // Stretched raw picture: road seen from above only, and only in front of the lens.
            val len = hypot(hypot(vx, vy), vz)
            if (vz >= 0f || (vx * rig.d[i * 3] + vy * rig.d[i * 3 + 1] + vz * rig.d[i * 3 + 2]) < cos(QuadRig.MAX_THETA) * len) return false
            val m = rig.raw
            val o = i * 9
            val w = m[o + 6] * vx + m[o + 7] * vy + m[o + 8] * vz
            if (w <= 1e-5f) return false
            out[0] = (m[o] * vx + m[o + 1] * vy + m[o + 2] * vz) / w
            out[1] = (m[o + 3] * vx + m[o + 4] * vy + m[o + 5] * vz) / w
        } else {
            val o = i * 3
            val a = vx * rig.r[o] + vy * rig.r[o + 1] + vz * rig.r[o + 2]
            val b = vx * rig.u[o] + vy * rig.u[o + 1] + vz * rig.u[o + 2]
            val zz = vx * rig.d[o] + vy * rig.d[o + 1] + vz * rig.d[o + 2]
            val th = atan2(hypot(a, b), zz)
            if (th > QuadRig.MAX_THETA) return false
            val ph = atan2(b, a)
            out[0] = c.cx + c.f * th * cos(ph); out[1] = c.cy - c.f * th * sin(ph)
        }
        return true
    }

    // ---- added dots (D175) ----

    /** Why the dots of a camera cannot all be held. */
    enum class DotProblem {
        /** The bend would fold the picture over itself. */
        FOLD,
        /** A dot's place is out of the camera's reach, or hidden from it by our car. */
        UNSEEN,
        /** Two dots hold nearly the same spot of the picture. */
        CLOSE,
        /** More than [PinWarp.MAX_PINS]. */
        FULL,
    }

    /**
     * True when camera [i] placed by [rig] can hold a dot at (x, y, z): its lens looks that way and
     * our car does not stand between; [at] gets the pixel its corner dots' placing reads there,
     * which may lie outside the picture: the bend brings it back in (D179).
     */
    private fun reaches(rig: Rig, i: Int, x: Float, y: Float, z: Float, at: FloatArray): Boolean =
        placedPixel(rig, i, x, y, z, at) && PinWarp.covers(at[0], at[1]) && !QuadRig.blocked(QuadRig.CAMS[i], x, y, z)

    /**
     * The bend of camera [i] (already placed by its corners in [rig]) that holds [pins]: at each
     * added dot's place its own pixel, and at the corner dots no change. Null when there is nothing
     * to bend. A dot that cannot be held stays saved and is left out.
     */
    private fun warp(rig: Rig, i: Int, pins: List<AlignPin>): PinWarp? {
        if (pins.isEmpty()) return null
        val corners = startPixels(i)
        val x = FloatArray(CORNERS + pins.size); val y = FloatArray(x.size)
        val sx = FloatArray(x.size); val sy = FloatArray(x.size)
        var n = 0
        for (p in corners) { x[n] = p.x; y[n] = p.y; n++ }
        val at = FloatArray(2)
        for (pin in pins) {
            if (!reaches(rig, i, pin.x, pin.y, pin.z, at)) continue
            if ((0 until n).any { hypot(x[it] - at[0], y[it] - at[1]) < 1f }) continue
            x[n] = at[0]; y[n] = at[1]; sx[n] = pin.u - at[0]; sy[n] = pin.v - at[1]; n++
        }
        if (n == CORNERS) return null
        return PinWarp.through(x.copyOf(n), y.copyOf(n), sx.copyOf(n), sy.copyOf(n))
    }

    /** What keeps camera [i]'s dots, as they now stand, from all being held; null when nothing does. */
    fun problem(alignment: CameraAlignment, i: Int): DotProblem? {
        val pins = alignment.pins[i]
        if (pins.isEmpty()) return null
        if (pins.size > PinWarp.MAX_PINS) return DotProblem.FULL
        val rig = builtIn().also { it.fisheye = alignment.picture == AlignPicture.FISHEYE }
        placeCorners(rig, i, alignment.quads[i])
        val taken = startPixels(i).toMutableList()
        val at = FloatArray(2)
        for (pin in pins) {
            if (!reaches(rig, i, pin.x, pin.y, pin.z, at)) return DotProblem.UNSEEN
            if (taken.any { hypot(it.x - at[0], it.y - at[1]) < PinWarp.APART }) return DotProblem.CLOSE
            taken += RoadPoint(at[0], at[1])
        }
        val grid = FloatArray(PinWarp.FLOATS)
        (warp(rig, i, pins) ?: return null).bake(grid, 0)
        val c = QuadRig.CAMS[i]
        return if (PinWarp.folds(grid, 0, c.cx, c.cy, QuadRig.MAX_RADIUS)) DotProblem.FOLD else null
    }

    /**
     * A new dot for camera [i] at the place (x, y, z): it holds the piece of picture the camera
     * shows there now, so adding it changes nothing. Null when the camera shows nothing there.
     */
    fun pinAt(alignment: CameraAlignment, i: Int, x: Float, y: Float, z: Float): AlignPin? {
        val rig = builtIn().also { it.fisheye = alignment.picture == AlignPicture.FISHEYE }
        placeCorners(rig, i, alignment.quads[i])
        val at = FloatArray(2)
        if (!reaches(rig, i, x, y, z, at)) return null
        val shift = FloatArray(2)
        warp(rig, i, alignment.pins[i])?.shift(at[0], at[1], shift)
        val u = at[0] + shift[0]
        val v = at[1] + shift[1]
        return if (shows(i, u, v)) AlignPin(x, y, z, u, v) else null
    }

    /**
     * The point of the 3D views' surface that camera [i], placed by [rig] (bend and all), paints
     * pixel (u, v) of its picture on: [lookup] the other way round. Null when that pixel lands
     * nowhere the camera can show it.
     */
    fun placeOf(rig: Rig, i: Int, u: Float, v: Float): Point3? {
        var x = u
        var y = v
        val grid = rig.bend
        if (grid != null) {
            // Where p + shift(p) is (u, v), by Newton's steps.
            val off = i * PinWarp.FLOATS
            val s = FloatArray(2); val sx = FloatArray(2); val sy = FloatArray(2)
            for (n in 0 until 20) {
                PinWarp.sample(grid, off, x, y, s)
                val ex = x + s[0] - u; val ey = y + s[1] - v
                if (hypot(ex, ey) < 0.01f) break
                PinWarp.sample(grid, off, x + 1f, y, sx)
                PinWarp.sample(grid, off, x, y + 1f, sy)
                val a = 1f + sx[0] - s[0]; val b = sy[0] - s[0]
                val c = sx[1] - s[1]; val d = 1f + sy[1] - s[1]
                val det = a * d - b * c
                if (det < 0.01f) return null
                x -= (d * ex - b * ey) / det
                y -= (a * ey - c * ex) / det
            }
        }
        val ray = ray(rig, i, x, y) ?: return null
        val cam = QuadRig.CAMS[i]
        val place = Bowl.hit(Point3(cam.px, cam.py, cam.pz), ray) ?: return null
        val back = FloatArray(2)
        if (!lookup(rig, i, place.x, place.y, place.z, back)) return null
        if (hypot(back[0] - cam.offX - u, back[1] - cam.offY - v) > 1f) return null
        return place.takeUnless { QuadRig.blocked(cam, it.x, it.y, it.z) }
    }

    /** The unit direction from camera [i] that its corner dots' placing reads pixel (x, y) along; null when none. */
    private fun ray(rig: Rig, i: Int, x: Float, y: Float): Point3? {
        val c = QuadRig.CAMS[i]
        // Rows of the matrix the direction is read with, and what it must give.
        val m: FloatArray
        val want: FloatArray
        if (rig.fisheye) {
            m = rig.raw.copyOfRange(i * 9, i * 9 + 9)
            want = floatArrayOf(x, y, 1f)
        } else {
            val th = hypot(x - c.cx, y - c.cy) / c.f
            if (th > QuadRig.MAX_THETA) return null
            val ph = atan2(c.cy - y, x - c.cx)
            val o = i * 3
            m = floatArrayOf(rig.r[o], rig.r[o + 1], rig.r[o + 2], rig.u[o], rig.u[o + 1], rig.u[o + 2], rig.d[o], rig.d[o + 1], rig.d[o + 2])
            want = floatArrayOf(sin(th) * cos(ph), sin(th) * sin(ph), cos(th))
        }
        // Cramer's rule.
        fun det(a: Float, b: Float, c: Float, d: Float, e: Float, f: Float, g: Float, h: Float, k: Float): Double =
            a.toDouble() * (e.toDouble() * k - f.toDouble() * h) - b.toDouble() * (d.toDouble() * k - f.toDouble() * g) +
                c.toDouble() * (d.toDouble() * h - e.toDouble() * g)
        val all = det(m[0], m[1], m[2], m[3], m[4], m[5], m[6], m[7], m[8])
        if (abs(all) < 1e-12) return null
        val vx = det(want[0], m[1], m[2], want[1], m[4], m[5], want[2], m[7], m[8]) / all
        val vy = det(m[0], want[0], m[2], m[3], want[1], m[5], m[6], want[2], m[8]) / all
        val vz = det(m[0], m[1], want[0], m[3], m[4], want[1], m[6], m[7], want[2]) / all
        return Point3(vx.toFloat(), vy.toFloat(), vz.toFloat()).unit()
    }

    /** True when pixel (u, v) of camera [i]'s 640×360 picture is picture: inside the lens's circle and the quarter. */
    private fun shows(i: Int, u: Float, v: Float): Boolean {
        val c = QuadRig.CAMS[i]
        return u >= 1f && u <= QuadRig.QUARTER_W - 2f && v >= 1f && v <= QuadRig.QUARTER_H - 2f &&
            hypot(u - c.cx, v - c.cy) <= QuadRig.MAX_RADIUS
    }

    private fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { i ->
        val r = i / 3; val c = i % 3
        a[r * 3] * b[c] + a[r * 3 + 1] * b[3 + c] + a[r * 3 + 2] * b[6 + c]
    }

    /**
     * The pixel (in the 1280×720 frame) camera [i] paints the point (x, y, z) with, as the shader
     * does it; false when it cannot. For tests and checks; the views do this on the GPU.
     */
    fun lookup(rig: Rig, i: Int, x: Float, y: Float, z: Float, out: FloatArray): Boolean {
        if (!placedPixel(rig, i, x, y, z, out)) return false
        var qx = out[0]
        var qy = out[1]
        rig.bend?.let { grid ->
            PinWarp.sample(grid, i * PinWarp.FLOATS, qx, qy, out)
            qx += out[0]
            qy += out[1]
        }
        val c = QuadRig.CAMS[i]
        out[0] = qx + c.offX; out[1] = qy + c.offY
        return shows(i, qx, qy)
    }

    // ---- saving ----

    /** A camera's four dots as text, "x,y x,y x,y x,y", to the tenth of a millimetre. */
    fun encode(quad: List<RoadPoint>): String = quad.joinToString(" ") { "${round4(it.x)},${round4(it.y)}" }

    /** The dots back from [encode]'s text; null when it is not four usable dots. */
    fun decode(text: String): List<RoadPoint>? {
        val quad = text.trim().split(' ').map { pair ->
            val x = pair.substringBefore(',').toFloatOrNull() ?: return null
            val y = pair.substringAfter(',', "").toFloatOrNull() ?: return null
            RoadPoint(x, y)
        }
        return quad.takeIf { usable(it) }
    }

    /** A camera's added dots as text, "x,y,z,u,v" each, to the tenth of a millimetre. */
    fun encodePins(pins: List<AlignPin>): String =
        pins.joinToString(" ") { "${round4(it.x)},${round4(it.y)},${round4(it.z)},${round4(it.u)},${round4(it.v)}" }

    /** The dots back from [encodePins]'s text; a piece that is not five numbers is skipped. */
    fun decodePins(text: String): List<AlignPin> = text.trim().split(' ').mapNotNull { dot ->
        val n = dot.split(',').mapNotNull { it.toFloatOrNull()?.takeIf(Float::isFinite) }
        if (n.size == 5) AlignPin(n[0], n[1], n[2], n[3], n[4]) else null
    }.take(PinWarp.MAX_PINS)

    private fun round4(v: Float) = Math.round(v * 10000f) / 10000f
}

/**
 * The editor's top view of the road: [x], [y] the road point in the middle of the picture,
 * [mpp] metres to a screen pixel. Front is up, right is right.
 */
data class TopView(val x: Float, val y: Float, val mpp: Float) {
    fun roadX(sx: Float, width: Float): Float = x + (sx - width / 2f) * mpp
    fun roadY(sy: Float, height: Float): Float = y - (sy - height / 2f) * mpp
    fun screenX(rx: Float, width: Float): Float = width / 2f + (rx - x) / mpp
    fun screenY(ry: Float, height: Float): Float = height / 2f - (ry - y) / mpp

    /** The view after zooming by [factor] with the road under screen point ([sx], [sy]) staying there. */
    fun zoomed(factor: Float, sx: Float, sy: Float, width: Float, height: Float): TopView {
        val next = (mpp / factor).coerceIn(MIN_MPP, MAX_MPP)
        val rx = roadX(sx, width); val ry = roadY(sy, height)
        return TopView(rx - (sx - width / 2f) * next, ry + (sy - height / 2f) * next, next)
    }

    /** The view after the finger dragged the road by ([dx], [dy]) screen pixels. */
    fun panned(dx: Float, dy: Float): TopView =
        copy(x = (x - dx * mpp).coerceIn(-ManualAlign.LIMIT_M, ManualAlign.LIMIT_M), y = (y + dy * mpp).coerceIn(-ManualAlign.LIMIT_M, ManualAlign.LIMIT_M))

    companion object {
        const val MIN_MPP = 0.001f
        const val MAX_MPP = 0.05f

        /** A view that shows [span] metres across the smaller side of a picture of this size, round the car. */
        fun fitting(width: Float, height: Float, span: Float = 17f): TopView =
            TopView(0f, 0f, (span / minOf(width, height).coerceAtLeast(1f)).coerceIn(MIN_MPP, MAX_MPP))
    }
}
