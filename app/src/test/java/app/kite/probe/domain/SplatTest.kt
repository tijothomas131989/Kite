package app.kite.probe.domain

import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.domain.usecase.RoadScale
import app.kite.probe.domain.usecase.SplatBuilder
import app.kite.probe.domain.usecase.SplatCloud
import app.kite.probe.domain.usecase.SplatNear
import app.kite.probe.domain.usecase.SplatStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Depth splats (D95, D97): the fused surface, its store, and the builder on an exact scene. */
class SplatTest {
    private val rng = java.util.Random(7)

    /** A wall across the road at y = [wallY], seen from cameras at x = 0..3 m, 1 m high, every [moments] moment. */
    private fun seeWall(c: SplatCloud, wallY: Float, moments: Int, noise: Float = 0f, colour: Int = 200) {
        for (m in 0 until moments) {
            c.moment = m
            val camY = m * 0.5f
            for (ix in -20..20) for (iz in 0..20) {
                val tx = ix * 0.1f; val tz = 0.3f + iz * 0.05f
                var dx = tx - 1f; var dy = wallY - camY; var dz = tz - 1f
                val len = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
                dx /= len; dy /= len; dz /= len
                val range = len * (1f + noise * rng.nextGaussian().toFloat())
                c.addRay(1f, camY, 1f, dx, dy, dz, range, colour, 50, 50)
            }
            c.viewDone()
        }
    }

    private fun splats(c: SplatCloud): List<FloatArray> {
        val b = ByteBuffer.allocate(200_000 * SplatCloud.BYTES).order(ByteOrder.LITTLE_ENDIAN)
        val n = c.pack(b, 200_000)
        return (0 until n).map { k ->
            val o = k * SplatCloud.BYTES
            floatArrayOf(b.getFloat(o), b.getFloat(o + 4), b.getFloat(o + 8), b.getFloat(o + 12), b.get(o + 17).toFloat() / 127f, (b.get(o + 20).toInt() and 0xFF).toFloat(), (b.get(o + 23).toInt() and 0xFF).toFloat())
        }
    }

    @Test fun noisyViewsOfAWallFuseIntoOneSurfaceWhereItIs() {
        val c = SplatCloud(4000)
        seeWall(c, 5f, 8, noise = 0.05f)
        val s = splats(c)
        assertTrue("wall splats ${s.size}", s.size > 100)
        val ys = s.map { it[1] }.sorted()
        val median = ys[ys.size / 2]
        assertEquals("on the wall", 5f, median, 0.05f)
        // One layer: nearly all within two cells of the wall, though each view was 5 % (25 cm) off.
        assertTrue("spread", ys.count { abs(it - 5f) < 2 * SplatCloud.VOXEL } > 0.9 * ys.size)
        // Facing the cameras (−y), though the edges of the patch and 25 cm of noise tilt some.
        val ny = s.map { it[4] }.sorted()
        assertTrue("facing the cameras: median ${ny[ny.size / 2]}", ny[ny.size / 2] < -0.6f && ny.count { it < -0.5f } > 0.6 * ny.size)
        assertTrue("its colour", s.all { it[5] > 150f })
        assertTrue("sure enough to draw", s.all { it[6] >= SplatCloud.SURE_MIN })
    }

