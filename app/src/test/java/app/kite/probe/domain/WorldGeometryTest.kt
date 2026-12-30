package app.kite.probe.domain

import app.kite.probe.domain.model.AreaKind
import app.kite.probe.domain.usecase.CarModel
import app.kite.probe.domain.usecase.ChaseCamera
import app.kite.probe.domain.usecase.LandRaster
import app.kite.probe.domain.usecase.Mat
import app.kite.probe.domain.usecase.Mat4
import app.kite.probe.domain.usecase.MeshBuilder
import app.kite.probe.domain.usecase.WorldGeometry
import app.kite.probe.domain.usecase.WorldIndex
import app.kite.probe.domain.usecase.WorldLighting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The realistic view's geometry, matrices and land raster (D77), on the small test map. */
class WorldGeometryTest {
    /** Screen pixel of a point (relative to the origin) through a view-projection matrix. */
    private fun toScreen(vp: FloatArray, x: Float, y: Float, z: Float, w: Float, h: Float): FloatArray {
        val c = FloatArray(4)
        for (r in 0 until 4) c[r] = vp[r] * x + vp[4 + r] * y + vp[8 + r] * z + vp[12 + r]
        return floatArrayOf((c[0] / c[3] + 1) / 2 * w, (1 - c[1] / c[3]) / 2 * h, c[2] / c[3])
    }

    @Test fun gpuMatricesMatchTheCanvasCamera() {
        val cam = ChaseCamera()
        val w = 1280f; val h = 720f
        cam.aim(130f, 260f, 35f, w, h, horizonFrac = 0.3f, carFrac = 0.56f)
        val ox = 100f; val oy = 200f
        val view = FloatArray(16); val proj = FloatArray(16); val vp = FloatArray(16)
        cam.viewMatrix(view, ox, oy)
        cam.projectionMatrix(proj, 0.8f, 4000f)
        Mat4.multiply(vp, proj, view)
        val out = FloatArray(2)
        for (p in arrayOf(floatArrayOf(130f, 260f, 0f), floatArrayOf(150f, 300f, 5f), floatArrayOf(90f, 420f, 12f))) {
            assertTrue(cam.project(p[0], p[1], p[2], out))
            val s = toScreen(vp, p[0] - ox, p[1] - oy, p[2], w, h)
            assertEquals(out[0], s[0], 0.5f)
            assertEquals(out[1], s[1], 0.5f)
            assertTrue("in the depth range", s[2] > -1f && s[2] < 1f)
        }
    }

    @Test fun inverseUndoesTheMatrix() {
        val cam = ChaseCamera()
        cam.aim(0f, 0f, 120f, 1000f, 600f)
        val view = FloatArray(16); val proj = FloatArray(16); val vp = FloatArray(16); val inv = FloatArray(16); val id = FloatArray(16)
        cam.viewMatrix(view, 0f, 0f)
        cam.projectionMatrix(proj, 0.8f, 4000f)
        Mat4.multiply(vp, proj, view)
        assertTrue(Mat4.invert(inv, vp))
        Mat4.multiply(id, vp, inv)
        for (i in 0 until 16) assertEquals(if (i % 5 == 0) 1f else 0f, id[i], 1e-3f)
    }

    @Test fun carMatrixTurnsForwardToTheHeading() {
        val m = FloatArray(16)
        Mat4.car(m, 10f, 20f, 90f) // heading east
        // The car's nose (0, 2, 0) lands 2 m east of its centre.
        val x = m[0] * 0f + m[4] * 2f + m[12]
        val y = m[1] * 0f + m[5] * 2f + m[13]
        assertEquals(12f, x, 1e-4f)
        assertEquals(20f, y, 1e-4f)
    }

