package app.kite.probe.domain.usecase

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The car's movement read from a 360° camera video alone (D86): no OBD, no GPS.
 *
 * The video is the 2×2 picture the car's 360° camera makes (D75): top-left front, top-right
 * rear, bottom-left left side, bottom-right right side, each a fisheye view. Give it each frame
 * as 640×360 grey pixels ([W] × [H]), in order, with its time.
 *
 * How: for four strips (front, rear, left, right) it takes the column brightness profile,
 * removes the slow changes, and finds how far it slid since the last frame (normalised
 * cross-correlation, with a sub-pixel peak). A turn slides every view the same way; driving
 * slides the left view back and the right view forward. So:
 *  - turn = the mean slide of the front and rear views (content moving left = turning right),
 *  - travel = half the difference of the right and left slides once the turn is taken out
 *    (forward is positive, reversing negative).
 *
 * The scales ([PX_PER_DEG], [M_PER_PX]) are first guesses for a fisheye of about 190° and a
 * side camera about 1 m up, checked on the first real footage (a 90° right turn read as about
 * 90°). Speeds are rough: about right for a slow town drive, not a speedometer.
 *
 * All buffers are made once; [push] allocates nothing (rule 7).
 */
class FootageMotion {
    /** Strip profiles of the last frame and this one: [STRIPS] strips × [PARTS] parts each. */
    private val prev = Array(STRIPS * PARTS) { FloatArray(partLen(it / PARTS)) }
    private val cur = Array(STRIPS * PARTS) { FloatArray(partLen(it / PARTS)) }
    private val raw = FloatArray(MAX_PART_LEN)
    private val scores = FloatArray(2 * SEARCH + 1)
    private val partShift = FloatArray(PARTS)
    private val stripShift = FloatArray(STRIPS)
    private val stripOk = BooleanArray(STRIPS)
    private var hasPrev = false
    private var lastT = 0.0

    /** Smoothed turn rate, degrees a second, + to the right. */
    var yawDps = 0f; private set
    /** Smoothed speed, metres a second, − when reversing. */
    var speedMps = 0f; private set
    /** Heading change since the first frame, degrees (+ right), not wrapped. */
    var headingDeg = 0f; private set
    /** Position since the first frame, metres: x to the start's right, y ahead of the start. */
    var x = 0f; private set
    var y = 0f; private set
    /** Share of the four strips that could be read on the last frame, 0..1. */
    var confidence = 0f; private set

    fun reset() {
        hasPrev = false
        yawDps = 0f; speedMps = 0f; headingDeg = 0f; x = 0f; y = 0f; confidence = 0f
    }

    /**
     * One frame: [gray] holds [W] × [H] bytes (0..255 as unsigned), row by row, at [tSec].
     * Returns false for the first frame (nothing to compare yet) or a frame out of order.
     */
    fun push(gray: ByteArray, tSec: Double): Boolean {
        require(gray.size >= W * H) { "need $W×$H grey pixels" }
        for (s in 0 until STRIPS) profiles(gray, s)
        if (!hasPrev || tSec <= lastT) {
            swap()
            hasPrev = true
            lastT = tSec
            return false
        }
        val dt = (tSec - lastT).toFloat().coerceAtMost(MAX_DT)
        lastT = tSec
        var ok = 0
        for (s in 0 until STRIPS) {
            var n = 0
            for (p in 0 until PARTS) {
                val i = s * PARTS + p
                val sh = shift(prev[i], cur[i])
                if (!sh.isNaN()) partShift[n++] = sh
            }
            stripOk[s] = n > 0
            if (n > 0) { stripShift[s] = median(partShift, n); ok++ }
        }
        swap()
        confidence = ok / STRIPS.toFloat()

        val rot = when {
            stripOk[FRONT] && stripOk[REAR] -> (stripShift[FRONT] + stripShift[REAR]) / 2f
            stripOk[FRONT] -> stripShift[FRONT]
            stripOk[REAR] -> stripShift[REAR]
            else -> Float.NaN
        }
        val yaw = if (rot.isNaN()) yawDps * HOLD else -rot / PX_PER_DEG / dt
        val v = if (!rot.isNaN() && stripOk[LEFT] && stripOk[RIGHT]) {
            ((stripShift[RIGHT] - rot) - (stripShift[LEFT] - rot)) / 2f * M_PER_PX / dt
        } else {
            speedMps * HOLD
        }
        yawDps += (yaw - yawDps) * SMOOTH
        speedMps += (v - speedMps) * SMOOTH
        headingDeg += yawDps * dt
        val hr = headingDeg * DEG
        x += speedMps * dt * sin(hr)
        y += speedMps * dt * cos(hr)
        return true
    }

