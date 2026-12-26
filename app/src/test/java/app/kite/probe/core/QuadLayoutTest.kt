package app.kite.probe.core

import app.kite.probe.core.QuadLayout.Layout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class QuadLayoutTest {
    private val w = 160
    private val h = 120

    /** A smooth, slightly noisy picture with the brightness [base] gives for each pixel. */
    private fun picture(seed: Long, base: (Int, Int) -> Int): IntArray {
        val rnd = Random(seed)
        return IntArray(w * h) { i ->
            val x = i % w
            val y = i / w
            (base(x, y) + (x + y) / 20 + rnd.nextInt(9) - 4).coerceIn(0, 255)
        }
    }

    @Test fun fourCamerasInOnePicture() {
        val levels = intArrayOf(60, 130, 190, 95)
        val img = picture(1) { x, y -> levels[(if (x < w / 2) 0 else 1) + (if (y < h / 2) 0 else 2)] }
        val r = QuadLayout.detect(img, w, h)
        assertEquals(r.reason, Layout.QUAD, r.layout)
        assertEquals(0.5, r.seamX!!, 0.03)
        assertEquals(0.5, r.seamY!!, 0.03)
        assertEquals(4, QuadLayout.tiles(r).size)
    }

    @Test fun fourViewsWithDarkDividersAndTheSameBrightness() {
        val img = picture(2) { x, y -> if (x in w / 2 - 1..w / 2 || y in h / 2 - 1..h / 2) 5 else 120 }
        assertEquals(Layout.QUAD, QuadLayout.detect(img, w, h).layout)
    }

    /**
     * Like the car unit's picture of 18 Dec 2026: the views above and below the middle have the same
     * brightness, so the level seam shows few clear steps; only the change across it gives it away.
     */
    @Test fun fourViewsWhereTheLevelSeamHasNoClearSteps() {
        val img = picture(5) { x, y ->
            val right = if (x < w / 2) 0 else 70
            val wave = if (y < h / 2) 15 * kotlin.math.sin(x / 7.0) else 15 * kotlin.math.sin(y / 5.0 + 1)
            (100 + right + wave).toInt()
        }
        val r = QuadLayout.detect(img, w, h)
        assertEquals(r.reason, Layout.QUAD, r.layout)
        assertEquals(0.5, r.seamY!!, 0.03)
        assertTrue(r.reason, r.reason.contains("usual change"))
    }

    @Test fun oneOrdinaryPicture() {
        // A road scene stand-in: sky, road, and a few objects with edges, none along the whole middle.
        val img = picture(3) { x, y ->
            when {
                y < h / 3 -> 200
                x in 20..40 && y in 30..70 -> 40
                x in 100..115 && y in 50..100 -> 90
                else -> 110
            }
        }
        val r = QuadLayout.detect(img, w, h)
        assertEquals(r.reason, Layout.SINGLE, r.layout)
        assertEquals(1, QuadLayout.tiles(r).size)
    }

    @Test fun aHorizonThroughTheMiddleIsNotASeam() {
        val img = picture(6) { _, y -> if (y < h / 2) 210 else 90 }
        val r = QuadLayout.detect(img, w, h)
        assertTrue(r.reason, r.layout == Layout.SINGLE || r.layout == Layout.TOP_BOTTOM)
        assertTrue(r.reason, r.layout != Layout.QUAD)
    }

    @Test fun twoViewsSideBySide() {
        val img = picture(4) { x, _ -> if (x < w / 2) 70 else 160 }
        val r = QuadLayout.detect(img, w, h)
        assertEquals(r.reason, Layout.SIDE_BY_SIDE, r.layout)
        val t = QuadLayout.tiles(r)
        assertTrue(t[0].right in 0.45..0.55 && t[1].left == t[0].right)
    }

    @Test fun tooSmall() {
        assertEquals(Layout.SINGLE, QuadLayout.detect(IntArray(100), 10, 10).layout)
    }
}
