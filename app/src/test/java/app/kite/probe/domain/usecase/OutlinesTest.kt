package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.AlignPicture
import app.kite.probe.domain.model.AlignPin
import app.kite.probe.domain.model.CameraAlignment
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OutlinesTest {
    private val start = ManualAlign.initial()

    /** The pixel of camera [i]'s own 640×360 picture the views paint [place] with; null when they cannot. */
    private fun painted(a: CameraAlignment, i: Int, place: Point3): PicturePoint? {
        val out = FloatArray(3)
        if (!ManualAlign.lookup(ManualAlign.rig(a), i, place.x, place.y, place.z, out)) return null
        return PicturePoint(out[0] - QuadRig.CAMS[i].offX, out[1] - QuadRig.CAMS[i].offY)
    }

    private fun assertPixel(want: PicturePoint, got: PicturePoint?, within: Float, what: String) {
        assertNotNull("$what: seen", got)
        val off = hypot(want.u - got!!.u, want.v - got.v)
        assertTrue("$what: $off px off", off <= within)
    }

    /** Camera [i]'s outline dot [h] put at [place], as a finger dragging it does. */
    private fun put(a: CameraAlignment, i: Int, h: Int, place: Point3): CameraAlignment {
        val line = Outlines.of(i, a.picture)
        val at = line.handles[h]
        val k = line.pinOf(a.pins[i], h)
        val pin = AlignPin(place.x, place.y, place.z, at.u, at.v)
        return a.withPins(i, if (k < 0) a.pins[i] + pin else a.pins[i].mapIndexed { n, p -> if (n == k) pin else p })
    }

    private fun placeOf(a: CameraAlignment, i: Int, at: PicturePoint): Point3 {
        val place = ManualAlign.placeOf(ManualAlign.rig(a), i, at.u, at.v)
        assertNotNull("camera $i pixel ${at.u}, ${at.v} lands somewhere", place)
        return place!!
    }

    @Test
    fun everyCameraHasAnOutlineOfItsOwnPictureWithEightDots() {
        for (picture in AlignPicture.entries) {
            val a = start.copy(picture = picture)
            for (i in 0 until ManualAlign.CAMERAS) {
                val line = Outlines.of(i, picture)
                assertEquals(Outlines.HANDLES, line.handles.size)
                assertTrue("camera $i $picture: an edge", line.edge.size > 40)
                for (p in line.edge + line.handles) {
                    assertTrue("inside the picture", p.u in 0f..640f && p.v in 0f..360f)
                    val place = placeOf(a, i, p)
                    assertTrue("no higher than the views show", place.z <= Outlines.TOP_M + 0.01f)
                    assertPixel(p, painted(a, i, place), 1f, "camera $i $picture")
                }
            }
        }
    }

    @Test
    fun theOutlineRunsMuchFartherThanTheRoadBox() {
        // The owner's report: the outline covered only a small area inside the picture.
        for (i in 0 until ManualAlign.CAMERAS) {
            val places = Outlines.of(i, AlignPicture.CORRECTED).edge.map { placeOf(start, i, it) }
            val box = ManualAlign.DEFAULTS[i]
            val width = places.maxOf { it.x } - places.minOf { it.x }
            val length = places.maxOf { it.y } - places.minOf { it.y }
            val boxWidth = box.maxOf { it.x } - box.minOf { it.x }
            val boxLength = box.maxOf { it.y } - box.minOf { it.y }
            assertTrue("camera $i: $width × $length against $boxWidth × $boxLength", width * length > 2f * boxWidth * boxLength)
        }
    }

    @Test
    fun aMovedOutlineDotTakesItsPieceOfPictureWithIt() {
        for (picture in AlignPicture.entries) {
            for (i in 0 until ManualAlign.CAMERAS) {
                var a = start.copy(picture = picture)
                // The bottom middle: on the road, near the car.
                val from = placeOf(a, i, Outlines.of(i, picture).handles[5])
                val out = if (i == 0) Point3(0f, 1f, 0f) else if (i == 1) Point3(0f, -1f, 0f) else if (i == 2) Point3(-1f, 0f, 0f) else Point3(1f, 0f, 0f)
                val to = from + out * 0.15f
                a = put(a, i, 5, Point3(to.x, to.y, 0f))
                assertNull("camera $i $picture: taken", ManualAlign.problem(a, i))
                assertPixel(Outlines.of(i, picture).handles[5], painted(a, i, Point3(to.x, to.y, 0f)), 0.6f, "camera $i $picture")
                assertEquals(0, Outlines.of(i, picture).pinOf(a.pins[i], 5))
                assertEquals(-1, Outlines.of(i, picture).pinOf(a.pins[i], 1))
            }
        }
    }

    @Test
    fun aDotCanPullTheSideCameraHigherThanItsPictureWent() {
        // The owner's report: "The left camera does not see that spot" when moving a dot up.
        val line = Outlines.of(2, AlignPicture.CORRECTED)
        val top = placeOf(start, 2, line.handles[1])
        val higher = Point3(top.x * 1.15f, top.y, Bowl.height(top.x * 1.15f, top.y))
        assertTrue("higher up the wall", higher.z > top.z + 0.3f)
        assertNull("the picture did not reach there", painted(start, 2, higher))
        val a = put(start, 2, 1, higher)
        assertNull(ManualAlign.problem(a, 2))
        assertPixel(line.handles[1], painted(a, 2, higher), 0.8f, "now it does")
        // And a finger can take it from there again.
        assertPixel(line.handles[1], painted(a, 2, placeOf(a, 2, line.handles[1])), 1f, "found again")
    }

    @Test
    fun theOutlineFollowsTheBend() {
        var a = start
        val pin = ManualAlign.pinAt(a, 0, 0.4f, 3.2f, 0f)!!
        a = a.withPins(0, listOf(pin.copy(x = 0.65f, y = 3.4f)))
        assertNull(ManualAlign.problem(a, 0))
        val line = Outlines.of(0, AlignPicture.CORRECTED)
        for (p in line.handles) assertPixel(p, painted(a, 0, placeOf(a, 0, p)), 1f, "bent ${p.u}, ${p.v}")
    }

    @Test
    fun aDotBehindOurCarIsRefused() {
        val a = put(start, 3, 5, Point3(-1.2f, 0.5f, 0f))
        assertEquals(ManualAlign.DotProblem.UNSEEN, ManualAlign.problem(a, 3))
    }

    @Test
    fun eachRoadBoxLiesWhereTheViewsShowItsOwnCamera() {
        for (i in 0 until ManualAlign.CAMERAS) {
            for (p in ManualAlign.DEFAULTS[i]) assertEquals("dot ${p.x}, ${p.y}", i, Bowl.painter(p.x, p.y))
        }
        // Past the join from the front right corner, the right camera paints.
        assertEquals(0, Bowl.painter(1.0f, 4.0f))
        assertEquals(3, Bowl.painter(3.0f, 2.5f))
        assertEquals(2, Bowl.painter(-3.0f, 0f))
        assertEquals(1, Bowl.painter(0f, -5f))
    }
}
