package app.kite.probe.domain

import app.kite.probe.domain.usecase.FootageMotion
import app.kite.probe.domain.usecase.FootageTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

/**
 * Synthetic 2×2 360° frames: each view a stripe pattern that slides sideways by a set number
 * of pixels a frame. A turn slides all four views the same way; driving slides the left and
 * right views in opposite directions.
 */
class FootageMotionTest {
    private val w = FootageMotion.W
    private val h = FootageMotion.H

    /** Stripes along x, smooth and irregular, so the slide can be found at any offset. */
    private fun pattern(x: Double, seed: Int): Double {
        var v = 0.0
        for (k in 0 until 6) {
            val period = 7.0 + 9.0 * k + seed * 1.3
            v += sin(2 * Math.PI * x / period + seed * 0.7 + k * 1.9) / (1 + k * 0.4)
        }
        return 128 + 40 * v
    }

    /** One frame where the four views have slid by [front], [rear], [left] and [right] px in total. */
    private fun frame(front: Double, rear: Double, left: Double, right: Double): ByteArray {
        val out = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val top = y < h / 2
            val leftHalf = x < w / 2
            val (shift, seed) = when {
                top && leftHalf -> front to 1
                top -> rear to 2
                leftHalf -> left to 3
                else -> right to 4
            }
            // Content moved right by "shift": what is at x now was at x - shift.
            out[y * w + x] = pattern(x - shift, seed).toInt().coerceIn(0, 255).toByte()
        }
        return out
    }

    /** Runs [n] frames at 25 a second, each view sliding by the given px per frame. */
    private fun run(n: Int, front: Double, rear: Double, left: Double, right: Double): Pair<FootageMotion, FootageTrack> {
        val m = FootageMotion()
        val track = FootageTrack()
        for (k in 0 until n) {
            val f = frame(front * k, rear * k, left * k, right * k)
            if (m.push(f, k / 25.0)) track.add(m, k / 25f)
        }
        return m to track
    }

    @Test fun stillPictureMeansStandingStill() {
        val (m, track) = run(10, 0.0, 0.0, 0.0, 0.0)
        assertEquals(0f, m.yawDps, 0.3f)
        assertEquals(0f, m.speedMps, 0.02f)
        assertEquals(1f, m.confidence, 0f)
        assertEquals(9, track.size)
        assertEquals("Standing still", FootageMotion.describe(m.speedMps * 3.6f, m.yawDps))
    }

    @Test fun firstFrameHasNothingToCompare() {
        val m = FootageMotion()
        assertFalse(m.push(frame(0.0, 0.0, 0.0, 0.0), 0.0))
        assertTrue(m.push(frame(0.0, 0.0, 0.0, 0.0), 0.04))
        // A frame out of order is skipped, not read as a jump.
        assertFalse(m.push(frame(0.0, 0.0, 0.0, 0.0), 0.02))
    }

    @Test fun contentSlidingLeftIsARightTurn() {
        // All views slide 2 px left a frame: turning right on the spot.
        val (m, _) = run(30, -2.0, -2.0, -2.0, -2.0)
        val expected = 2f / FootageMotion.PX_PER_DEG * 25f
        assertEquals(expected, m.yawDps, expected * 0.05f)
        assertEquals(0f, m.speedMps, 0.02f)
        assertTrue(m.headingDeg > 20f)
        assertEquals("Turning right", FootageMotion.describe(m.speedMps * 3.6f, m.yawDps))
    }

    @Test fun contentSlidingRightIsALeftTurn() {
        val (m, _) = run(30, 2.0, 2.0, 2.0, 2.0)
        assertTrue(m.yawDps < -20f)
        assertTrue(m.headingDeg < -20f)
    }

    @Test fun sidesSlidingApartIsDrivingForward() {
        // Left view slides back (left), right view slides forward (right): forward, straight.
        val (m, track) = run(30, 0.0, 0.0, -3.0, 3.0)
        val expected = 3f * FootageMotion.M_PER_PX * 25f
        assertEquals(expected, m.speedMps, expected * 0.05f)
        assertEquals(0f, m.yawDps, 0.5f)
        // Straight ahead from the start: y grows, x stays.
        assertTrue(m.y > 1f)
        assertEquals(0f, m.x, 0.05f)
        assertEquals("Driving forward", FootageMotion.describe(m.speedMps * 3.6f, m.yawDps))
        assertTrue(track.distanceM() > 1f)
    }

    @Test fun sidesSlidingTogetherInwardIsReversing() {
        val (m, _) = run(30, 0.0, 0.0, 3.0, -3.0)
        assertTrue(m.speedMps < -1f)
        assertTrue(m.y < -0.5f)
    }

    @Test fun turnIsTakenOutOfTheSideSlides() {
        // Driving forward and turning right: every view also slides 1.5 px left.
        val (m, _) = run(40, -1.5, -1.5, -1.5 - 2.0, -1.5 + 2.0)
        assertEquals(2f * FootageMotion.M_PER_PX * 25f, m.speedMps, 0.06f)
        assertTrue(m.yawDps > 15f)
        // Heading turned right, so the car ends up to the right of the start.
        assertTrue(m.x > 0.3f)
        assertEquals("Driving forward, turning right", FootageMotion.describe(m.speedMps * 3.6f, m.yawDps))
    }

    @Test fun subPixelSlides() {
        val (m, _) = run(40, 0.0, 0.0, -0.5, 0.5)
        assertEquals(0.5f * FootageMotion.M_PER_PX * 25f, m.speedMps, 0.03f)
    }

    @Test fun flatPictureCannotBeRead() {
        val m = FootageMotion()
        val grey = ByteArray(w * h) { 100 }
        m.push(grey, 0.0)
        m.push(grey, 0.04)
        assertEquals(0f, m.confidence, 0f)
    }

    @Test fun trackLooksUpByTime() {
        val (_, track) = run(26, 0.0, 0.0, -3.0, 3.0)
        val out = FloatArray(6)
        assertTrue(track.at(0.5f, out))
        val i = track.indexAt(0.5f)
        assertTrue(abs(track.timeAt(i) - 0.48f) < 0.001f)
        // Between rows it lies between them.
        track.at(0.5f, out)
        assertTrue(out[1] >= track.yAt(i) && out[1] <= track.yAt(i + 1))
        assertEquals(0, track.indexAt(-1f))
        assertEquals(track.size - 1, track.indexAt(99f))
        assertFalse(FootageTrack().at(1f, out))
    }

    @Test fun phasesTellTheStory() {
        val m = FootageMotion()
        val track = FootageTrack()
        var left = 0.0; var right = 0.0
        // 2 s reversing, 2 s still, 2 s forward.
        for (k in 0 until 150) {
            val step = when {
                k < 50 -> -2.0
                k < 100 -> 0.0
                else -> 2.0
            }
            left -= step; right += step
            if (m.push(frame(0.0, 0.0, left, right), k / 25.0)) track.add(m, k / 25f)
        }
        val p = track.phases()
        assertEquals(listOf(FootageTrack.PhaseKind.REVERSE, FootageTrack.PhaseKind.STILL, FootageTrack.PhaseKind.FORWARD), p.map { it.kind })
        assertTrue(p[0].text().startsWith("0:00–0:0"))
        assertTrue(p[2].text().contains("Driving forward"))
        val (fwd, rev) = track.topSpeedsKmh()
        assertTrue(fwd > 3f && rev > 3f)
    }

    @Test fun clockText() {
        assertEquals("0:00", FootageTrack.clock(0f))
        assertEquals("3:05", FootageTrack.clock(185.4f))
    }

    @Test fun describesEveryMove() {
        assertEquals("Reversing, turning left", FootageMotion.describe(-3f, -10f))
        assertEquals("Turning left", FootageMotion.describe(0f, -10f))
        assertEquals("Driving forward", FootageMotion.describe(20f, 1f))
    }

    @Test fun trackPosesGoOnTheMap() {
        val out = FloatArray(3)
        // Facing east (90°): 10 m ahead is 10 m east; 2 m to the right is 2 m south.
        FootageTrack.onMap(2f, 10f, 30f, 100f, 200f, 90f, out)
        assertEquals(110f, out[0], 0.001f)
        assertEquals(198f, out[1], 0.001f)
        assertEquals(120f, out[2], 0.001f)
        // Facing north: unchanged; headings wrap.
        FootageTrack.onMap(1f, 1f, -30f, 0f, 0f, 0f, out)
        assertEquals(1f, out[0], 0.001f)
        assertEquals(1f, out[1], 0.001f)
        assertEquals(330f, out[2], 0.001f)
    }

    @Test fun trackKnowsOnlyWhatWasRead() {
        val t = app.kite.probe.domain.usecase.FootageTrack()
        org.junit.Assert.assertFalse(t.covers(0f))
        val m = app.kite.probe.domain.usecase.FootageMotion()
        t.add(m, 0f); t.add(m, 1f)
        org.junit.Assert.assertTrue(t.covers(0.5f))
        org.junit.Assert.assertTrue("a frame or two past the last row", t.covers(1.2f))
        org.junit.Assert.assertFalse("past the reading: not known", t.covers(5f))
        org.junit.Assert.assertEquals(1f, t.readToSec(), 0f)
    }
}