    @Test fun shadowMatrixKeepsTheCarInsideTheMap() {
        for (night in listOf(false, true)) {
            val l = WorldLighting(night)
            val m = FloatArray(16)
            l.shadowMatrix(m, 50f, -30f)
            for (p in arrayOf(floatArrayOf(50f, -30f, 0f), floatArrayOf(50f, -30f, 2f), floatArrayOf(110f, 20f, 0f))) {
                val c = FloatArray(4)
                for (r in 0 until 4) c[r] = m[r] * p[0] + m[4 + r] * p[1] + m[8 + r] * p[2] + m[12 + r]
                for (k in 0 until 3) assertTrue("axis $k = ${c[k]}", abs(c[k] / c[3]) < 1f)
            }
        }
    }

    @Test fun landRasterFillsPolygonsAndLines() {
        val r = LandRaster(size = 64, cell = 2f)
        assertEquals(LandRaster.NONE.toInt() and 255, r.at(0f, 0f))
        r.fill(floatArrayOf(-10f, 10f, 10f, -10f), floatArrayOf(-10f, -10f, 10f, 10f), 4, AreaKind.PARK.toByte())
        assertEquals(AreaKind.PARK, r.at(0f, 0f))
        assertEquals(AreaKind.PARK, r.at(9f, -9f))
        assertEquals(LandRaster.NONE.toInt() and 255, r.at(14f, 0f))
        r.line(-30f, 20f, 30f, 20f, 4f, LandRaster.ROAD)
        assertEquals(LandRaster.ROAD.toInt(), r.at(0f, 20f))
        assertEquals(LandRaster.NONE.toInt() and 255, r.at(0f, 26f))
        // Outside the raster: plain ground.
        assertEquals(LandRaster.NONE.toInt() and 255, r.at(500f, 0f))
    }

    @Test fun worldBuildHasRoadsHousesGroundAndTrees() {
        val index = WorldIndex(worldTestPack())
        val b = WorldGeometry.build(index, 0f, 0f)
        val v = b.mesh.toArray()
        assertEquals(0, v.size % MeshBuilder.STRIDE)
        assertEquals(0, (v.size / MeshBuilder.STRIDE) % 3)
        val seen = HashSet<Int>()
        for (i in 0 until v.size / MeshBuilder.STRIDE) {
            val o = i * MeshBuilder.STRIDE
            for (k in 0 until MeshBuilder.STRIDE) assertTrue("vertex $i has NaN", !v[o + k].isNaN())
            val n = v[o + 3] * v[o + 3] + v[o + 4] * v[o + 4] + v[o + 5] * v[o + 5]
            assertEquals("normal of vertex $i", 1f, n, 0.02f)
            seen += v[o + 8].toInt()
        }
        for (m in listOf(Mat.GROUND, Mat.ROAD, Mat.WALL, Mat.HILLS)) assertTrue("material $m", m.toInt() in seen)
        assertEquals(1, b.buildings)
        // The flat layers come first, in order: ground, shoulders, then roads; nothing flat after.
        val flatMats = setOf(Mat.GROUND, Mat.SHOULDER, Mat.ROAD)
        val rank = mapOf(Mat.GROUND to 0, Mat.SHOULDER to 1, Mat.ROAD to 2)
        var stage = 0
        for (i in 0 until v.size / MeshBuilder.STRIDE) {
            val m = v[i * MeshBuilder.STRIDE + 8]
            if (i < b.flatVertices) {
                assertTrue("vertex $i (mat $m) in the flat range", m in flatMats)
                assertTrue("flat layers out of order at $i", rank.getValue(m) >= stage)
                stage = rank.getValue(m)
            } else {
                assertTrue("flat vertex $i after the flat range", m !in flatMats)
            }
        }
        assertEquals(2, stage)
        // The road is marked in the land raster, and the farmland west of it.
        assertEquals(LandRaster.ROAD.toInt(), b.land.at(0f, 0f))
        assertEquals(AreaKind.FARMLAND, b.land.at(-100f, 0f))
        // No tree stands on the road.
        for (i in 0 until v.size / MeshBuilder.STRIDE) {
            val o = i * MeshBuilder.STRIDE
            if (v[o + 8] == Mat.TRUNK && v[o + 1] in -150f..150f) assertTrue("trunk on the road at x=${v[o]}", abs(v[o]) > 3f)
        }
    }

