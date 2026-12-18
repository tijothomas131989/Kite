package app.kite.probe.domain

import app.kite.probe.domain.model.AreaKind
import app.kite.probe.domain.model.Areas
import app.kite.probe.domain.model.Buildings
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.Places
import app.kite.probe.domain.model.RoadClass
import app.kite.probe.domain.model.Roads
import app.kite.probe.domain.model.Waterways
import app.kite.probe.domain.usecase.ChaseCamera
import app.kite.probe.domain.usecase.DisplayList
import app.kite.probe.domain.usecase.LocalProjection
import app.kite.probe.domain.usecase.RoadSnap
import app.kite.probe.domain.usecase.WorldIndex
import app.kite.probe.domain.usecase.WorldScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The world view's camera and scene (D76), on a small made-up map: one road north, a house, a field. */
class WorldSceneTest {
    private fun pack(): MapPack {
        val lat0 = 9.59; val lon0 = 76.52
        val proj = LocalProjection(lat0, lon0)
        // Road: (0, -500) → (0, 500), going north. Second road crosses east-west at y = 200.
        val roads = Roads(
            2, intArrayOf(0, 2, 4), floatArrayOf(0f, -500f, 0f, 500f, -300f, 200f, 300f, 200f),
            cls = byteArrayOf(RoadClass.SECONDARY.toByte(), RoadClass.RESIDENTIAL.toByte()),
            flags = byteArrayOf(0, 0), widthDm = intArrayOf(80, 0), lanes = byteArrayOf(2, 0),
            maxSpeed = byteArrayOf(50, 0), name = intArrayOf(1, 0),
        )
        // A 10 m × 10 m house east of the road, 30 m ahead.
        val buildings = Buildings(
            1, intArrayOf(0, 4), floatArrayOf(12f, 30f, 22f, 30f, 22f, 40f, 12f, 40f),
            heightDm = intArrayOf(0), levels = byteArrayOf(0), kind = byteArrayOf(0),
        )
        val areas = Areas(1, intArrayOf(0, 4), floatArrayOf(-200f, -200f, -20f, -200f, -20f, 200f, -200f, 200f), byteArrayOf(AreaKind.FARMLAND.toByte()), intArrayOf(0))
        return MapPack(
            "Test", "2026-12-18", "© OpenStreetMap", lat0, lon0,
            proj.lat(-1000f), proj.lon(-1000f), proj.lat(1000f), proj.lon(1000f),
            arrayOf("", "MC Road"), roads, buildings, areas,
            Waterways(0, intArrayOf(0), FloatArray(0), ByteArray(0), IntArray(0)),
            Places(0, FloatArray(0), FloatArray(0), ByteArray(0), IntArray(0)), null,
        )
    }

    @Test fun cameraPutsTheHorizonAndTheCarWhereAsked() {
        val cam = ChaseCamera()
        cam.aim(0f, 0f, 0f, 1000f, 600f, horizonFrac = 0.3f, carFrac = 0.6f)
        val out = FloatArray(2)
        assertTrue(cam.project(0f, 0f, 0f, out))
        assertEquals(500f, out[0], 0.5f)
        assertEquals(360f, out[1], 0.5f)
        assertEquals(180f, cam.horizonY, 0.01f)
        // Very far ahead on the ground: just under the horizon, in the middle.
        assertTrue(cam.project(0f, 100_000f, 0f, out))
        assertEquals(500f, out[0], 0.5f)
        assertEquals(180f, out[1], 1f)
        // Behind the camera: not drawn.
        assertFalse(cam.project(0f, -50f, 0f, out))
        // East is to the right when heading north, and to the left when heading south.
        cam.project(5f, 20f, 0f, out); assertTrue(out[0] > 500f)
        cam.aim(0f, 0f, 180f, 1000f, 600f)
        cam.project(5f, -20f, 0f, out); assertTrue(out[0] < 500f)
    }