    private fun swap() {
        for (i in cur.indices) {
            val t = prev[i]; prev[i] = cur[i]; cur[i] = t
        }
    }

    /** Column profiles of strip [s]'s parts, each minus its 15-px running mean. */
    private fun profiles(gray: ByteArray, s: Int) {
        val x0 = BOXES[s * 4]; val x1 = BOXES[s * 4 + 1]; val y0 = BOXES[s * 4 + 2]; val y1 = BOXES[s * 4 + 3]
        val partW = (x1 - x0) / PARTS
        val rows = (y1 - y0).toFloat()
        val len = partLen(s)
        for (p in 0 until PARTS) {
            val out = cur[s * PARTS + p]
            val start = x0 + p * partW
            for (c in 0 until len) {
                val col = start + c
                var sum = 0
                var o = y0 * W + col
                for (r in y0 until y1) { sum += gray[o].toInt() and 0xFF; o += W }
                raw[c] = sum / rows
            }
            // Same as numpy convolve(p, ones(15)/15, 'same'): a running mean with zeros past the ends.
            for (c in 0 until len) {
                var m = 0f
                val a = maxOf(0, c - HALF_BOX); val b = minOf(len - 1, c + HALF_BOX)
                for (k in a..b) m += raw[k]
                out[c] = raw[c] - m / BOX
            }
        }
    }

    /** How far [b] slid against [a], pixels (+ = content moved right), or NaN when unsure. */
    private fun shift(a: FloatArray, b: FloatArray): Float {
        val n = a.size
        var aa = 0f
        for (k in SEARCH until n - SEARCH) aa += a[k] * a[k]
        for (si in 0..2 * SEARCH) {
            val s = si - SEARCH
            var ab = 0f; var bb = 0f
            for (k in SEARCH until n - SEARCH) {
                val y = b[k + s]
                ab += a[k] * y; bb += y * y
            }
            scores[si] = ab / (sqrt(aa * bb) + 1e-6f)
        }
        var best = 0
        for (i in 1 until scores.size) if (scores[i] > scores[best]) best = i
        var d = 0f
        if (best > 0 && best < 2 * SEARCH) {
            val l = scores[best - 1]; val c = scores[best]; val r = scores[best + 1]
            d = (l - r) / (2f * (l - 2f * c + r) - 1e-9f)
        }
        val sh = best - SEARCH + d
        return if (scores[best] > MIN_SCORE && abs(sh) < SEARCH - 1) sh else Float.NaN
    }

    private fun median(v: FloatArray, n: Int): Float {
        // n is at most PARTS (3): a tiny insertion sort.
        for (i in 1 until n) {
            val t = v[i]; var j = i - 1
            while (j >= 0 && v[j] > t) { v[j + 1] = v[j]; j-- }
            v[j + 1] = t
        }
        return if (n % 2 == 1) v[n / 2] else (v[n / 2 - 1] + v[n / 2]) / 2f
    }

    companion object {
        const val W = 640
        const val H = 360
        const val FRONT = 0
        const val REAR = 1
        const val LEFT = 2
        const val RIGHT = 3
        private const val STRIPS = 4
        private const val PARTS = 3

        /** Strips in the 640×360 picture: x0, x1, y0, y1 for front, rear, left, right. */
        private val BOXES = intArrayOf(
            40, 250, 40, 80,
            380, 580, 35, 80,
            30, 240, 240, 300,
            380, 590, 240, 300,
        )
        /** Each part is a third of its strip plus 30 px of overlap. */
        private fun partLen(strip: Int) = (BOXES[strip * 4 + 1] - BOXES[strip * 4]) / PARTS + OVERLAP
        private const val OVERLAP = 30
        private const val MAX_PART_LEN = 250 / PARTS + OVERLAP
        private const val SEARCH = 24
        private const val BOX = 15f
        private const val HALF_BOX = 7
        private const val MIN_SCORE = 0.6f
        /** Equidistant fisheye: about 190° across a 320-px view. */
        const val PX_PER_DEG = 320f / 190f
        /** Metres of travel per pixel of side-view ground slide (camera ~1 m up, ground ~2 m out). */
        const val M_PER_PX = 0.021f
        private const val SMOOTH = 0.25f
        /** A frame that cannot be read keeps 90 % of the last value. */
        private const val HOLD = 0.9f
        /** Gaps longer than this (a dropped stretch) count as this long. */
        private const val MAX_DT = 0.2f
        private const val DEG = (PI / 180.0).toFloat()

        /** Plain words for the car's movement now: "Driving forward, turning right". */
        fun describe(speedKmh: Float, yawDps: Float): String {
            val side = when {
                yawDps > TURN_DPS -> "right"
                yawDps < -TURN_DPS -> "left"
                else -> null
            }
            val move = when {
                speedKmh > MOVING_KMH -> "Driving forward"
                speedKmh < -MOVING_KMH -> "Reversing"
                else -> return if (side != null) "Turning $side" else "Standing still"
            }
            return if (side != null) "$move, turning $side" else move
        }

        const val MOVING_KMH = 0.4f
        const val TURN_DPS = 4f
    }
}