    @Test fun quickBuildIsSmallerAndMarked() {
        val index = WorldIndex(worldTestPack())
        val full = WorldGeometry.build(index, 0f, 0f)
        val quick = WorldGeometry.build(index, 0f, 0f, quick = true)
        assertTrue(quick.quick)
        assertTrue(!full.quick)
        assertTrue("${quick.mesh.vertices} < ${full.mesh.vertices}", quick.mesh.vertices < full.mesh.vertices)
        assertTrue(quick.flatVertices > 0)
    }

    @Test fun aSmallHeapGetsASmallerWorldAndNoSecondBuild() {
        assertEquals(1f, WorldGeometry.maxReach(256L shl 20), 0f)
        assertEquals(WorldGeometry.QUICK, WorldGeometry.maxReach(64L shl 20), 0f)
        val reach = WorldGeometry.maxReach(16L shl 20)
        assertTrue(reach < WorldGeometry.QUICK)
        val index = WorldIndex(worldTestPack())
        // Nothing further-reaching follows, so the view does not ask for another.
        assertTrue(!WorldGeometry.build(index, 0f, 0f, quick = true, maxReach = reach).quick)
        assertTrue(!WorldGeometry.build(index, 0f, 0f, quick = false, maxReach = reach).quick)
    }

    @Test fun meshChunksJoinUp() {
        val mb = MeshBuilder(4)
        for (i in 0 until 11) mb.vertex(i.toFloat(), 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f)
        assertEquals(11, mb.vertices)
        assertEquals(3, mb.chunkCount)
        assertEquals(3 * MeshBuilder.STRIDE, mb.floatsIn(2))
        val all = mb.toArray()
        for (i in 0 until 11) assertEquals(i.toFloat(), all[i * MeshBuilder.STRIDE], 0f)
    }

    @Test fun carModelFileDecodesToTheRightSize() {
        // The model tools/car/build_car.py writes; unit tests run in the app module.
        val v = CarModel.decode(java.io.File("src/main/assets/${CarModel.ASSET}").readBytes())
        val n = v.size / MeshBuilder.STRIDE
        assertEquals(0, n % 3)
        var y0 = 0f; var y1 = 0f; var tyre = 0f; var roof = 0f
        val mats = HashSet<Int>()
        var front = 0
        for (i in 0 until n) {
            val o = i * MeshBuilder.STRIDE
            y0 = minOf(y0, v[o + 1]); y1 = maxOf(y1, v[o + 1])
            val m = v[o + 8].toInt()
            mats += m
            if (m == Mat.TYRE.toInt()) tyre = maxOf(tyre, abs(v[o]))
            if (m == Mat.PAINT.toInt()) roof = maxOf(roof, v[o + 2])
            assertTrue(v[o + 6] in 0f..1f && v[o + 7] in 0f..1f)
            assertTrue(v[o + 9] == 0f || v[o + 9] == 1f)
            if (v[o + 9] == 1f) front++
        }
        assertEquals(CarModel.LENGTH, y1 - y0, 0.1f)
        assertEquals(CarModel.WIDTH, tyre * 2, 0.1f) // the mirrors stick out further
        assertTrue("roof $roof", roof in 1.55f..1.75f)
        assertTrue("front of the body $front", front in 1000 until n / 2)
        for (m in listOf(Mat.PAINT, Mat.TYRE, Mat.RIM, Mat.TAIL, Mat.PLATE, Mat.TRIM, Mat.CHROME)) assertTrue("material $m", m.toInt() in mats)
        assertEquals(CarModel.CHEVRONS * 6, CarModel.chevrons().size / MeshBuilder.STRIDE)
    }

    @Test(expected = IllegalArgumentException::class) fun carModelRefusesACutFile() {
        CarModel.decode(java.io.File("src/main/assets/${CarModel.ASSET}").readBytes().copyOf(1000))
    }
}
