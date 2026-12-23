package app.kite.probe.domain

import app.kite.probe.domain.usecase.FootageMotion
import app.kite.probe.domain.usecase.QuadRig
import app.kite.probe.domain.usecase.StillPixels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The rig maths must match the Python prototype (tools/reality/rig.py) exactly. */
class QuadRigTest {
    private fun cam(name: String) = QuadRig.CAMS.first { it.name == name }

    private fun check(name: String, x: Float, y: Float, z: Float, px: Float, py: Float, th: Float) {
        val out = FloatArray(3)
        assertTrue("$name sees ($x, $y, $z)", QuadRig.project(cam(name), x, y, z, out))
        assertEquals("$name u", px, out[0], 0.05f)
        assertEquals("$name v", py, out[1], 0.05f)
        assertEquals("$name theta", th, out[2], 0.001f)
    }

    @Test fun frontCameraSeesTheRoadAhead() = check("front", 0.5f, 5f, 0f, 366.343f, 179.040f, 0.1945f)
    @Test fun rearCameraSeesBehind() = check("rear", -1f, -5f, 0f, 1021.127f, 153.232f, 0.3138f)
    @Test fun leftCameraSeesTheLeft() = check("left", -3f, 1f, 0f, 323.573f, 484.000f, 0.2866f)
    @Test fun rightCameraSeesTheRight() = check("right", 3f, -1f, 0f, 1099.461f, 488.935f, 0.7279f)
    @Test fun aPointAboveTheGround() = check("front", 2f, 4f, 1.2f, 482.125f, 101.137f, 0.7931f)

    @Test fun frontCameraCannotSeeBehindTheCar() {
        assertFalse(QuadRig.project(cam("front"), 0f, -6f, 0f, FloatArray(3)))
    }

    @Test fun ourCarBlocksTheOtherSide() {
        assertTrue(QuadRig.blocked(cam("left"), 2f, 0.5f, 0f))
        assertFalse(QuadRig.blocked(cam("left"), -3f, 0.5f, 0f))
    }

    @Test fun toWorldTurnsWithTheHeading() {
        val o = FloatArray(2)
        QuadRig.toWorld(0f, 1f, 10f, 20f, 90f, o) // facing +x: forward is +x
        assertEquals(11f, o[0], 1e-4f); assertEquals(20f, o[1], 1e-4f)
        QuadRig.toWorld(1f, 0f, 0f, 0f, 90f, o) // right of the car is -y
        assertEquals(0f, o[0], 1e-4f); assertEquals(-1f, o[1], 1e-4f)
    }

    @Test fun stillPixelsFindTheCarBody() {
        val w = FootageMotion.W; val h = FootageMotion.H
        val s = StillPixels()
        val g = ByteArray(w * h)
        val rnd = java.util.Random(3)
        assertNull(s.mask())
        repeat(40) {
            for (i in g.indices) g[i] = rnd.nextInt(256).toByte()
            // A calm block low in the front quarter: the bonnet.
            for (y in 140 until 175) for (x in 100 until 200) g[y * w + x] = 40
            s.add(g)
        }
        val m = assertNotNullAndGet(s.mask())
        assertEquals(0xFF.toByte(), m[160 * w + 150])
        assertEquals(0.toByte(), m[60 * w + 150]) // the busy road
        assertEquals(0.toByte(), m[160 * w + 400])
    }

    private fun assertNotNullAndGet(m: ByteArray?): ByteArray { assertNotNull(m); return m!! }
}