/**
 * The movement of a whole video, one row per frame, for playback in step with the video.
 * Grows by doubling (only while reading); [at] allocates nothing. One thread reads the video
 * while the screen reads the track, so every call takes the track's lock.
 */
class FootageTrack {
    @Volatile var size = 0; private set
    private var t = FloatArray(1024)
    private var x = FloatArray(1024)
    private var y = FloatArray(1024)
    private var h = FloatArray(1024)
    private var v = FloatArray(1024)
    private var yaw = FloatArray(1024)
    private var conf = FloatArray(1024)

    /** Seconds of video read so far. */
    val endSec: Float @Synchronized get() = if (size == 0) 0f else t[size - 1]

    @Synchronized fun add(m: FootageMotion, tSec: Float) {
        if (size == t.size) grow()
        t[size] = tSec; x[size] = m.x; y[size] = m.y; h[size] = m.headingDeg
        v[size] = m.speedMps; yaw[size] = m.yawDps; conf[size] = m.confidence
        size++
    }

    private fun grow() {
        val n = t.size * 2
        t = t.copyOf(n); x = x.copyOf(n); y = y.copyOf(n); h = h.copyOf(n)
        v = v.copyOf(n); yaw = yaw.copyOf(n); conf = conf.copyOf(n)
    }

    @Synchronized fun timeAt(i: Int) = t[i]
    @Synchronized fun xAt(i: Int) = x[i]
    @Synchronized fun yAt(i: Int) = y[i]
    @Synchronized fun headingAt(i: Int) = h[i]
    @Synchronized fun speedAt(i: Int) = v[i]
    @Synchronized fun yawAt(i: Int) = yaw[i]
    @Synchronized fun confidenceAt(i: Int) = conf[i]

    /** The last row at or before [sec] (0 when before the first), or -1 when empty. */
    /**
     * True when the movement at [sec] has been read. While a video is still being read, a time
     * past the last row is not known: the view must wait for it, never show the last row's
     * movement there (that showed "Reversing" for a forward drive, D95).
     */
    @Synchronized fun covers(sec: Float): Boolean = size > 0 && sec <= t[size - 1] + COVER_SLACK_S

    /** Seconds of video read so far (time of the last row), or 0. */
    @Synchronized fun readToSec(): Float = if (size > 0) t[size - 1] else 0f

    @Synchronized fun indexAt(sec: Float): Int {
        if (size == 0) return -1
        var lo = 0; var hi = size - 1
        if (sec <= t[0]) return 0
        if (sec >= t[hi]) return hi
        while (lo < hi) {
            val mid = (lo + hi + 1) ushr 1
            if (t[mid] <= sec) lo = mid else hi = mid - 1
        }
        return lo
    }

    /**
     * The pose at [sec], between rows: [out] gets x, y (metres), heading (degrees),
     * speed (km/h), turn (°/s), confidence. False when the track is empty.
     */
    @Synchronized fun at(sec: Float, out: FloatArray): Boolean {
        val i = indexAt(sec)
        if (i < 0) return false
        val j = minOf(i + 1, size - 1)
        val span = t[j] - t[i]
        val f = if (span > 0f) ((sec - t[i]) / span).coerceIn(0f, 1f) else 0f
        out[0] = x[i] + (x[j] - x[i]) * f
        out[1] = y[i] + (y[j] - y[i]) * f
        out[2] = h[i] + (h[j] - h[i]) * f
        out[3] = (v[i] + (v[j] - v[i]) * f) * 3.6f
        out[4] = yaw[i] + (yaw[j] - yaw[i]) * f
        out[5] = conf[i]
        return true
    }

