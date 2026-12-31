package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.RoadPoint
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AlignOrbitTest {
    private val w = 1000f
    private val h = 600f

    @Test
    fun theBowlIsFlatNearTheCarAndRisesFarOut() {
        assertEquals(0f, Bowl.height(0f, 0f), 0f)
        assertEquals(0f, Bowl.height(0f, QuadRig.BODY_Y + SurroundShape.FLAT_M), 1e-4f)
        assertEquals(SurroundShape.BOWL_RISE * 4f, Bowl.height(0f, QuadRig.BODY_Y + SurroundShape.FLAT_M + 2f), 1e-4f)
        assertEquals(Bowl.height(0f, 7f), Bowl.height(0f, -7f), 1e-5f)
    }

    @Test
    fun aDotComesBackFromWhereItIsDrawn() {
        val view = OrbitView(azimuth = 30f, elevation = 50f, distance = 9f, y = 2f)
        val lens = view.pinhole(w, h)
        for (camera in 0 until ManualAlign.CAMERAS) {
            for (road in ManualAlign.DEFAULTS[camera]) {
                val shown = Bowl.shownAt(camera, road)
                val screen = lens.project(shown, w, h)
                assertNotNull("camera $camera $road", screen)
                // The same dot, found again from the screen position (when nothing of the bowl is before it).
                val on = Bowl.hit(lens.eye, lens.ray(screen!!.x, screen.y, w, h))
                assertNotNull(on)
                val back = Bowl.roadUnder(camera, on!!)
                assertNotNull(back)
                assertEquals(road.x, back!!.x, 0.01f)
                assertEquals(road.y, back.y, 0.01f)
            }
        }
    }

    @Test
    fun aFarDotIsOnTheWallOnTheLineFromItsCamera() {
        val road = RoadPoint(0f, 9f)
        val shown = Bowl.shownAt(0, road)
        assertTrue("on the wall", shown.z > 0.05f && shown.y < road.y)
        assertEquals(Bowl.height(shown.x, shown.y), shown.z, 1e-3f)
        val back = Bowl.roadUnder(0, shown)!!
        assertEquals(road.x, back.x, 0.02f)
        assertEquals(road.y, back.y, 0.02f)
        // Higher than the camera there is no road.
        assertNull(Bowl.roadUnder(0, Point3(0f, 8f, 3f)))
    }

    @Test
    fun theViewLooksAtItsTarget() {
        for (azimuth in listOf(0f, 90f, 200f, 315f)) {
            val view = OrbitView(azimuth, 40f, 8f, 1f, -2f)
            val at = view.pinhole(w, h).project(Point3(1f, -2f, 0f), w, h)!!
            assertEquals(w / 2, at.x, 0.01f)
            assertEquals(h / 2, at.y, 0.01f)
        }
        // From behind the car, the right of the car is on the right of the screen and ahead is up.
        val lens = OrbitView().pinhole(w, h)
        assertTrue(lens.project(Point3(1f, 0f, 0f), w, h)!!.x > w / 2)
        assertTrue(lens.project(Point3(0f, 1f, 0f), w, h)!!.y < h / 2)
    }

    @Test
    fun arrowsFollowTheCarsAxesAsSeen() {
        val up = 0 to 1
        val right = 1 to 0
        fun arrow(azimuth: Float, key: Pair<Int, Int>) = OrbitView(azimuth = azimuth).arrow(key.first, key.second).let { it.x to it.y }
        assertEquals(0f to 1f, arrow(10f, up))
        assertEquals(1f to 0f, arrow(10f, right))
        // Looking to the car's right: up goes right, right goes back.
        assertEquals(1f to 0f, arrow(95f, up))
        assertEquals(0f to -1f, arrow(95f, right))
        assertEquals(0f to -1f, arrow(180f, up))
        assertEquals(-1f to 0f, arrow(270f, up))
        assertEquals(0f to 1f, arrow(350f, up))
    }

    @Test
    fun theViewStaysInItsLimits() {
        var v = OrbitView()
        repeat(20) { v = v.turned(0f, 600f, w, h).zoomed(0.5f) }
        assertEquals(OrbitView.MAX_ELEVATION, v.elevation, 0f)
        assertEquals(OrbitView.MAX_DISTANCE, v.distance, 0f)
        repeat(20) { v = v.turned(300f, -600f, w, h).zoomed(2f) }
        assertEquals(OrbitView.MIN_ELEVATION, v.elevation, 0f)
        assertEquals(OrbitView.MIN_DISTANCE, v.distance, 0f)
        assertTrue(v.azimuth >= 0f && v.azimuth < 360f)
    }

    @Test
    fun theCloseUpAimsAtTheDot() {
        val base = OrbitView.facing(2, ManualAlign.DEFAULTS[2]).pinhole(w, h)
        val dot = Bowl.shownAt(2, ManualAlign.DEFAULTS[2][0])
        val near = base.closeUp(dot, 0.4f)
        val at = near.project(dot, 360f, 360f)!!
        assertEquals(180f, at.x, 0.1f)
        assertEquals(180f, at.y, 0.1f)
        // 40 cm across at the dot, so 10 cm towards our car is a quarter of the picture away.
        val beside = near.project(dot + near.right * 0.1f, 360f, 360f)!!
        assertEquals(90f, abs(beside.x - at.x), 2f)
        assertEquals(0f, near.right.z, 1e-6f)
    }

    @Test
    fun everyCameraCanBeFaced() {
        for (camera in 0 until ManualAlign.CAMERAS) {
            val view = OrbitView.facing(camera, ManualAlign.DEFAULTS[camera])
            val lens = view.pinhole(w, h)
            for (road in ManualAlign.DEFAULTS[camera]) {
                val at = lens.project(Bowl.shownAt(camera, road), w, h)!!
                assertTrue("camera $camera dot $road at $at", at.x in 0f..w && at.y in 0f..h)
            }
        }
    }
}
