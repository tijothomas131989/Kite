package app.kite.probe.domain

import app.kite.probe.domain.usecase.FootageMotion
import app.kite.probe.domain.usecase.QuadRig
import app.kite.probe.domain.usecase.StillPixels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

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

    @Test fun frontCameraSeesTheRoadAhead() = check("front", 0.5f, 5f, 0f, 364.041f, 164.979f, 0.1547f)
    @Test fun rearCameraSeesBehind() = check("rear", -1f, -5f, 0f, 1036.951f, 162.969f, 0.3891f)
    @Test fun leftCameraSeesTheLeft() = check("left", -3f, 1f, 0f, 291.960f, 473.644f, 0.3618f)
    @Test fun rightCameraSeesTheRight() = check("right", 3f, -1f, 0f, 1111.953f, 499.843f, 0.7981f)
    @Test fun aPointAboveTheGround() = check("front", 2f, 4f, 1.2f, 480.302f, 93.876f, 0.8343f)

    @Test fun frontCameraCannotSeeBehindTheCar() {
        assertFalse(QuadRig.project(cam("front"), 0f, -6f, 0f, FloatArray(3)))
    }

    @Test fun ourCarBlocksTheOtherSide() {
        assertTrue(QuadRig.blocked(cam("left"), 2f, 0.5f, 0f))
        assertFalse(QuadRig.blocked(cam("left"), -3f, 0.5f, 0f))
    }

    @Test fun noLensSitsInsideTheCar() {
        // A lens inside the car's box would be blind: every ray from it would count as blocked.
        for (c in QuadRig.CAMS) assertFalse(c.name, abs(c.px) < QuadRig.BODY_X && abs(c.py) < QuadRig.BODY_Y)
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
        // Before the video has been watched, the car's measured outline alone.
        assertEquals(0.toByte(), s.mask()[160 * w + 150])
        repeat(40) {
            for (i in g.indices) g[i] = rnd.nextInt(256).toByte()
            // A calm block low in the front quarter: the bonnet.
            for (y in 140 until 175) for (x in 100 until 200) g[y * w + x] = 40
            s.add(g)
        }
        val m = s.mask()
        assertEquals(0xFF.toByte(), m[160 * w + 150])
        assertEquals(0.toByte(), m[60 * w + 150]) // the busy road
        assertEquals(0.toByte(), m[160 * w + 400])
    }

    @Test fun theOutlineMasksOurOwnCar() {
        val w = FootageMotion.W; val h = FootageMotion.H
        val m = ByteArray(w * h)
        QuadRig.maskBody(m, w, h)
        fun car(x: Int, y: Int) = m[y * w + x].toInt() != 0
        // Half-size quarters are 320×180: our doors fill the bottom of the side and rear views.
        assertTrue(car(60, 180 + 170)) // left side
        assertTrue(car(320 + 160, 180 + 175)) // right side
        assertTrue(car(320 + 5, 120)) // the rear view's corner
        assertFalse(car(320 + 160, 150)) // the road straight behind
        assertFalse(car(60, 180 + 60)) // the road beside us
        for (y in 0 until 180) for (x in 0 until 320) assertFalse(car(x, y)) // the front camera sees none of us
    }
}
