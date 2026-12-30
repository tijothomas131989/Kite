package app.kite.probe.domain

import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.domain.usecase.RoadScale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** The road line gives the depth model its metric scale (REALITY-PLAN V3.2). */
class RoadScaleTest {
    private val view = DepthViews.ALL[1] // front camera, straight ahead
    private val cap = (DepthViews.W / 4 + 1) * (DepthViews.H / 4 + 1)
    private val idx = IntArray(cap)
    private val invZ = FloatArray(cap)
    private val n = view.roadPixels(4, idx, invZ)

    /** Disparity picture: road pixels on the line s / z + b, a share [cars] of them nearer (things on the road). */
    private fun picture(s: Float, b: Float, cars: Float, noise: Float, seed: Int): FloatArray {
        val r = Random(seed)
        val disp = FloatArray(DepthViews.W * DepthViews.H)
        for (i in 0 until n) {
            val road = s * invZ[i] + b
            disp[idx[i]] = if (r.nextFloat() < cars) road + s * (0.2f + r.nextFloat() * 0.8f) else road + noise * (r.nextFloat() - 0.5f)
        }
        return disp
    }

    @Test fun findsTheRoadLineUnderParkedCars() {
        val fit = RoadScale(cap)
        val disp = picture(s = 2.5f, b = 0.1f, cars = 0.3f, noise = 0.002f, seed = 1)
        assertTrue(fit.fit(disp, idx, invZ, n))
        assertEquals(2.5f, fit.s, 0.02f)
        assertEquals(0.1f, fit.b, 0.01f)
        assertEquals(0.7f, fit.agree, 0.05f)
        assertTrue("spread ${fit.spread}", fit.spread < 0.01f)
    }

    @Test fun metricDepthFromTheFit() {
        val fit = RoadScale(cap)
        assertTrue(fit.fit(picture(4f, -0.2f, 0.1f, 0f, 2), idx, invZ, n))
        assertEquals(5f, fit.depth(4f / 5f - 0.2f), 0.01f)
        assertEquals(0f, fit.depth(-0.2f), 0f) // sky: at the offset, infinitely far
    }

    @Test fun sameAnswerEveryTime() {
        val disp = picture(3f, 0.05f, 0.4f, 0.01f, 3)
        val a = RoadScale(cap).also { it.fit(disp, idx, invZ, n) }
        val b = RoadScale(cap).also { it.fit(disp, idx, invZ, n) }
        assertEquals(a.s, b.s, 0f)
        assertEquals(a.b, b.b, 0f)
    }

    @Test fun noRoadNoScale() {
        val r = Random(4)
        val disp = FloatArray(DepthViews.W * DepthViews.H) { r.nextFloat() }
        assertFalse(RoadScale(cap).fit(disp, idx, invZ, n))
        assertFalse(RoadScale(cap).fit(disp, idx, invZ, 50)) // too few road pixels
    }
}
