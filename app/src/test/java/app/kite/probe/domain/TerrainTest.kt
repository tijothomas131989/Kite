package app.kite.probe.domain

import app.kite.probe.domain.model.DemGrid
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.usecase.LocalProjection
import app.kite.probe.domain.usecase.Mat
import app.kite.probe.domain.usecase.Mat4
import app.kite.probe.domain.usecase.MeshBuilder
import app.kite.probe.domain.usecase.Terrain
import app.kite.probe.domain.usecase.WorldGeometry
import app.kite.probe.domain.usecase.WorldIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The ground's shape in the 3D view (D84): heights, roads, houses and the car on slopes. */
class TerrainTest {
    /** The test map on a hill that rises 10 m per 100 m going north (a 10% grade), from 50 m. */
    private fun hillyPack(): MapPack {
        val p = worldTestPack()
        val proj = LocalProjection(p.lat0, p.lon0)
        val step = 1.0 / 3600
        val top = proj.lat(4000f) ; val left = proj.lon(-4000f)
        val rows = ((top - proj.lat(-4000f)) / step).toInt() + 2
        val cols = ((proj.lon(4000f) - left) / step).toInt() + 2
        val dm = ShortArray(rows * cols)
        for (r in 0 until rows) {
            val y = proj.y(top - r * step)
            val hM = 50f + 0.1f * y
            for (c in 0 until cols) dm[r * cols + c] = (hM.coerceIn(-400f, 3000f) * 10).toInt().toShort()
        }
        val g = DemGrid(top, left, step, rows, cols, dm)
        return MapPack(p.name, p.built, p.sources, p.lat0, p.lon0, p.south, p.west, p.north, p.east, p.names, p.roads, p.buildings, p.areas, p.waterways, p.places, g)
    }

    @Test fun axisIsFineInTheMiddleAndCoarseOutside() {
        val a = Terrain.axis()
        assertEquals(-Terrain.RANGE, a.first(), 0.01f)
        assertEquals(Terrain.RANGE, a.last(), 0.01f)
        for (k in 1 until a.size) {
            val d = a[k] - a[k - 1]
            assertTrue("gap $d at ${a[k]}", d > 0f)
            if (abs(a[k]) <= Terrain.NEAR && abs(a[k - 1]) <= Terrain.NEAR) assertEquals(Terrain.NEAR_STEP, d, 0.01f)
        }
    }

    @Test fun noHeightDataIsFlat() {
        val t = Terrain.build(null, LocalProjection(9.59, 76.52), 0f, 0f)
        assertFalse(t.real)
        assertEquals(0f, t.at(123f, -456f), 0f)
    }

    @Test fun readsTheSameSurfaceAsTheGrid() {
        val xs = floatArrayOf(0f, 10f, 20f); val ys = floatArrayOf(0f, 10f)
        val t = Terrain(xs, ys, floatArrayOf(0f, 10f, 10f, 0f, 20f, 10f), real = true)
        assertEquals(0f, t.at(0f, 0f), 1e-4f)
        assertEquals(10f, t.at(10f, 0f), 1e-4f)
        assertEquals(20f, t.at(10f, 10f), 1e-4f)
        // Lower-right triangle of the first cell: a + (b − a)·fx + (c − b)·fy.
        assertEquals(0f + 10f * 0.6f + 10f * 0.2f, t.at(6f, 2f), 1e-4f)
        // Upper-left triangle: a + (d − a)·fy + (c − d)·fx.
        assertEquals(0f + 0f * 0.6f + 20f * 0.2f, t.at(2f, 6f), 1e-4f)
        // Outside: clamped to the edge.
        assertEquals(t.at(20f, 10f), t.at(99f, 99f), 1e-4f)
    }

    @Test fun holesAreFilledFromNeighbours() {
        val xs = floatArrayOf(0f, 10f, 20f, 30f); val ys = floatArrayOf(0f, 10f)
        val t = Terrain.sampled(xs, ys) { x, _ -> if (x > 12f) null else 40f }
        assertTrue(t.real)
        for (k in t.z.indices) assertEquals(40f, t.z[k], 1e-4f)
        val none = Terrain.sampled(xs, ys) { _, _ -> null }
        assertFalse(none.real)
    }

