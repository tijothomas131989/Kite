package app.kite.probe.domain

import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.domain.usecase.QuadRig
import app.kite.probe.domain.usecase.RoadScale
import app.kite.probe.domain.usecase.WorldBuilder
import app.kite.probe.domain.usecase.WorldGrid
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs

/** A view of a flat road with a box on it, made exactly, must give a flat world with that box. */
class WorldBuilderTest {
    private val view = DepthViews.ALL[1] // front, straight ahead
    private val cap = (DepthViews.W / 4 + 1) * (DepthViews.H / 4 + 1)
    private val s = 2f; private val b = 0.1f

    /** Disparity and picture of a road with a 1 m tall box 4–5 m ahead of the camera, 1 m wide. */
    private fun scene(): Pair<FloatArray, ByteBuffer> {
        val disp = FloatArray(DepthViews.W * DepthViews.H)
        val rgba = ByteBuffer.allocate(DepthViews.W * DepthViews.H * 4)
        val ray = FloatArray(3)
        val c = view.cam
        for (py in 0 until DepthViews.H) for (px in 0 until DepthViews.W) {
            val i = py * DepthViews.W + px
            val cosAx = view.ray(px, py, ray)
            var t = if (ray[2] < -0.01f) c.pz / -ray[2] else Float.MAX_VALUE
            var box = false
            // Front face of the box: plane y = c.py + 4.
            if (ray[1] > 0.01f) {
                val tb = 4f / ray[1]
                val x = c.px + ray[0] * tb; val z = c.pz + ray[2] * tb
                if (abs(x) < 0.5f && z in 0f..1f && tb < t) { t = tb; box = true }
            }
            disp[i] = if (t < 1000f) s / (t * cosAx) + b else b
            rgba.put(i * 4, if (box) 200.toByte() else 80); rgba.put(i * 4 + 1, 80); rgba.put(i * 4 + 2, 80); rgba.put(i * 4 + 3, 255.toByte())
        }
        return disp to rgba
    }

    @Test fun flatRoadAndABoxComeOutRight() {
        val (disp, rgba) = scene()
        val idx = IntArray(cap); val invZ = FloatArray(cap)
        val n = view.roadPixels(4, idx, invZ)
        val fit = RoadScale(cap)
        assertTrue(fit.fit(disp, idx, invZ, n))
        assertEquals(s, fit.s, 5e-3f)  // 0.25 %: fewer road pixels in 280 × 210 views (D104)
        val grid = WorldGrid()
        val points = WorldBuilder(grid).addView(view, disp, fit, rgba, 0f, 0f, 0f)
        assertTrue("points $points", points > 5000)
        // Repeat the same view a few times, as several key frames would.
        repeat(5) { WorldBuilder(grid).addView(view, disp, fit, rgba, 0f, 0f, 0f) }
        grid.finish()
        var solid = 0; var road = 0
        for ((k, p) in grid.tiles()) for (i in 0 until WorldGrid.N) {
            val x = (WorldGrid.tx(k) * WorldGrid.TILE + i % WorldGrid.TILE + 0.5f) * WorldGrid.CELL
            val y = (WorldGrid.ty(k) * WorldGrid.TILE + i / WorldGrid.TILE + 0.5f) * WorldGrid.CELL
            if (p.heightCm[i] > 0) {
                solid++
                assertTrue("thing at ($x, $y) is on the box front", abs(x) < 0.7f && abs(y - (view.cam.py + 4f)) < 0.25f)
            } else if ((p.ground[i * 4 + 3].toInt() and 0xFF) > 0) road++
        }
        assertTrue("box cells $solid", solid in 5..40)
        assertTrue("road cells $road", road > 500)
    }

    @Test fun unseenPixelsAreLeftOut() {
        val (disp, rgba) = scene()
        for (i in 0 until DepthViews.W * DepthViews.H) rgba.put(i * 4 + 3, 0)
        val idx = IntArray(cap); val invZ = FloatArray(cap)
        val fit = RoadScale(cap).also { assertTrue(it.fit(disp, idx, invZ, view.roadPixels(4, idx, invZ))) }
        assertEquals(0, WorldBuilder(WorldGrid()).addView(view, disp, fit, rgba, 0f, 0f, 0f))
    }

    @Test fun pixelsOnADepthEdgeAreLeftOut() {
        val (disp0, rgba) = scene()
        val idx = IntArray(cap); val invZ = FloatArray(cap)
        val fit = RoadScale(cap).also { assertTrue(it.fit(disp0, idx, invZ, view.roadPixels(4, idx, invZ))) }
        fun wall(z: (Int) -> Float) = FloatArray(DepthViews.W * DepthViews.H) { s / z(it % DepthViews.W) + b }
        val flat = wall { 4f }
        val step = wall { if (it <= 181) 4f else 8f }
        // The model blends the two sides of an edge: a "flying" column at 6 m between them.
        val flying = wall { if (it < 181) 4f else if (it == 181) 6f else 8f }
        val nFlat = WorldBuilder(WorldGrid()).addView(view, flat, fit, rgba, 0f, 0f, 0f)
        val nStep = WorldBuilder(WorldGrid()).addView(view, step, fit, rgba, 0f, 0f, 0f)
        val nFly = WorldBuilder(WorldGrid()).addView(view, flying, fit, rgba, 0f, 0f, 0f)
        assertTrue("an edge drops its pixels: $nStep < $nFlat", nStep < nFlat)
        assertEquals("nothing is left floating between the sides", nStep, nFly)
    }

    @Test fun poseMovesThePoints() {
        val (disp, rgba) = scene()
        val idx = IntArray(cap); val invZ = FloatArray(cap)
        val fit = RoadScale(cap).also { assertTrue(it.fit(disp, idx, invZ, view.roadPixels(4, idx, invZ))) }
        val grid = WorldGrid()
        repeat(6) { WorldBuilder(grid).addView(view, disp, fit, rgba, 100f, 50f, 90f) }
        grid.finish()
        // Heading 90° (turned right): what was ahead (+y) is now at +x of the car.
        var found = false
        for ((k, p) in grid.tiles()) for (i in 0 until WorldGrid.N) if (p.heightCm[i] > 0) {
            val x = (WorldGrid.tx(k) * WorldGrid.TILE + i % WorldGrid.TILE + 0.5f) * WorldGrid.CELL
            val y = (WorldGrid.ty(k) * WorldGrid.TILE + i / WorldGrid.TILE + 0.5f) * WorldGrid.CELL
            assertTrue("($x, $y)", abs(x - (100f + view.cam.py + 4f)) < 0.3f && abs(y - 50f) < 0.7f)
            found = true
        }
        assertTrue(found)
        assertTrue(QuadRig.CAMS.isNotEmpty())
    }
}
