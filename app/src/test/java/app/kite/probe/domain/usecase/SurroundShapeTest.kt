package app.kite.probe.domain.usecase

import java.nio.ByteBuffer
import org.junit.Assert.assertFalse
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

    @Test fun roadMisreadAsRaisedIsNotAThing() {
        val road = RoadTables()
        val v = DepthViews.ALL[right]
        val ray = FloatArray(3)
        val flat = FloatArray(DepthViews.W * DepthViews.H)
        val raised = FloatArray(DepthViews.W * DepthViews.H)
        for (py in 0 until DepthViews.H) for (px in 0 until DepthViews.W) {
            val cos = v.ray(px, py, ray)
            val i = py * DepthViews.W + px
            val disp = if (ray[2] < 0f) 2f * -ray[2] / (v.cam.pz * cos) else 0f
            flat[i] = disp + 0.1f
            // The near road read 40 % too near: a flat patch about half a metre up, not a thing.
            raised[i] = (if (py > DepthViews.H * 2 / 3) disp / 0.6f else disp) + 0.1f
        }
        val fit = RoadScale(road.capacity)
        assertTrue(fit.fit(flat, road.idx[right], road.invZ[right], road.count[right]))
        val out = FloatArray(2 * SurroundShape.MAX_POINTS)
        assertEquals(0, StandingFinder().find(v, raised, fit, seen(), out))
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

    private fun profile(side: Int, metres: Float): FloatArray {
        val p = FloatArray(2 * SurroundShape.BINS) { if (it % 2 == 0) SurroundShape.FLAT_M else 0f }
        val from = if (side > 0) SurroundShape.BINS / 8 else SurroundShape.BINS * 5 / 8
        for (b in from until from + 6) { p[2 * b] = metres; p[2 * b + 1] = 1f }
        return p
    }

    @Test
    fun closeUpComesForTheNearSideOnly() {
        val left = CloseSide(-1)
        val right = CloseSide(1)
        val near = profile(1, 1.2f)
        assertTrue(right.update(near, 1f))
        assertFalse(left.update(near, 1f))
        assertTrue(left.update(profile(-1, 1.2f), 1f))
    }

    @Test
    fun closeUpStaysAMomentAndThenGoes() {
        val right = CloseSide(1)
        assertFalse(right.update(profile(1, 1.8f), 1f))
        assertTrue(right.update(profile(1, 1.2f), 2f))
        // A little farther still counts while it is up.
        assertTrue(right.update(profile(1, 1.8f), 5f))
        assertTrue(right.update(profile(1, 4f), 5.5f))
        assertFalse(right.update(profile(1, 4f), 6.5f))
    }

    @Test
    fun closeUpTurnsTowardsTheNearThing() {
        val right = CloseSide(1)
        // Bins 20 to 25 are behind the right corner (clockwise from ahead).
        val p = FloatArray(2 * SurroundShape.BINS) { if (it % 2 == 0) SurroundShape.FLAT_M else 0f }
        for (b in 20 until 26) { p[2 * b] = 1f; p[2 * b + 1] = 1f }
        assertTrue(right.update(p, 1f))
        assertTrue(right.turn > 0.3f)
    }
}
