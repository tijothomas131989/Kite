package app.kite.probe.domain.usecase

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SurroundShapeTest {
    /** The model's picture of a flat road with a 2 m wall at x = 3 m, as view [vi] would see it. */
    private fun wallView(vi: Int): FloatArray {
        val v = DepthViews.ALL[vi]
        val ray = FloatArray(3)
        val disp = FloatArray(DepthViews.W * DepthViews.H)
        for (py in 0 until DepthViews.H) for (px in 0 until DepthViews.W) {
            val cos = v.ray(px, py, ray)
            var t = if (ray[2] < 0f) v.cam.pz / -ray[2] else Float.MAX_VALUE
            if (ray[0] > 0f) {
                val wall = (3f - v.cam.px) / ray[0]
                if (wall < t && v.cam.pz + ray[2] * wall in 0f..2f) t = wall
            }
            // Disparity = s / z + b, with z along the view axis; the sky is at b.
            disp[py * DepthViews.W + px] = 2f * (if (t == Float.MAX_VALUE) 0f else 1f / (t * cos)) + 0.1f
        }
        return disp
    }

    private fun seen(): ByteBuffer = ByteBuffer.allocate(DepthViews.W * DepthViews.H * 4).also { b ->
        for (i in 0 until DepthViews.W * DepthViews.H) b.put(i * 4 + 3, -1)
    }

    /** Camera 3 (right side), looking straight out. */
    private val right = 10

    private fun wallPoints(out: FloatArray): Int {
        val road = RoadTables()
        val disp = wallView(right)
        val fit = RoadScale(road.capacity)
        assertTrue(fit.fit(disp, road.idx[right], road.invZ[right], road.count[right]))
        return StandingFinder().find(DepthViews.ALL[right], disp, fit, seen(), out)
    }

    @Test fun findsTheWallBesideTheCar() {
        val points = FloatArray(2 * SurroundShape.MAX_POINTS)
        val n = wallPoints(points)
        assertTrue("points found: $n", n > 40)
        for (i in 0 until n) assertEquals(3f, points[2 * i], 0.25f)
    }

    @Test fun shapeStandsUpAtTheWallAndStaysABowlElsewhere() {
        val points = FloatArray(2 * SurroundShape.MAX_POINTS)
        val n = wallPoints(points)
        val shape = SurroundShape()
        val out = FloatArray(2 * SurroundShape.BINS)
        shape.put(right, points, n, 10f, 20f, 90f, 1f)
        shape.profile(10f, 20f, 90f, 1f, out)
        val beside = 12 // about 70° right of straight ahead, well inside what the view sees
        assertEquals(1f, out[2 * beside + 1], 0.01f)
        // From the car's side to the wall, along this direction.
        assertEquals(3f - QuadRig.BODY_X - SurroundShape.MARGIN_M, out[2 * beside], 0.3f)
        val ahead = 0
        assertEquals(0f, out[2 * ahead + 1], 0.01f)
        assertEquals(SurroundShape.FLAT_M, out[2 * ahead], 0.01f)
    }

    @Test fun whatWasSeenMovesWithTheCarAndGoesWhenOld() {
        val shape = SurroundShape()
        val out = FloatArray(2 * SurroundShape.BINS)
        // One thing a metre long, 3 m to the right.
        val points = FloatArray(22) { if (it % 2 == 0) 3f else (it / 2 - 5) * 0.1f }
        shape.put(0, points, 11, 0f, 0f, 0f, 5f)
        val beside = SurroundShape.BINS / 4
        shape.profile(1f, 0f, 0f, 5f, out) // the car is 1 m nearer to it
        assertEquals(2f - QuadRig.BODY_X - SurroundShape.MARGIN_M, out[2 * beside], 0.3f)
        assertTrue(out[2 * beside + 1] > 0.5f)
        shape.profile(0f, 0f, 0f, 5f + SurroundShape.KEEP_S + 0.1f, out)
        assertEquals(0f, out[2 * beside + 1], 0.01f)
    }
}
