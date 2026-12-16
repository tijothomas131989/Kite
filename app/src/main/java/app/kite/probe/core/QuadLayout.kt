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

    /** [luma] holds [w]×[h] brightness values 0–255, row by row. */
    fun detect(luma: IntArray, w: Int, h: Int): Result {
        if (w < 24 || h < 24 || luma.size < w * h) return Result(Layout.SINGLE, null, null, "picture too small to judge")
        val v = bestSeam(luma, w, h, vertical = true)
        val hz = bestSeam(luma, w, h, vertical = false)
        val layout = when {
            v != null && hz != null -> Layout.QUAD
            v != null -> Layout.SIDE_BY_SIDE
            hz != null -> Layout.TOP_BOTTOM
            else -> Layout.SINGLE
        }
        val why = listOfNotNull(
            v?.let { "upright seam at ${pct(it.first)} (${pct(it.second)} of rows)" },
            hz?.let { "level seam at ${pct(it.first)} (${pct(it.second)} of columns)" },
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

    /** (position as a fraction, share of lines that cross it) or null. */
    private fun bestSeam(luma: IntArray, w: Int, h: Int, vertical: Boolean): Pair<Double, Double>? {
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
        return if (best >= 0.5 && best >= baseline + 0.3) (bestPos.toDouble() / n) to best else null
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
