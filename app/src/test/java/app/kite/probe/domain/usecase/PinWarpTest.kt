package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.AlignPicture
import app.kite.probe.domain.model.AlignPin
import app.kite.probe.domain.model.CameraAlignment
import app.kite.probe.domain.model.RoadPoint
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinWarpTest {
    private val start = ManualAlign.initial()

    /** The pixel camera [i] paints a place with. */
    private fun painted(a: CameraAlignment, i: Int, place: Point3): Pair<Float, Float> {
        val out = FloatArray(3)
        assertTrue("seen", ManualAlign.lookup(ManualAlign.rig(a), i, place.x, place.y, place.z, out))
        return out[0] to out[1]
    }

    private fun assertSame(expected: Pair<Float, Float>, actual: Pair<Float, Float>, within: Float, what: String) {
        val off = hypot(expected.first - actual.first, expected.second - actual.second)
        assertTrue("$what: $off px off", off <= within)
    }

    private fun add(a: CameraAlignment, i: Int, x: Float, y: Float, z: Float = 0f): CameraAlignment {
        val pin = ManualAlign.pinAt(a, i, x, y, z)
        assertNotNull("a dot at $x, $y", pin)
        val next = a.withPins(i, a.pins[i] + pin!!)
        assertNull(ManualAlign.problem(next, i))
        return next
    }

    private fun move(a: CameraAlignment, i: Int, k: Int, x: Float, y: Float): CameraAlignment {
        val next = a.withPins(i, a.pins[i].mapIndexed { n, p -> if (n == k) p.copy(x = x, y = y) else p })
        assertNull("the move is taken", ManualAlign.problem(next, i))
        return next
    }

    /** The pixel a dot holds, in the 1280×720 frame. */
    private fun held(pin: AlignPin, i: Int) = QuadRig.CAMS[i].let { (pin.u + it.offX) to (pin.v + it.offY) }

    private val places = listOf(Point3(-1.5f, 3.0f, 0f), Point3(0f, 3.5f, 0f), Point3(1.5f, 3.0f, 0f), Point3(0f, 6f, 0.05f), Point3(1f, 2.4f, 0f))

    @Test
    fun addingADotChangesNothing() {
        var a = start
        val before = places.map { painted(a, 0, it) }
        a = add(a, 0, 0.3f, 3.2f)
        places.forEachIndexed { n, p -> assertSame(before[n], painted(a, 0, p), 0.05f, "place $n") }
        // Nor after another dot was moved.
        a = move(a, 0, 0, 0.5f, 3.3f)
        val bent = places.map { painted(a, 0, it) }
        a = add(a, 0, -1.2f, 3.0f)
        places.forEachIndexed { n, p -> assertSame(bent[n], painted(a, 0, p), 0.6f, "place $n after a second dot") }
    }

    @Test
    fun aMovedDotTakesItsPieceOfPictureAndTheOthersStayPut() {
        for (picture in listOf(AlignPicture.CORRECTED, AlignPicture.FISHEYE)) {
            var a = start.copy(picture = picture)
            a = add(a, 0, -1.2f, 3.0f)
            a = add(a, 0, 0f, 3.2f)
            a = add(a, 0, 1.2f, 3.0f)
            a = move(a, 0, 0, -1.35f, 3.05f)
            a = move(a, 0, 1, 0.12f, 3.2f)
            val corners = ManualAlign.DEFAULTS[0].map { Point3(it.x, it.y, 0f) }
            val cornersAt = corners.map { painted(start.copy(picture = picture), 0, it) }
            // The third dot moves: the first two, and the corners, show what they showed.
            val moved = move(a, 0, 2, 1.45f, 2.95f)
            for (k in 0..2) {
                val pin = moved.pins[0][k]
                assertSame(held(pin, 0), painted(moved, 0, Point3(pin.x, pin.y, pin.z)), 0.6f, "$picture dot $k")
            }
            corners.forEachIndexed { n, p -> assertSame(cornersAt[n], painted(moved, 0, p), 0.6f, "$picture corner $n") }
        }
    }

    @Test
    fun dotsStayPutWhenACornerDotMoves() {
        var a = add(start, 0, 0f, 3.2f)
        a = move(a, 0, 0, 0.2f, 3.2f)
        val pin = a.pins[0][0]
        val quad = ManualAlign.move(a.quads[0], 0, -0.2f, 0.3f)
        val next = a.withQuad(0, quad)
        assertNull(ManualAlign.problem(next, 0))
        assertEquals("the dot's own place is as it was", pin, next.pins[0][0])
        assertSame(held(pin, 0), painted(next, 0, Point3(pin.x, pin.y, pin.z)), 0.6f, "the dot")
    }

    @Test
    fun aDotOnlyBendsItsOwnCameraAndItsOwnSurroundings() {
        var a = add(start, 0, 1.5f, 3.0f)
        a = move(a, 0, 0, 1.7f, 3.0f)
        for (i in 1..3) {
            val road = ManualAlign.DEFAULTS[i][0]
            assertSame(painted(start, i, Point3(road.x, road.y, 0f)), painted(a, i, Point3(road.x, road.y, 0f)), 0.001f, "camera $i")
        }
        // Far in the picture from the dot (the other side of the road).
        assertSame(painted(start, 0, Point3(-2.0f, 2.6f, 0f)), painted(a, 0, Point3(-2.0f, 2.6f, 0f)), 1.5f, "far side")
    }

    @Test
    fun aDotOnTheWallHoldsThere() {
        val place = Point3(0.4f, 5.9f, Bowl.height(0.4f, 5.9f))
        assertTrue(place.z > 0.1f)
        var a = add(start, 0, place.x, place.y, place.z)
        a = move(a, 0, 0, 0.55f, 5.9f)
        val pin = a.pins[0][0]
        assertSame(held(pin, 0), painted(a, 0, Point3(pin.x, pin.y, pin.z)), 0.6f, "the wall dot")
    }

    @Test
    fun refusesAFoldACloseDotAndAPlaceNotSeen() {
        var a = add(start, 0, -0.5f, 3.2f)
        a = add(a, 0, 0.5f, 3.2f)
        // The two swapped over: the picture between them would turn back to front.
        val folded = a.withPins(0, listOf(a.pins[0][0].copy(x = 0.5f), a.pins[0][1].copy(x = -0.5f)))
        assertEquals(ManualAlign.DotProblem.FOLD, ManualAlign.problem(folded, 0))
        val onTop = a.withPins(0, listOf(a.pins[0][0], a.pins[0][1].copy(x = -0.5f, y = 3.2f)))
        assertEquals(ManualAlign.DotProblem.CLOSE, ManualAlign.problem(onTop, 0))
        val behind = a.withPins(0, listOf(a.pins[0][0], a.pins[0][1].copy(x = 0f, y = -4f)))
        assertEquals(ManualAlign.DotProblem.UNSEEN, ManualAlign.problem(behind, 0))
        assertNull(ManualAlign.pinAt(a, 0, 0f, -4f, 0f))
    }

    @Test
    fun manyDotsAllHold() {
        var a = start
        val spots = listOf(
            RoadPoint(-1.8f, 3.6f), RoadPoint(-0.6f, 3.6f), RoadPoint(0.6f, 3.6f), RoadPoint(1.8f, 3.6f),
            RoadPoint(-1.2f, 2.8f), RoadPoint(0f, 2.8f), RoadPoint(1.2f, 2.8f), RoadPoint(0f, 4.5f),
        )
        spots.forEach { a = add(a, 0, it.x, it.y) }
        // A line of dots moved the same way, one at a time.
        for (k in 0..3) a = move(a, 0, k, spots[k].x + 0.15f, spots[k].y)
        a.pins[0].forEachIndexed { k, pin -> assertSame(held(pin, 0), painted(a, 0, Point3(pin.x, pin.y, pin.z)), 0.8f, "dot $k") }
    }

    @Test
    fun savedDotsComeBackAsTheyWere() {
        val pins = listOf(AlignPin(1.2345f, -3.5f, 0.25f, 320.5f, 200.25f), AlignPin(-0.001f, 12f, 0f, 5f, 6f))
        assertEquals(pins, ManualAlign.decodePins(ManualAlign.encodePins(pins)))
        assertEquals(emptyList<AlignPin>(), ManualAlign.decodePins(""))
        assertEquals(listOf(pins[1]), ManualAlign.decodePins("x,y " + ManualAlign.encodePins(listOf(pins[1]))))
    }
}
