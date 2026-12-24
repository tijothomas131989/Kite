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

/** Depth splats (D95): the cloud's merging and dropping, and the builder on an exact scene. */
class SplatTest {
    @Test fun discsInOneVoxelMergeOthersStay() {
        val c = SplatCloud(1000)
        c.add(1.01f, 2.01f, 0f, 0f, 0f, 1f, 0.02f, 200, 0, 0, 1f)
        c.add(1.02f, 2.02f, 0f, 0f, 0f, 1f, 0.02f, 0, 0, 200, 1f)
        assertEquals("same 4 cm voxel: one splat", 1, c.count)
        assertEquals(0x640064, c.colour(0)) // the mean of red and blue
        c.add(1.50f, 2.01f, 0f, 0f, 0f, 1f, 0.02f, 9, 9, 9, 1f)
        assertEquals(2, c.count)
        // A big far disc where a fine one already is adds nothing: the finest view wins.
        c.add(1.01f, 2.01f, 0f, 0f, 0f, 1f, 0.3f, 9, 9, 9, 1f)
        assertEquals(2, c.count)
        // Elsewhere it goes in a coarser voxel of its own.
        c.add(5.01f, 2.01f, 0f, 0f, 0f, 1f, 0.3f, 9, 9, 9, 1f)
        assertEquals(3, c.count)
    }

    @Test fun nearerViewsCountMore() {
        val c = SplatCloud(10)
        c.add(0.01f, 0.01f, 0f, 0f, 0f, 1f, 0.02f, 255, 255, 255, 1f)
        c.add(0.02f, 0.02f, 0f, 0f, 0f, 1f, 0.02f, 0, 0, 0, 0.01f)
        assertTrue((c.colour(0) shr 16) > 240)
    }

    @Test fun whereOurCarStoodNothingStands() {
        val c = SplatCloud(100)
        c.add(0.05f, 1.05f, 0.8f, 0f, -1f, 0f, 0.02f, 9, 9, 9, 1f)  // a depth slip on the car's path, seen ahead
        c.add(3.05f, 0.05f, 0.8f, -1f, 0f, 0f, 0.02f, 9, 9, 9, 1f)  // a real thing beside it
        c.add(0.05f, 0.55f, 0.1f, 0f, 0f, 1f, 0.02f, 9, 9, 9, 1f)   // low, on the road: stays
        val b = ByteBuffer.allocate(c.count * SplatCloud.BYTES).order(ByteOrder.LITTLE_ENDIAN)
        c.pack(b)
        assertEquals(c.count, c.dirtyFrom)
        c.drove(0f, 0f, 0f)
        assertEquals(1, c.sweep())
        assertEquals("nothing new to sweep", 0, c.sweep())
        assertTrue(c.dropped(0))
        assertTrue(!c.dropped(1) && !c.dropped(2))
        assertEquals("only the dropped splat is packed again", 0, c.dirtyFrom)
        c.add(0.05f, 1.25f, 0.8f, 0f, -1f, 0f, 0.02f, 9, 9, 9, 1f)
        assertEquals("nothing new stands there either", 3, c.count)
        b.clear(); c.pack(b)
        assertEquals("dropped splat has radius 0", 0f, b.getFloat(12), 0f)
        assertEquals("at least 3/4 of its 4 cm voxel", 0.03f, b.getFloat(SplatCloud.BYTES + 12), 1e-6f)
    }

    @Test fun aFinerSplatHoldsItsSpot() {
        val c = SplatCloud(10)
        c.add(1.01f, 1.01f, 1.01f, 0f, -1f, 0f, 0.02f, 9, 9, 9, 1f)
        c.add(1.02f, 1.02f, 1.02f, 0f, -1f, 0f, 0.3f, 200, 9, 9, 0.1f)  // the same spot seen from far
        assertEquals(1, c.count)
        assertEquals(1L, c.coarser)
        assertEquals(9, c.colour(0) shr 16)
        // A splat covers its voxel: 4 cm voxel, at least 3 cm radius.
        assertEquals(0.03f, c.radius(0), 1e-6f)
    }

