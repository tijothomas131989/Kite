package app.kite.probe.domain

import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.domain.usecase.LiveMesh
import app.kite.probe.domain.usecase.MeshGeometry
import app.kite.probe.domain.usecase.MeshMoment
import app.kite.probe.domain.usecase.MeshStore
import app.kite.probe.domain.usecase.RoadScale
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class LiveMeshTest {
    private val view = DepthViews.ALL[1] // front, straight ahead
    private val vi = 1
    private val cap = (DepthViews.W / 4 + 1) * (DepthViews.H / 4 + 1)
    private val s = 2f; private val b = 0.1f

    /** The road, and a box 1 m wide and 1 m high 4 m ahead of the front camera. */
    private fun scene(): Pair<FloatArray, ByteBuffer> {
        val disp = FloatArray(DepthViews.W * DepthViews.H)
        val rgba = ByteBuffer.allocate(DepthViews.W * DepthViews.H * 4)
        val ray = FloatArray(3)
        val c = view.cam
        for (py in 0 until DepthViews.H) for (px in 0 until DepthViews.W) {
            val i = py * DepthViews.W + px
            val cosAx = view.ray(px, py, ray)
            var t = if (ray[2] < -0.01f) c.pz / -ray[2] else Float.MAX_VALUE
            if (ray[1] > 0.01f) {
                val tb = 4f / ray[1]
                val x = c.px + ray[0] * tb; val z = c.pz + ray[2] * tb
                if (abs(x) < 0.5f && z in 0f..1f && tb < t) t = tb
            }
            disp[i] = if (t < 1000f) s / (t * cosAx) + b else b
            rgba.put(i * 4 + 3, 255.toByte())
        }
        return disp to rgba
    }

    private fun fit(disp: FloatArray): RoadScale {
        val idx = IntArray(cap); val invZ = FloatArray(cap)
        return RoadScale(cap).also { assertTrue(it.fit(disp, idx, invZ, view.roadPixels(4, idx, invZ))) }
    }

    private fun moment(): MeshMoment {
        val (disp, rgba) = scene()
        val m = MeshMoment()
        m.begin(2.5f, 10f, -3f, 0f)
        assertTrue(LiveMesh.fill(vi, view, disp, fit(disp), rgba, m) > 2000)
        assertEquals(1, m.views)
        return m
    }

    @Test fun theBoxIsOneSurfaceCutAtItsEdgesAndTheRoadIsLeftToTheGround() {
        val m = moment()
        val verts = ByteBuffer.allocateDirect(LiveMesh.MAX_VERTS * LiveMesh.VERT_FLOATS * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val idx = ByteBuffer.allocateDirect(LiveMesh.MAX_INDICES * 4).order(ByteOrder.nativeOrder()).asIntBuffer()
        val g = MeshGeometry()
        val n = g.build(m, verts, idx)
        assertTrue("triangles: ${n / 3}", n / 3 > 300)
        assertEquals(0, n % 3)
        var onBox = 0
        for (t in 0 until n / 3) {
            val p = Array(3) { k ->
                val v = idx.get(t * 3 + k)
                assertTrue(v < g.vertices)
                FloatArray(4) { verts.get(v * 4 + it) }
            }
            for (q in p) {
                assertEquals("camera", view.camIndex.toFloat(), kotlin.math.floor(q[3]), 0f)
                assertTrue("solid share", q[3] - view.camIndex in 0f..0.5f)
                assertTrue("not under the road: ${q[2]}", q[2] > -LiveMesh.MAX_BELOW)
            }
            // Heading 0: the track frame is the car frame moved to (10, -3).
            val front = p.count { abs(it[1] + 3f - (view.cam.py + 4f)) < 0.15f && it[2] > 0.05f }
            if (front == 3) onBox++
            assertTrue("road triangle drawn: ${p.map { it[2] }}", p.any { it[2] >= LiveMesh.GROUND_TOL })
            // No skin from the box's top down to the road behind it.
            val zs = p.map { it[2] }
            assertTrue("triangle hangs from the box to the road: $zs", zs.max() - zs.min() < 0.6f)
        }
        assertTrue("box front triangles: $onBox", onBox > 200)
        // The mesh fades out at its edges: some vertices are solid, the edge ones not.
        val solid = (0 until g.vertices).map { verts.get(it * 4 + 3) - view.camIndex }
        assertTrue("solid vertices", solid.count { it == 0.5f } > 50)
        assertTrue("edge vertices", solid.count { it == 0f } > 20)
    }

    @Test fun theStoreGivesBackTheMomentsAndFindsTheOneToDraw() {
        val f = File.createTempFile("kite", ".kmesh")
        try {
            val a = moment()
            val b2 = MeshMoment().also { it.begin(3.5f, 11f, -3f, 5f); it.ranges[7] = 1234; it.ranges[LiveMesh.RANGES - 1] = 99 }
            MeshStore.create(f).use { s ->
                s.append(a); s.append(b2)
                assertEquals(2, s.count)
                // Readable while being written.
                val back = MeshMoment(); s.read(1, back)
                assertEquals(1234.toShort(), back.ranges[7])
            }
            try { MeshStore.open(f).close(); fail("unfinished file opened") } catch (_: Exception) {}
            MeshStore.create(f).use { s -> s.append(a); s.append(b2); s.finish() }
            MeshStore.open(f).use { s ->
                assertEquals(2, s.count)
                val back = MeshMoment()
                s.read(0, back)
                assertArrayEquals(a.ranges, back.ranges)
                assertEquals(1, back.views)
                assertEquals(10f, back.x, 0f); assertEquals(2.5f, back.time, 0f)
                s.read(1, back)
                assertEquals(99.toShort(), back.ranges[LiveMesh.RANGES - 1])
                assertEquals(5f, back.heading, 0f)
                assertEquals(-1, s.find(2.0f, 10f, -3f, 6f))
                assertEquals(0, s.find(3.0f, 10f, -3f, 6f))
                assertEquals(1, s.find(3.52f, 10f, -3f, 6f))
                assertEquals(-1, s.find(9f, 40f, -3f, 6f))
            }
            assertTrue("compressed: ${f.length()}", f.length() < LiveMesh.RANGES)
        } finally {
            f.delete()
        }
    }
}