    @Test fun displayListStopsWhenFullInsteadOfCrashing() {
        val dl = DisplayList(maxPoints = 8, maxPolygons = 4)
        val tri = floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f)
        dl.add(tri, 3, 1); dl.add(tri, 3, 2)
        assertEquals(2, dl.count)
        dl.add(tri, 3, 3)
        assertEquals(2, dl.count)
        assertTrue(dl.full)
        dl.clear()
        assertEquals(0, dl.count)
        assertFalse(dl.full)
    }

    @Test fun snapFindsTheRoadThatRunsTheCarsWay() {
        val index = WorldIndex(pack())
        val snap = RoadSnap()
        // Near the crossing, heading north: the north road, not the cross road.
        assertTrue(snap.find(index, 3f, 198f, 0f))
        assertEquals(0, snap.road)
        assertEquals(1, snap.sign)
        assertEquals(698f, snap.along, 0.5f)
        // Heading east at the same place: the cross road.
        assertTrue(snap.find(index, 3f, 198f, 90f))
        assertEquals(1, snap.road)
        // Heading south on the north road: against its point order.
        assertTrue(snap.find(index, 3f, 0f, 180f))
        assertEquals(-1, snap.sign)
        // Far from every road: nothing.
        assertFalse(snap.find(index, 150f, -400f, 0f))
    }

    @Test fun carKeepsLeftOnATwoWayRoad() {
        val scene = WorldScene(WorldIndex(pack()))
        scene.place(0.5f, 0f, 0f)
        // 8 m road, two-way: the car sits 1.9 m left (west) of the middle, facing north.
        assertEquals(-1.9f, scene.carX, 0.01f)
        assertEquals(0f, scene.carHeading, 0.01f)
        assertEquals(50, scene.speedLimit)
        assertEquals("MC Road", scene.roadName)
        // Heading south: still on the left, which is now east.
        scene.place(0.5f, 0f, 180f)
        assertEquals(1.9f, scene.carX, 0.01f)
        assertEquals(180f, scene.carHeading, 0.01f)
    }

    @Test fun sceneDrawsGroundRoadsHouseAndCarWithinTheScreen() {
        val scene = WorldScene(WorldIndex(pack()))
        scene.place(0f, 0f, 0f)
        scene.build(1280f, 800f)
        val dl = scene.out
        assertFalse(dl.full)
        assertTrue("polygons: ${dl.count}", dl.count > 20)
        for (k in 0 until dl.start[dl.count] * 2) assertTrue("point $k is a number", dl.xy[k].isFinite())
        // Something is drawn in the house's place (east of the road, ahead): its wall colour is one of the palette's.
        val walls = scene.colors.walls.map { it and 0x00FFFFFF }
        var house = false
        for (i in 0 until dl.count) {
            val c = dl.color[i] and 0x00FFFFFF
            if (walls.any { w -> close(w, c) }) house = true
        }
        assertTrue("a house wall is drawn", house)
        // The same pose twice gives the same picture (trees never jump).
        val first = dl.color.copyOf(dl.count)
        scene.build(1280f, 800f)
        assertTrue(first.contentEquals(dl.color.copyOf(dl.count)))
    }

    @Test fun shadeAndMixKeepAlpha() {
        assertEquals(0x80000000.toInt(), WorldScene.shade(0x80FFFFFF.toInt(), 0f))
        assertEquals(0xFFFFFFFF.toInt(), WorldScene.mix(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 1f))
        assertEquals(0x40102030, WorldScene.mix(0x40102030, 0xFFFFFFFF.toInt(), 0f))
        assertEquals(-10f, WorldScene.turn(5f, 355f), 1e-4f)
        assertEquals(20f, WorldScene.turn(350f, 10f), 1e-4f)
    }

    /** Wall colours are shaded and fogged: compare by hue roughly. */
    private fun close(a: Int, b: Int): Boolean {
        val ar = a shr 16 and 0xFF; val ag = a shr 8 and 0xFF; val ab = a and 0xFF
        val br = b shr 16 and 0xFF; val bg = b shr 8 and 0xFF; val bb = b and 0xFF
        if (br == 0 || ar == 0) return false
        val k = br.toFloat() / ar
        return k in 0.6f..1.05f && kotlin.math.abs(ag * k - bg) < 8 && kotlin.math.abs(ab * k - bb) < 8
    }
}
