package app.kite.probe.domain

import app.kite.probe.domain.model.AlignPicture
import app.kite.probe.domain.model.RoadPoint
import app.kite.probe.domain.usecase.ManualAlign
import app.kite.probe.domain.usecase.QuadRig
import app.kite.probe.domain.usecase.TopView
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualAlignTest {
    private val cameras = 0 until ManualAlign.CAMERAS

    @Test
    fun everyStartingDotIsSeenByItsCamera() {
        val out = FloatArray(3)
        for (i in cameras) {
            val c = QuadRig.CAMS[i]
            assertTrue(ManualAlign.usable(ManualAlign.DEFAULTS[i]))
            for (p in ManualAlign.DEFAULTS[i]) {
                assertTrue("camera $i cannot see $p", QuadRig.project(c, p.x, p.y, 0f, out))
                assertFalse("camera $i sees $p through our car", QuadRig.blocked(c, p.x, p.y, 0f))
            }
        }
    }

    @Test
    fun unmovedDotsGiveTheAppsOwnPlacing() {
        val rig = ManualAlign.rig(ManualAlign.initial())
        val own = ManualAlign.builtIn()
        assertArrayEquals(own.d, rig.d, 1e-4f)
        assertArrayEquals(own.r, rig.r, 1e-4f)
        assertArrayEquals(own.u, rig.u, 1e-4f)
    }

    /** A dot moved: the new place shows exactly what the app's own placing shows at the starting place. */
    @Test
    fun aMovedDotCarriesItsPictureWithIt() {
        for (picture in AlignPicture.entries) {
            for (i in cameras) {
                var a = ManualAlign.initial().copy(picture = picture)
                a = a.withQuad(i, ManualAlign.move(a.quads[i], 0, 0.37f, -0.22f))
                a = a.withQuad(i, ManualAlign.move(a.quads[i], 2, -0.15f, 0.31f))
                val rig = ManualAlign.rig(a)
                val own = ManualAlign.builtIn()
                val want = FloatArray(2)
                val got = FloatArray(2)
                for (k in 0 until ManualAlign.CORNERS) {
                    val start = ManualAlign.DEFAULTS[i][k]
                    val dot = a.quads[i][k]
                    assertTrue(ManualAlign.lookup(own, i, start.x, start.y, 0f, want))
                    assertTrue(ManualAlign.lookup(rig, i, dot.x, dot.y, 0f, got))
                    assertArrayEquals("$picture camera $i dot $k", want, got, 0.05f)
                }
                // The other cameras are not touched.
                for (j in cameras) if (j != i) {
                    val p = ManualAlign.DEFAULTS[j][1]
                    assertTrue(ManualAlign.lookup(own, j, p.x, p.y, 0f, want))
                    assertTrue(ManualAlign.lookup(rig, j, p.x, p.y, 0f, got))
                    assertArrayEquals(want, got, 0.05f)
                }
            }
        }
    }

    @Test
    fun theRawPictureCannotStandUpAboveTheCamera() {
        val rig = ManualAlign.rig(ManualAlign.initial().copy(picture = AlignPicture.FISHEYE))
        assertFalse(ManualAlign.lookup(rig, 0, 0f, 5f, 2f, FloatArray(2)))
    }

    @Test
    fun aSideMovesBothItsEndsAndAHandleSitsInItsMiddle() {
        val q = ManualAlign.DEFAULTS[0]
        val middle = ManualAlign.handle(q, 4)
        assertEquals(0f, middle.x, 1e-6f)
        assertEquals(4.0f, middle.y, 1e-6f)
        val moved = ManualAlign.move(q, 4, 0.1f, 0.2f)
        assertEquals(RoadPoint(q[0].x + 0.1f, q[0].y + 0.2f), moved[0])
        assertEquals(RoadPoint(q[1].x + 0.1f, q[1].y + 0.2f), moved[1])
        assertEquals(q[2], moved[2])
        assertEquals(q[3], moved[3])
    }

    @Test
    fun aMoveThatWouldFoldThePictureIsRefused() {
        val q = ManualAlign.DEFAULTS[0]
        assertEquals(q, ManualAlign.move(q, 0, 6f, 0f))
        assertEquals(q, ManualAlign.move(q, 0, 0f, -4f))
        // Mirrored: the same points the other way round.
        assertFalse(ManualAlign.usable(listOf(q[1], q[0], q[3], q[2])))
    }

    @Test
    fun dotsAreSavedAndReadBack() {
        val q = ManualAlign.move(ManualAlign.DEFAULTS[3], 1, 0.001f, -0.0123f)
        val back = ManualAlign.decode(ManualAlign.encode(q))!!
        for (k in 0 until 4) {
            assertEquals(q[k].x, back[k].x, 1e-4f)
            assertEquals(q[k].y, back[k].y, 1e-4f)
        }
        assertNull(ManualAlign.decode("1,2 3,4"))
        assertNull(ManualAlign.decode("nonsense"))
    }

    @Test
    fun theTopViewMapsScreenAndRoadBothWays() {
        val v = TopView.fitting(800f, 600f)
        assertEquals(400f, v.screenX(0f, 800f), 1e-3f)
        assertTrue("front is up", v.screenY(3f, 600f) < 300f)
        assertEquals(2.5f, v.roadX(v.screenX(2.5f, 800f), 800f), 1e-4f)
        assertEquals(-4f, v.roadY(v.screenY(-4f, 600f), 600f), 1e-4f)
        // Zooming keeps the road under the fingers where it is.
        val z = v.zoomed(3f, 100f, 150f, 800f, 600f)
        assertEquals(v.roadX(100f, 800f), z.roadX(100f, 800f), 1e-4f)
        assertEquals(v.roadY(150f, 600f), z.roadY(150f, 600f), 1e-4f)
    }
}
