package app.kite.probe.domain

import app.kite.probe.domain.usecase.DepthViews
import app.kite.probe.domain.usecase.QuadRig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

/** Flat views for the depth model must match the Python prototype (REALITY-PLAN V3.0). */
class DepthViewsTest {
    private fun view(cam: String, yaw: Float) =
        DepthViews.ALL.first { QuadRig.CAMS[it.camIndex].name == cam && it.yawDeg == yaw }

    private fun check(cam: String, yaw: Float, px: Int, py: Int, x: Float, y: Float, z: Float) {
        val out = FloatArray(3)
        view(cam, yaw).ray(px, py, out)
        assertEquals("$cam x", x, out[0], 1e-4f)
        assertEquals("$cam y", y, out[1], 1e-4f)
        assertEquals("$cam z", z, out[2], 1e-4f)
    }

    // Reference values from the prototype's view_rays (tools/reality, obs/depth.py).
    // Views of 256 × 192 (D107).
    @Test fun frontRightView() = check("front", 50f, 10, 150, 0.22342f, 0.90068f, -0.37265f)
    @Test fun rearLeftView() = check("rear", -50f, 210, 40, 0.40680f, -0.91265f, 0.03986f)
    @Test fun leftCentreView() = check("left", 0f, 128, 96, -0.93872f, 0.21086f, -0.27266f)
    @Test fun rightRightViewCorner() = check("right", 50f, 0, 191, 0.66992f, -0.19103f, -0.71744f)

    @Test fun twelveViewsThreePerCamera() {
        assertEquals(12, DepthViews.ALL.size)
        for (c in QuadRig.CAMS.indices) assertEquals(3, DepthViews.ALL.count { it.camIndex == c })
    }

    @Test fun axisTurnsByTheYawAndLeansByThePitch() {
        val v = view("front", 50f)
        val c = QuadRig.CAMS[0]
        val p = Math.toRadians(-3.0); val y = Math.toRadians(50.0)
        // Component along the lens right is sin(yaw)·cos(pitch); along the lens up, −sin(pitch).
        assertEquals((sin(y) * cos(p)).toFloat(), v.d[0] * c.r[0] + v.d[1] * c.r[1] + v.d[2] * c.r[2], 1e-5f)
        assertEquals(-sin(p).toFloat(), v.d[0] * c.u[0] + v.d[1] * c.u[1] + v.d[2] * c.u[2], 1e-5f)
    }

    @Test fun roadPixelsLieOnTheRoadAtTheirDepth() {
        val v = view("front", 0f)
        val cap = (DepthViews.W / 4 + 1) * (DepthViews.H / 4 + 1)
        val idx = IntArray(cap); val invZ = FloatArray(cap)
        val n = v.roadPixels(4, idx, invZ)
        assertTrue("front view sees road ($n)", n > 500)
        val ray = FloatArray(3)
        for (i in 0 until n) {
            val px = idx[i] % DepthViews.W; val py = idx[i] / DepthViews.W
            val cosAx = v.ray(px, py, ray)
            // Going 1 / invZ along the view axis reaches the ground (z = 0).
            val t = 1f / invZ[i] / cosAx
            assertEquals(0f, v.cam.pz + ray[2] * t, 1e-3f)
            assertTrue(t < 9.01f)
        }
    }
}