    @Test fun retiredSplatsGoToTheStoreAndComeBack() {
        val c = SplatCloud(100)
        for (m in 0 until 2) { c.moment = m; for (i in 0 until 10) c.add(i * 10f + 0.01f, 0.01f, 0.5f, 0f, -1f, 0f, 0.05f, i * 20, 100, 50, 0.5f) }
        c.moment = 2
        c.add(55.01f, 5.01f, 0.5f, 0f, -1f, 0f, 0.05f, 0, 0, 0, 0.5f)  // one moment only: let go
        val f = java.io.File.createTempFile("kite", ".ksplat")
        try {
            val store = SplatStore.create(f)
            val b = ByteBuffer.allocate(c.farCount(0f, 0f, 25f) * SplatCloud.BYTES).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals(7, c.retire(0f, 0f, 25f, b))
            assertEquals(3, c.count)
            assertEquals(1L, c.unconfirmed)
            c.add(10.02f, 0.02f, 0.5f, 0f, -1f, 0f, 0.05f, 0, 0, 0, 0.5f)
            assertEquals("the kept splats are still found", 3, c.count)
            b.flip(); store.append(b, 7)
            store.finish(); store.close()
            val back = SplatStore.open(f)
            assertEquals(1, back.chunks); assertEquals(7L, back.splats)
            assertEquals(60f, back.centreX(0), 0.02f)
            val out = ByteBuffer.allocate(7 * SplatCloud.BYTES).order(ByteOrder.LITTLE_ENDIAN)
            back.load(0, out)
            assertEquals(30.01f, out.getFloat(0), 0.006f)
            assertEquals(0.5f, out.getFloat(8), 0.006f)
            assertEquals("3/4 of its 8 cm voxel", 0.06f, out.getFloat(12), 0.006f)
            assertEquals(-127, out.get(17).toInt())
            assertEquals(60, out.get(20).toInt() and 0xFF)
            assertEquals("two moments saw it", 128, out.get(23).toInt() and 0xFF)
            back.close()
        } finally { f.delete() }
    }

    @Test fun aSplatCountsTheMomentsThatSawIt() {
        val c = SplatCloud(10)
        c.moment = 1
        c.add(1.01f, 1.01f, 1.01f, 0f, -1f, 0f, 0.02f, 9, 9, 9, 1f)
        c.add(1.02f, 1.02f, 1.02f, 0f, -1f, 0f, 0.02f, 9, 9, 9, 1f)  // another view of the same moment
        assertEquals(1, c.seen(0))
        c.moment = 2
        c.add(1.02f, 1.02f, 1.02f, 0f, -1f, 0f, 0.02f, 9, 9, 9, 1f)
        assertEquals(2, c.seen(0))
        val b = ByteBuffer.allocate(SplatCloud.BYTES).order(ByteOrder.LITTLE_ENDIAN)
        c.pack(b)
        assertEquals(128, b.get(23).toInt() and 0xFF)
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
            val live = SplatCloud(4)
            live.add(0.01f, 0.01f, 0.5f, 0f, -1f, 0f, 0.05f, 1, 2, 3, 1f)
            val out = ByteBuffer.allocate(20 * SplatCloud.BYTES).order(ByteOrder.LITTLE_ENDIAN)
            val (n, _) = SplatNear.gather(store, live, 0f, 0f, 40f, 10, out, IntArray(1))
            assertEquals("live 1 + the chunk at 10 m; the one at 30 m does not fit, 100 m is too far", 6, n)
            assertEquals(0.01f, out.getFloat(0), 1e-6f)
            assertEquals(10f, out.getFloat(SplatCloud.BYTES), 0.01f)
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
        val cloud = SplatCloud()
        val n = SplatBuilder(cloud).addView(view, disp, fit(disp), rgba, 0f, 0f, 0f)
        assertTrue("discs $n", n > 50)
        val p = FloatArray(3)
        for (i in 0 until cloud.count) {
            cloud.centre(i, p)
            assertTrue("thing at (${p[0]}, ${p[1]}, ${p[2]}) is on the box front", abs(p[0]) < 0.6f && abs(p[1] - (view.cam.py + 4f)) < 0.2f && p[2] in SplatBuilder.GROUND_TOL..1.05f)
            assertTrue("upright", cloud.facingZ(i) in -0.2f..0.2f)
            assertTrue("box is red", (cloud.colour(i) shr 16) > 150)
        }
        assertTrue("box splats ${cloud.count}", cloud.count >= 4)
    }

    @Test fun pixelsOnADepthEdgeAreLeftOut() {
        val (disp0, rgba) = scene()
        val fit = fit(disp0)
        fun wall(z: (Int) -> Float) = FloatArray(DepthViews.W * DepthViews.H) { s / z(it % DepthViews.W) + b }
        val step = wall { if (it <= 181) 4f else 8f }
        // The model blends the two sides of an edge: a "flying" column at 6 m between them.
        val flying = wall { if (it < 181) 4f else if (it == 181) 6f else 8f }
        val a = SplatCloud(); val f = SplatCloud()
        SplatBuilder(a).addView(view, step, fit, rgba, 0f, 0f, 0f)
        SplatBuilder(f).addView(view, flying, fit, rgba, 0f, 0f, 0f)
        val p = FloatArray(3)
        fun between(c: SplatCloud) = (0 until c.count).count { c.centre(it, p); val ahead = p[1] - view.cam.py; ahead > 4.6f && ahead < 7.4f && p[2] > 0.3f }
        assertEquals("nothing hangs between the sides", 0, between(f))
        assertEquals(0, between(a))
    }
}