    @Test fun aWrongGuessTheOthersLookThroughIsVotedAway() {
        val c = SplatCloud(4000)
        // Two moments put a ghost 1.2 m in front of the wall (a 25 % depth error), on one patch of it…
        for (m in 0 until 2) {
            c.moment = 100 + m
            for (ix in -3..3) for (iz in 0..4) {
                val tx = ix * 0.1f; val tz = 0.6f + iz * 0.05f
                var dx = tx - 1f; var dy = 5f; var dz = tz - 1f
                val len = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz); dx /= len; dy /= len; dz /= len
                c.addRay(1f, 0f, 1f, dx, dy, dz, len * 0.76f, 9, 9, 9)
            }
        }
        // …eight moments see the wall itself, through where the ghost was.
        seeWall(c, 5f, 8)
        val s = splats(c)
        assertEquals("nothing stands in the air in front of the wall", 0, s.count { it[1] < 4.5f })
        assertTrue(s.isNotEmpty())
    }

    @Test fun theNearestViewGivesTheColour() {
        val c = SplatCloud(4000)
        // A wall at y = 6 seen red from 1.5 m by two moments, blue from 5.5 m by four.
        fun look(camY: Float, red: Int, moment: Int) {
            c.moment = moment
            for (ix in -10..10) for (iz in 0..10) {
                var dx = ix * 0.05f; var dy = 6f - camY; var dz = 0.5f + iz * 0.05f - 1f
                val len = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz); dx /= len; dy /= len; dz /= len
                c.addRay(0f, camY, 1f, dx, dy, dz, len, red, 0, 255 - red)
            }
        }
        look(4.5f, 250, 0); look(4.5f, 250, 1)
        for (m in 2..5) look(0.5f, 0, m)
        val s = splats(c)
        assertTrue(s.isNotEmpty())
        val red = s.map { it[5] }.sorted()
        assertTrue("the near views' red: median ${red[red.size / 2]}", red[red.size / 2] > 200f)
    }

    @Test fun oneMomentAloneIsNotBelieved() {
        val c = SplatCloud(4000)
        seeWall(c, 3f, 1)
        assertEquals(0, splats(c).size)
        seeWall(c, 3f, 2)
        assertTrue(splats(c).isNotEmpty())
    }

    @Test fun whereOurCarDroveNothingStands() {
        val c = SplatCloud(4000)
        c.drove(1f, 5f, 0f)  // the car stood across the wall's middle
        seeWall(c, 5f, 4)
        val s = splats(c)
        assertTrue(s.isNotEmpty())
        assertEquals(0, s.count { abs(it[0] - 1f) < 0.5f && it[2] > SplatCloud.UP_MIN })
    }

    @Test fun retiredSplatsGoToTheStoreAndComeBack() {
        val c = SplatCloud(4000)
        seeWall(c, 5f, 4)
        val live = splats(c).size
        val clean = splats(c).map { it[4] }.sorted()
        assertTrue("a clean wall faces the cameras: ${clean[clean.size / 2]}", clean[clean.size / 2] < -0.9f)
        val f = java.io.File.createTempFile("kite", ".ksplat")
        try {
            val store = SplatStore.create(f)
            val b = ByteBuffer.allocate(32_768 * SplatCloud.BYTES).order(ByteOrder.LITTLE_ENDIAN)
            val n = c.retire(1f, -50f, 20f, b)
            assertEquals("all of it is far from (1, −50)", live, n)
            assertTrue(!c.hasFar(1f, -50f, 20f))
            assertEquals(0, c.blocks)
            assertEquals(0, splats(c).size)
            b.flip(); store.append(b, n)
            store.finish(); store.close()
            val back = SplatStore.open(f)
            assertEquals(1, back.chunks); assertEquals(n.toLong(), back.splats)
            val out = ByteBuffer.allocate(n * SplatCloud.BYTES).order(ByteOrder.LITTLE_ENDIAN)
            back.load(0, out)
            val ys = (0 until n).map { out.getFloat(it * SplatCloud.BYTES + 4) }
            assertEquals(5f, ys.sorted()[n / 2], 0.05f)
            back.close()
            // Room again: the blocks are free.
            seeWall(c, 5f, 4)
            assertEquals(live, splats(c).size)
        } finally { f.delete() }
    }

    @Test fun anUnfinishedStoreIsRefused() {
        val f = java.io.File.createTempFile("kite", ".ksplat")
        try {
            val s = SplatStore.create(f)
            val b = ByteBuffer.allocate(SplatCloud.BYTES).order(ByteOrder.LITTLE_ENDIAN)
            b.putFloat(1f).putFloat(2f).putFloat(0.5f).putFloat(0.05f).putInt(0).putInt(-1); b.flip()
            s.append(b, 1); s.close()
            try { SplatStore.open(f); org.junit.Assert.fail("opened an unfinished store") } catch (e: java.io.IOException) { /* as it should */ }
        } finally { f.delete() }
    }

    @Test fun nearChunksFirstThenTheLiveSet() {
        val f = java.io.File.createTempFile("kite", ".ksplat")
        try {
            val store = SplatStore.create(f)
            fun chunk(x: Float, n: Int) {
                val b = ByteBuffer.allocate(n * SplatCloud.BYTES).order(ByteOrder.LITTLE_ENDIAN)
                repeat(n) { b.putFloat(x + it * 0.1f).putFloat(0f).putFloat(0.5f).putFloat(0.05f).putInt(0).putInt(-1) }
                b.flip(); store.append(b, n)
            }
            chunk(100f, 5); chunk(10f, 5); chunk(30f, 5)
            val live = SplatCloud(4000)
            seeWall(live, 3f, 2)
            val nLive = splats(live).size
            val out = ByteBuffer.allocate((nLive + 20) * SplatCloud.BYTES).order(ByteOrder.LITTLE_ENDIAN)
            val (n, _) = SplatNear.gather(store, live, 0f, 0f, 40f, nLive + 7, out, IntArray(1))
            assertEquals("the live set + the chunk at 10 m; the one at 30 m does not fit, 100 m is too far", nLive + 5, n)
            assertEquals(3f, out.getFloat(4), 0.2f)
            assertEquals(10f, out.getFloat(nLive * SplatCloud.BYTES), 0.01f)
            store.close()
        } finally { f.delete() }
    }

    private val view = DepthViews.ALL[1] // front, straight ahead
    private val cap = (DepthViews.W / 4 + 1) * (DepthViews.H / 4 + 1)
    private val s = 2f; private val b = 0.1f

    /** A flat road with a 1 m box, 1 m wide, its front 4 m ahead of the front camera. */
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

    private fun fit(disp: FloatArray): RoadScale {
        val idx = IntArray(cap); val invZ = FloatArray(cap)
        return RoadScale(cap).also { assertTrue(it.fit(disp, idx, invZ, view.roadPixels(4, idx, invZ))) }
    }

    @Test fun theBoxStandsWhereItIsFacingTheCameraAndTheRoadIsLeftOut() {
        val (disp, rgba) = scene()
        val cloud = SplatCloud(4000)
        val builder = SplatBuilder(cloud)
        for (m in 0 until 3) { cloud.moment = m; assertTrue(builder.addView(view, disp, fit(disp), rgba, 0f, 0f, 0f) > 50) }
        val s = splats(cloud)
        for (p in s) {
            assertTrue("thing at (${p[0]}, ${p[1]}, ${p[2]}) is on the box front", abs(p[0]) < 0.6f && abs(p[1] - (view.cam.py + 4f)) < 0.2f && p[2] in SplatBuilder.GROUND_TOL..1.1f)
            assertTrue("box is red", p[5] > 150f)
        }
        assertTrue("box splats ${s.size}", s.size >= 20)
        assertTrue("facing the camera", s.count { it[4] < -0.7f } > 0.7 * s.size)
    }

    @Test fun pixelsOnADepthEdgeAreLeftOut() {
        val (disp0, rgba) = scene()
        val fit = fit(disp0)
        fun wall(z: (Int) -> Float) = FloatArray(DepthViews.W * DepthViews.H) { s / z(it % DepthViews.W) + b }
        val step = wall { if (it <= 181) 4f else 8f }
        // The model blends the two sides of an edge: a "flying" column at 6 m between them.
        val flying = wall { if (it < 181) 4f else if (it == 181) 6f else 8f }
        val a = SplatCloud(4000); val f = SplatCloud(4000)
        for (m in 0 until 3) {
            a.moment = m; f.moment = m
            SplatBuilder(a).addView(view, step, fit, rgba, 0f, 0f, 0f)
            SplatBuilder(f).addView(view, flying, fit, rgba, 0f, 0f, 0f)
        }
        fun between(c: SplatCloud) = splats(c).count { p -> val ahead = p[1] - view.cam.py; ahead > 4.6f && ahead < 7.4f && p[2] > 0.3f }
        assertEquals("nothing hangs between the sides", 0, between(f))
        assertEquals(0, between(a))
    }
}