    /** Distance driven (both ways), metres. */
    @Synchronized fun distanceM(): Float {
        var d = 0f
        for (i in 1 until size) {
            val dx = x[i] - x[i - 1]; val dy = y[i] - y[i - 1]
            d += sqrt(dx * dx + dy * dy)
        }
        return d
    }

    /** Fastest forward and reverse speed, km/h (reverse as a positive number). */
    @Synchronized fun topSpeedsKmh(): Pair<Float, Float> {
        var f = 0f; var r = 0f
        for (i in 0 until size) {
            f = maxOf(f, v[i] * 3.6f); r = maxOf(r, -v[i] * 3.6f)
        }
        return f to r
    }

    /**
     * The spans the car stood, drove forward or reversed. Spans shorter than [minSec] join
     * the span before them (the first one joins the next), so a short wobble is not a phase.
     */
    @Synchronized fun phases(minSec: Float = 1f): List<Phase> {
        if (size == 0) return emptyList()
        // Runs of one kind, as first and last row.
        val kinds = ArrayList<PhaseKind>(); val from = ArrayList<Int>(); val to = ArrayList<Int>()
        for (i in 0 until size) {
            val k = kindOf(v[i] * 3.6f)
            if (kinds.isEmpty() || kinds.last() != k) { kinds += k; from += i; to += i } else to[to.size - 1] = i
        }
        // Fold short runs into a neighbour, then join neighbours of one kind.
        var i = 0
        while (i < kinds.size && kinds.size > 1) {
            val short = t[to[i]] - t[from[i]] < minSec
            if (!short) { i++; continue }
            if (i == 0) { from[1] = from[0] } else { to[i - 1] = to[i] }
            kinds.removeAt(i); from.removeAt(i); to.removeAt(i)
            if (i > 0 && i < kinds.size && kinds[i] == kinds[i - 1]) {
                to[i - 1] = to[i]; kinds.removeAt(i); from.removeAt(i); to.removeAt(i)
            }
        }
        return kinds.indices.map { k ->
            Phase(kinds[k], t[from[k]], t[to[k]], h[to[k]] - h[maxOf(0, from[k] - 1)])
        }
    }

    private fun kindOf(kmh: Float) = when {
        kmh > FootageMotion.MOVING_KMH -> PhaseKind.FORWARD
        kmh < -FootageMotion.MOVING_KMH -> PhaseKind.REVERSE
        else -> PhaseKind.STILL
    }

    enum class PhaseKind(val label: String) { STILL("Standing still"), FORWARD("Driving forward"), REVERSE("Reversing") }

    data class Phase(val kind: PhaseKind, val startSec: Float, val endSec: Float, val turnDeg: Float) {
        /** "0:10–0:19 Driving forward, turned 90° right". */
        fun text(): String {
            val turn = when {
                turnDeg > 10f -> ", turned ${Math.round(turnDeg)}° right"
                turnDeg < -10f -> ", turned ${Math.round(-turnDeg)}° left"
                else -> ""
            }
            return "${clock(startSec)}–${clock(endSec)} ${kind.label}$turn"
        }
    }

    companion object {
        /** Seconds past the last row still counted as read (rows come a frame or two apart). */
        const val COVER_SLACK_S = 0.25f

        /**
         * Puts a track pose ([x] to the start's right, [y] ahead of it, turned [h] degrees) on
         * a map, starting at ([sx], [sy]) and facing [sh] (degrees from north, clockwise).
         * [out] gets map x (east), map y (north) and heading 0..360.
         */
        fun onMap(x: Float, y: Float, h: Float, sx: Float, sy: Float, sh: Float, out: FloatArray) {
            val r = sh * (PI / 180.0).toFloat()
            val c = cos(r); val s = sin(r)
            out[0] = sx + x * c + y * s
            out[1] = sy - x * s + y * c
            out[2] = ((sh + h) % 360f + 360f) % 360f
        }

        fun clock(sec: Float): String {
            val s = sec.toInt().coerceAtLeast(0)
            return "%d:%02d".format(s / 60, s % 60)
        }
    }
}
