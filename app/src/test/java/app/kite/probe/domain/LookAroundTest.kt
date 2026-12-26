package app.kite.probe.domain

import app.kite.probe.domain.usecase.LookAround
import app.kite.probe.domain.usecase.QuadRig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LookAroundTest {
    private val w = FloatArray(4)

    private fun main(yaw: Float): String {
        LookAround.weights(yaw, w)
        return QuadRig.CAMS[w.indices.maxBy { w[it] }].name
    }

    @Test fun eachWayIsItsOwnCamera() {
        assertEquals("front", main(0f))
        assertEquals("right", main(90f))
        assertEquals("rear", main(180f))
        assertEquals("left", main(270f))
        assertEquals("left", main(-90f))
        assertEquals("front", main(720f))
    }

    @Test fun camerasHandOverSmoothly() {
        val next = FloatArray(4)
        LookAround.weights(-60f, w)
        var yaw = -59f
        while (yaw < 320f) {
            LookAround.weights(yaw, next)
            assertEquals(1f, next.sum(), 1e-4f)
            for (i in 0..3) assertTrue("jump at $yaw", kotlin.math.abs(next[i] - w[i]) < 0.3f)
            next.copyInto(w)
            yaw += 1f
        }
    }

    /** No black corners: every ray of the view, at its widest, reaches some camera's picture. */
    @Test fun everyDirectionIsPictured() {
        val axes = FloatArray(9); val half = FloatArray(2); val pix = FloatArray(3)
        for (yaw in 0 until 360 step 5) for (aspect in floatArrayOf(16f / 9f, 2.2f)) {
            LookAround.frame(yaw.toFloat(), LookAround.FOV_DEG, aspect, axes, half)
            var missed = 0
            for (ix in -10..10) for (iy in -10..10) {
                val d = FloatArray(3) { axes[it] + ix / 10f * half[0] * axes[3 + it] + iy / 10f * half[1] * axes[6 + it] }
                val n = kotlin.math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
                val seen = QuadRig.CAMS.any { c ->
                    QuadRig.project(c, c.px + d[0] / n * 100f, c.py + d[1] / n * 100f, c.pz + d[2] / n * 100f, pix)
                }
                if (!seen) missed++
            }
            assertTrue("yaw $yaw aspect $aspect: $missed of 441 rays see nothing", missed == 0)
        }
    }
}
