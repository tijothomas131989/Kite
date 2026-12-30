package app.kite.probe.domain

import app.kite.probe.domain.usecase.WorldGrid
import app.kite.probe.domain.usecase.WorldWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldWindowTest {
    private fun world(): WorldGrid {
        val g = WorldGrid()
        // Road from x -5..5, y -5..5; a 0.3 m square post 1.5 m tall at (2.05, -3.05), whose
        // middle cell's top came out at 4 m (a depth slip); a lone 1 m "thing" at (-2.05, 1.05).
        for (i in -50 until 50) for (j in -50 until 50) g.addPoint(i * 0.1f + 0.05f, j * 0.1f + 0.05f, 0f, 100, 110, 120, 1f)
        for (a in -1..1) for (b in -1..1) repeat(40) { g.addPoint(2.05f + a * 0.1f, -3.05f + b * 0.1f, if (a == 0 && b == 0) 4f else 1.5f, 200, 0, 0, 1f) }
        repeat(40) { g.addPoint(-2.05f, 1.05f, 1f, 0, 200, 0, 1f) }
        g.finish()
        return g
    }

    @Test fun thingsWindowIsCleaned() {
        val g = world()
        val n = 128; val res = 0.1f; val x0 = -6.4f; val y0 = -6.4f
        val out = ByteArray(n * n * 4)
        WorldWindow.things(g, x0, y0, n, res, out, ShortArray(n * n))
        val i = ((2.05f - x0) / res).toInt(); val j = ((-3.05f - y0) / res).toInt()
        val k = (j * n + i) * 4
        val v = out[k].toInt() and 0xFF
        assertTrue("post height texel $v", v > 0)
        assertEquals("the post's middle has the post's height, not the slip's", 1.5f, (v - 1) / 254f * WorldWindow.MAX_H, 0.05f)
        assertTrue("post is red", (out[k + 1].toInt() and 0xFF) > 180 && (out[k + 2].toInt() and 0xFF) < 20)
        assertEquals("only the post stands; the lone cell is dropped", 9, (0 until n * n).count { out[it * 4].toInt() != 0 })
    }

    @Test fun coarseWindowTakesTheTallestCell() {
        val g = world()
        val n = 64; val res = 0.2f; val x0 = -6.4f; val y0 = -6.4f
        val out = ByteArray(n * n * 4)
        WorldWindow.things(g, x0, y0, n, res, out, ShortArray(n * n))
        // The 3 × 3 post covers 2 × 2 coarse texels, each with standing neighbours.
        assertEquals(4, (0 until n * n).count { out[it * 4].toInt() != 0 })
    }

    @Test fun groundColourAndUnseenCells() {
        val g = world()
        val n = 128; val res = 0.1f; val x0 = -6.4f; val y0 = -6.4f
        val out = ByteArray(n * n * 4)
        WorldWindow.ground(g, x0, y0, n, res, out)
        val k = ((64 + 10) * n + 64) * 4 // (0.05, 1.05): road
        assertEquals(110, out[k + 1].toInt() and 0xFF)
        assertTrue((out[k + 3].toInt() and 0xFF) > 0)
        assertEquals("outside the road nothing was seen", 0, out[(2 * n + 2) * 4 + 3].toInt())
    }
}
