package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.AlignPicture
import app.kite.probe.domain.model.AlignPin
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** A pixel of one camera's 640×360 picture. */
data class PicturePoint(val u: Float, val v: Float)

/**
 * The edge of a camera's picture as it can be shown on the 3D views' surface ([edge], a closed
 * line), and eight handles on it: the corners and the middles of its four sides, clockwise from the
 * picture's top left. They are pixels of the camera's own picture, so the line follows the picture
 * wherever the dots place it, and a handle once moved is a dot like any other, holding its pixel.
 */
class CameraOutline(val edge: List<PicturePoint>, val handles: List<PicturePoint>) {
    /** The handle whose pixel [pin] holds; -1 for a dot added inside the picture. */
    fun handleOf(pin: AlignPin): Int = handles.indexOfFirst { abs(it.u - pin.u) < 0.01f && abs(it.v - pin.v) < 0.01f }

    /** Where among [pins] the dot of handle [h] is; -1 while the handle has not been moved. */
    fun pinOf(pins: List<AlignPin>, h: Int): Int = pins.indexOfFirst { handleOf(it) == h }
}

/**
 * The outline of each camera's picture (D180), found once with the app's own placing: the pixels
 * its lens shows well, that miss our own car, and that land on the surface no higher than
 * [TOP_M] (above it the 3D views go into the sky).
 */
object Outlines {
    const val HANDLES = 8
    /** As high up the surface as the outline goes, m. */
    const val TOP_M = 2.2f
    /** Pixels of the picture between the outline's columns. */
    private const val COLUMN = 8
    /** A column shorter than this is not part of the outline, pixels. */
    private const val MIN_SPAN = 40
    /** How far inside the lens's circle and the picture's sides the outline runs, pixels. */
    private const val INSIDE = 6

    private val found = HashMap<Int, CameraOutline>()

    @Synchronized
    fun of(camera: Int, picture: AlignPicture): CameraOutline =
        found.getOrPut(camera * 2 + picture.ordinal) { find(camera, picture) }

    private fun find(camera: Int, picture: AlignPicture): CameraOutline {
        val cam = QuadRig.CAMS[camera]
        val rig = ManualAlign.rig(ManualAlign.initial().copy(picture = picture))
        fun good(u: Int, v: Int): Boolean {
            if (hypot(u - cam.cx, v - cam.cy) > QuadRig.MAX_RADIUS - INSIDE) return false
            if (v > QuadRig.ownCarTop(camera, u.toFloat()) - INSIDE) return false
            val place = ManualAlign.placeOf(rig, camera, u.toFloat(), v.toFloat()) ?: return false
            return place.z <= TOP_M
        }
        val width = QuadRig.QUARTER_W.toInt()
        val height = QuadRig.QUARTER_H.toInt()
        val columns = (width - 2 * INSIDE) / COLUMN + 1
        val top = IntArray(columns) { -1 }
        val bottom = IntArray(columns) { -1 }
        for (k in 0 until columns) {
            val u = INSIDE + k * COLUMN
            var v = INSIDE
            while (v <= height - INSIDE && !good(u, v)) v += 2
            if (v > height - INSIDE) continue
            top[k] = v
            var w = height - INSIDE
            while (w > v && !good(u, w)) w -= 2
            bottom[k] = w
        }
        // The widest run of columns tall enough.
        var first = 0
        var last = -1
        var from = 0
        for (k in 0..columns) {
            if (k < columns && top[k] >= 0 && bottom[k] - top[k] >= MIN_SPAN) continue
            if (k - from > last - first + 1) { first = from; last = k - 1 }
            from = k + 1
        }
        check(last - first >= 4) { "camera $camera shows too little for an outline" }
        fun upper(k: Int) = PicturePoint((INSIDE + k * COLUMN).toFloat(), top[k].toFloat())
        fun lower(k: Int) = PicturePoint((INSIDE + k * COLUMN).toFloat(), bottom[k].toFloat())
        /** Points down (or up) the side column [k], ends left out, its middle one of them. */
        fun side(k: Int): List<PicturePoint> {
            val u = (INSIDE + k * COLUMN).toFloat()
            val span = bottom[k] - top[k]
            return (1..5).map { PicturePoint(u, top[k] + span * it / 6f) }
        }
        val right = side(last)
        val left = side(first)
        val edge = (first..last).map(::upper) + right + (last downTo first).map(::lower) + left.asReversed()
        val w = last - first
        val a = first + (w * 0.18f).roundToInt()
        val m = first + w / 2
        val b = last - (w * 0.18f).roundToInt()
        val handles = listOf(upper(a), upper(m), upper(b), right[2], lower(b), lower(m), lower(a), left[2])
        return CameraOutline(edge, handles)
    }
}
