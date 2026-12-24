package app.kite.probe.domain

import app.kite.probe.domain.usecase.WorldGrid
import app.kite.probe.domain.usecase.WorldWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorldWindowTest {
    private fun world(): WorldGrid {
        val g = WorldGrid()
        // Road from x -5..5, y -5..5; a 1.5 m tall post at (2.05, -3.05).
        for (i in -50 until 50) for (j in -50 until 50) g.addPoint(i * 0.1f + 0.05f, j * 0.1f + 0.05f, 0f, 100, 110, 120, 1f)
        repeat(40) { g.addPoint(2.05f, -3.05f, 1.5f, 200, 0, 0, 1f) }
        g.finish()
        return g
    }

    @Test fun postShowsInTheHeightWindow() {
        val g = world()
        val n = 64; val res = 0.2f; val x0 = -6.4f; val y0 = -6.4f
        val out = ByteArray(n * n)
        WorldWindow.heights(g, x0, y0, n, res, out)
        val i = ((2.05f - x0) / res).toInt(); val j = ((-3.05f - y0) / res).toInt()
        val v = out[j * n + i].toInt() and 0xFF
        assertTrue("post height texel $v", v > 0)
        assertEquals(1.5f, (v - 1) / 254f * WorldWindow.MAX_H, 0.15f)
        assertEquals("only the post stands", 1, out.count { it.toInt() != 0 })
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