    @Test fun hillGivesSlopeAndHeight() {
        val pack = hillyPack()
        val index = WorldIndex(pack)
        val t = Terrain.build(pack.ground, index.proj, 0f, 0f)
        assertTrue(t.real)
        assertEquals(50f, t.at(0f, 0f), 0.6f)
        assertEquals(60f, t.at(0f, 100f), 0.6f)
        assertEquals(0.1f, t.grade(0f, 0f, 0f, 1f, 20f), 0.01f)
        assertEquals(0f, t.grade(0f, 0f, 1f, 0f, 20f), 0.01f)
    }

    @Test fun worldOnAHillFollowsTheGround() {
        val pack = hillyPack()
        val b = WorldGeometry.build(WorldIndex(pack), 0f, 0f)
        assertTrue(b.terrain.real)
        assertTrue(b.groundVertices in 1 until b.flatVertices)
        val v = b.mesh.toArray()
        val n = v.size / MeshBuilder.STRIDE
        var roads = 0; var walls = 0; var minWall = Float.MAX_VALUE
        for (i in 0 until n) {
            val o = i * MeshBuilder.STRIDE
            for (k in 0 until MeshBuilder.STRIDE) assertFalse("NaN at vertex $i", v[o + k].isNaN())
            val len = v[o + 3] * v[o + 3] + v[o + 4] * v[o + 4] + v[o + 5] * v[o + 5]
            assertEquals("normal of vertex $i", 1f, len, 0.02f)
            val m = v[o + 8]
            if (i < b.groundVertices) assertEquals(Mat.GROUND, m)
            val ground = b.terrain.at(v[o], v[o + 1])
            if (m == Mat.ROAD && abs(v[o]) < 6f && abs(v[o + 1]) < 400f) {
                roads++
                val above = v[o + 2] - ground
                assertTrue("road at y=${v[o + 1]} is $above m above the ground", above in 0.05f..0.6f)
                // Road normals lean back against the hill (the ground rises north).
                assertTrue(v[o + 4] < -0.05f)
            }
            if (m == Mat.WALL) { walls++; minWall = minOf(minWall, v[o + 2]) }
        }
        assertTrue("road points: $roads", roads > 100)
        // The house 30–40 m north stands on its lowest corner (about 53 m) and goes a bit into it.
        assertTrue(walls > 0)
        assertEquals(53f - 0.3f, minWall, 0.8f)
    }

    @Test fun carLeansWithTheRoad() {
        val m = FloatArray(16)
        Mat4.car(m, 0f, 0f, 0f, z = 50f, pitchDeg = 10f, rollDeg = 0f)
        // Heading north, nose up 10°: the nose (0, 2, 0) rises by 2·sin 10°.
        val noseY = m[5] * 2f + m[13]; val noseZ = m[6] * 2f + m[14]
        assertEquals(2f * kotlin.math.cos(Math.toRadians(10.0)).toFloat(), noseY, 1e-4f)
        assertEquals(50f + 2f * kotlin.math.sin(Math.toRadians(10.0)).toFloat(), noseZ, 1e-4f)
        // Roll 5° right side down: the right mirror (1, 0, 0) sinks.
        Mat4.car(m, 0f, 0f, 90f, rollDeg = 5f)
        assertTrue(m[2] < 0f)
        // Still a rotation: columns of unit length.
        for (c in 0 until 3) assertEquals(1f, m[c * 4] * m[c * 4] + m[c * 4 + 1] * m[c * 4 + 1] + m[c * 4 + 2] * m[c * 4 + 2], 1e-4f)
    }

    @Test fun tiltingTheViewUpMovesTheRoadAheadDown() {
        val view = FloatArray(16).also { for (i in 0 until 4) it[i * 5] = 1f }
        Mat4.tiltView(view, 5f)
        // A point straight ahead (camera space 0, 0, −10) now lies below the middle.
        val y = view[9] * -10f + view[13]
        assertTrue(y < 0f)
    }
}
