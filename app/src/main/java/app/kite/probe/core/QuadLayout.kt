package app.kite.probe.core

/**
 * Field report 1: the car unit's 360° system joins its four outside cameras
 * into one 2×2 picture and hands Android that as one camera. This finds the
 * layout of a picture from its brightness alone (no ML), so Kite can cut it
 * into separate views. Pure: tested in QuadLayoutTest.
 *
 * A seam is a straight line through the middle where the picture jumps in
 * brightness (two different cameras meet) or a thin dark or bright divider
 * line. It must run through both halves of the picture, and stand out
 * against the rest of the picture.
 *
 * Second test (field report 18 Dec 2026: the car unit's 2×2 picture was read
 * as "2 views side by side"): next to a seam the picture changes much more
 * from one side to the other than anywhere else, because the two sides come
 * from different cameras. A line where that change is at least [RATIO] times
 * the usual, in both halves, is a seam too.
 */
object QuadLayout {
    enum class Layout(val plain: String) {
        SINGLE("one view"),
        SIDE_BY_SIDE("2 views side by side"),
        TOP_BOTTOM("2 views, one above the other"),
        QUAD("4 views in one (2×2)"),
    }

    /** [seamX] and [seamY] are fractions of the width and height (0.5 = the middle). */
    data class Result(val layout: Layout, val seamX: Double?, val seamY: Double?, val reason: String)

    /** One tile as fractions of the picture: left, top, right, bottom. */
    data class Tile(val left: Double, val top: Double, val right: Double, val bottom: Double)

    private const val STEP = 24
    private const val DARK = 35
    private const val BRIGHT = 225
    private const val LINE_CONTRAST = 20
    private const val RATIO = 2.0

    /** [luma] holds [w]×[h] brightness values 0–255, row by row. */
    fun detect(luma: IntArray, w: Int, h: Int): Result {
        if (w < 24 || h < 24 || luma.size < w * h) return Result(Layout.SINGLE, null, null, "picture too small to judge")
        val v0 = bestSeam(luma, w, h, vertical = true)
        val h0 = bestSeam(luma, w, h, vertical = false)
        // The second test only completes a 2×2 picture whose other seam is clear: on its own it
        // could take a horizon through the middle of one ordinary picture for a seam.
        val v = v0 ?: if (h0 != null) changeSeam(luma, w, h, vertical = true) else null
        val hz = h0 ?: if (v0 != null) changeSeam(luma, w, h, vertical = false) else null
        val layout = when {
            v != null && hz != null -> Layout.QUAD
            v != null -> Layout.SIDE_BY_SIDE
            hz != null -> Layout.TOP_BOTTOM
            else -> Layout.SINGLE
        }
        val why = listOfNotNull(
            v?.let { "upright seam at ${pct(it.first)} (${it.second})" },
            hz?.let { "level seam at ${pct(it.first)} (${it.second})" },
        ).ifEmpty { listOf("no seam through the middle") }.joinToString(", ")
        return Result(layout, v?.first, hz?.first, why)
    }

    /** The tiles of a layout, left to right, top to bottom. */
    fun tiles(r: Result): List<Tile> {
        val x = r.seamX ?: 0.5
        val y = r.seamY ?: 0.5
        return when (r.layout) {
            Layout.SINGLE -> listOf(Tile(0.0, 0.0, 1.0, 1.0))
            Layout.SIDE_BY_SIDE -> listOf(Tile(0.0, 0.0, x, 1.0), Tile(x, 0.0, 1.0, 1.0))
            Layout.TOP_BOTTOM -> listOf(Tile(0.0, 0.0, 1.0, y), Tile(0.0, y, 1.0, 1.0))
            Layout.QUAD -> listOf(Tile(0.0, 0.0, x, y), Tile(x, 0.0, 1.0, y), Tile(0.0, y, x, 1.0), Tile(x, y, 1.0, 1.0))
        }
    }

    private fun pct(f: Double) = "${Math.round(f * 100)}%"

    /** (position as a fraction, why) or null. */
    private fun bestSeam(luma: IntArray, w: Int, h: Int, vertical: Boolean): Pair<Double, String>? {
        val n = if (vertical) w else h // positions across
        val len = if (vertical) h else w // length of a seam
        var best = -1.0
        var bestPos = -1
        for (pos in (n * 0.42).toInt()..(n * 0.58).toInt()) {
            val s = minOf(score(luma, w, vertical, pos, 0, len / 2), score(luma, w, vertical, pos, len / 2, len))
            if (s > best) { best = s; bestPos = pos }
        }
        // How "seam-like" an ordinary line of this picture is.
        val others = ((n * 0.1).toInt()..(n * 0.9).toInt()).filter { kotlin.math.abs(it - bestPos) > 3 }
            .map { score(luma, w, vertical, it, 0, len) }.sorted()
        val baseline = if (others.isEmpty()) 0.0 else others[others.size / 2]
        return if (best >= 0.5 && best >= baseline + 0.3) (bestPos.toDouble() / n) to "${pct(best)} of ${if (vertical) "rows" else "columns"}" else null
    }

    /**
     * The second test: mean change across each line (pixel 1 before against pixel 1 after),
     * in each half of its length. Returns the middle line that stands out by [RATIO] in both halves.
     */
    private fun changeSeam(luma: IntArray, w: Int, h: Int, vertical: Boolean): Pair<Double, String>? {
        val n = if (vertical) w else h
        val len = if (vertical) h else w
        fun change(pos: Int, from: Int, to: Int): Double {
            var sum = 0L
            for (i in from until to) {
                val a = if (vertical) luma[i * w + pos - 1] else luma[(pos - 1) * w + i]
                val b = if (vertical) luma[i * w + pos + 1] else luma[(pos + 1) * w + i]
                sum += kotlin.math.abs(a - b)
            }
            return sum.toDouble() / (to - from)
        }
        val lines = ((n * 0.1).toInt()..(n * 0.9).toInt()).filter { it in 1 until n - 1 }
        if (lines.isEmpty()) return null
        val usual = lines.map { change(it, 0, len) }.sorted()[lines.size / 2].coerceAtLeast(1.0)
        var bestPos = -1
        var best = 0.0
        for (pos in (n * 0.42).toInt()..(n * 0.58).toInt()) {
            if (pos < 1 || pos > n - 2) continue
            val s = minOf(change(pos, 0, len / 2), change(pos, len / 2, len)) / usual
            if (s > best) { best = s; bestPos = pos }
        }
        return if (bestPos > 0 && best >= RATIO) (bestPos.toDouble() / n) to "${"%.1f".format(java.util.Locale.ROOT, best)}× the usual change" else null
    }

    /** Share of the lines in [from, to) along the seam at [pos] that show a step or a thin divider. */
    private fun score(luma: IntArray, w: Int, vertical: Boolean, pos: Int, from: Int, to: Int): Double {
        val n = if (vertical) w else luma.size / w
        if (pos < 3 || pos > n - 4 || to <= from) return 0.0
        var hits = 0
        for (i in from until to) {
            fun at(p: Int) = if (vertical) luma[i * w + p] else luma[p * w + i]
            val c = at(pos)
            val a = at(pos - 3)
            val b = at(pos + 3)
            val step = kotlin.math.abs(at(pos + 2) - at(pos - 2)) >= STEP
            val dark = c <= DARK && a - c >= LINE_CONTRAST && b - c >= LINE_CONTRAST
            val bright = c >= BRIGHT && c - a >= LINE_CONTRAST && c - b >= LINE_CONTRAST
            if (step || dark || bright) hits++
        }
        return hits.toDouble() / (to - from)
    }
}
