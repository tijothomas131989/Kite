package app.kite.probe.domain

import app.kite.probe.domain.usecase.KWorld
import app.kite.probe.domain.usecase.WorldGrid
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.random.Random

/** The measured world grid and its `.kworld` file (REALITY-PLAN V3.3). */
class WorldGridTest {
    private fun cell(g: WorldGrid, x: Float, y: Float): Pair<WorldGrid.Packed, Int> {
        val cx = Math.floorDiv(kotlin.math.floor(x / WorldGrid.CELL).toInt(), 1)
        val cy = kotlin.math.floor(y / WorldGrid.CELL).toInt()
        val p = g.tiles().getValue(WorldGrid.key(Math.floorDiv(cx, WorldGrid.TILE), Math.floorDiv(cy, WorldGrid.TILE)))
        return p to Math.floorMod(cy, WorldGrid.TILE) * WorldGrid.TILE + Math.floorMod(cx, WorldGrid.TILE)
    }

    @Test fun roadColourIsTheNearViewsMostly() {
        val g = WorldGrid()
        g.addPoint(1.05f, 2.05f, 0f, 200, 100, 50, seenFrom = 1f)
        g.addPoint(1.05f, 2.05f, 0.05f, 0, 0, 0, seenFrom = 12f) // far view, counts little
        g.finish()
        val (p, i) = cell(g, 1.05f, 2.05f)
        val r = p.ground[i * 4].toInt() and 0xFF
        assertTrue("red $r", r in 170..200)
        assertTrue((p.ground[i * 4 + 3].toInt() and 0xFF) > 0)
        assertEquals(0, p.heightCm[i].toInt())
    }

    /** D117: within NEAR_RANGE every view's colour counts alike, so no key moment's nearest band wins. */
    @Test fun nearViewsCountAlikeForTheColour() {
        val g = WorldGrid()
        g.addPoint(1.05f, 2.05f, 0f, 200, 200, 200, seenFrom = 1f)
        g.addPoint(1.05f, 2.05f, 0f, 100, 100, 100, seenFrom = 3.5f)
        g.finish()
        val (p, i) = cell(g, 1.05f, 2.05f)
        assertEquals(150, p.ground[i * 4].toInt() and 0xFF)
    }

    /** D117: road beside our car (its shade) hardly counts for the colour, and not at all for how sure. */
    @Test fun aSmallShareHardlyColoursTheRoad() {
        val g = WorldGrid()
        repeat(50) { g.addPoint(1.05f, 2.05f, 0f, 20, 20, 20, seenFrom = 2f, share = 0.02f) }
        repeat(10) { g.addPoint(1.05f, 2.05f, 0f, 120, 120, 120, seenFrom = 2f) }
        val a = WorldGrid(); a.addPoint(5.05f, 5.05f, 0f, 90, 90, 90, seenFrom = 1f, share = 0.02f)
        val b = WorldGrid(); b.addPoint(5.05f, 5.05f, 0f, 90, 90, 90, seenFrom = 1f)
        g.finish(); a.finish(); b.finish()
        val (p, i) = cell(g, 1.05f, 2.05f)
        val v = p.ground[i * 4].toInt() and 0xFF
        assertTrue("road $v", v in 105..120)
        val (pa, ia) = cell(a, 5.05f, 5.05f); val (pb, ib) = cell(b, 5.05f, 5.05f)
        assertEquals(90, pa.ground[ia * 4].toInt() and 0xFF)
        assertEquals(pb.ground[ib * 4 + 3], pa.ground[ia * 4 + 3])
    }

    @Test fun aCarStandsOnTheRoad() {
        val g = WorldGrid()
        val r = Random(1)
        repeat(60) { g.addPoint(-3.33f, -7.77f, 0.3f + r.nextFloat() * 1.2f, 180, 20, 20, seenFrom = 3f) }
        g.addPoint(-3.33f, -7.77f, 0f, 90, 90, 90, seenFrom = 3f)
        g.finish()
        val (p, i) = cell(g, -3.33f, -7.77f)
        val h = p.heightCm[i] / 100f
        assertTrue("height $h", h in 0.9f..1.6f)
        val s = p.side[i].toInt() and 0xFFFF
        assertTrue(WorldGrid.r565(s) > 160 && WorldGrid.g565(s) < 40)
    }

    @Test fun aFewStrayPointsAreNotAThing() {
        val g = WorldGrid()
        repeat(5) { g.addPoint(0.5f, 0.5f, 1f, 255, 255, 255, 2f) }
        repeat(50) { g.addPoint(0.6f, 0.5f, 1f, 255, 255, 255, 2f) }
        repeat(400) { g.addPoint(0.6f, 0.5f, 0f, 60, 60, 60, 0.2f) } // road seen plainly there
        g.finish()
        assertEquals(0, cell(g, 0.5f, 0.5f).let { (p, i) -> p.heightCm[i].toInt() })
        assertEquals(0, cell(g, 0.6f, 0.5f).let { (p, i) -> p.heightCm[i].toInt() })
    }

    @Test fun whereOurCarStoodNothingStands() {
        val g = WorldGrid()
        // A depth slip makes "a thing" 1 m ahead of the car's centre, and a real one 3 m to its side.
        repeat(60) { g.addPoint(0.05f, 1.05f, 0.8f, 200, 200, 200, 2f); g.addPoint(3.05f, 0.05f, 0.8f, 200, 200, 200, 2f) }
        g.drove(0f, 0f, 0f)
        g.finish()
        assertEquals(WorldGrid.DRIVEN, cell(g, 0.05f, 1.05f).let { (p, i) -> p.heightCm[i] })
        assertTrue(cell(g, 3.05f, 0.05f).let { (p, i) -> p.heightCm[i] > 0 })
        // Turned 90°: the car's long side now lies along x.
        val t = WorldGrid()
        repeat(60) { t.addPoint(1.55f, 0.05f, 0.8f, 9, 9, 9, 2f); t.addPoint(0.05f, 1.55f, 0.8f, 9, 9, 9, 2f) }
        t.drove(0f, 0f, 90f)
        t.finish()
        assertEquals(WorldGrid.DRIVEN, cell(t, 1.55f, 0.05f).let { (p, i) -> p.heightCm[i] })
        assertTrue(cell(t, 0.05f, 1.55f).let { (p, i) -> p.heightCm[i] > 0 })
    }

    @Test fun drivenStaysFreeWhenATileIsReopened() {
        val g = WorldGrid()
        g.drove(0f, 0f, 0f)
        g.retireFar(500f, 500f, 30f)
        repeat(60) { g.addPoint(0.05f, 0.55f, 0.8f, 9, 9, 9, 2f) }
        g.finish()
        assertEquals(WorldGrid.DRIVEN, cell(g, 0.05f, 0.55f).let { (p, i) -> p.heightCm[i] })
    }

    @Test fun tilesLeftBehindArePackedAndReopened() {
        val g = WorldGrid()
        g.addPoint(0.05f, 0.05f, 0f, 10, 20, 30, 1f)
        g.addPoint(100f, 100f, 0f, 10, 20, 30, 1f)
        assertEquals(2, g.accTiles)
        assertEquals(1, g.retireFar(100f, 100f, 20f))
        assertEquals(1, g.packedTiles)
        g.addPoint(0.15f, 0.05f, 0f, 10, 20, 30, 1f) // the car came back
        assertEquals(0, g.packedTiles)
        g.finish()
        val (p, i) = cell(g, 0.05f, 0.05f)
        assertEquals(20, p.ground[i * 4 + 1].toInt() and 0xFF)
    }

    private fun sample(): KWorld.World {
        val g = WorldGrid()
        val r = Random(7)
        repeat(3000) {
            val x = r.nextFloat() * 30f - 15f; val y = r.nextFloat() * 30f - 15f
            g.addPoint(x, y, if (r.nextFloat() < 0.3f) 0.5f + r.nextFloat() else 0f, r.nextInt(256), r.nextInt(256), r.nextInt(256), r.nextFloat() * 8f)
        }
        repeat(40) { g.addPoint(2.05f, 3.05f, 1.2f, 50, 60, 200, 1f) }
        g.finish()
        val sky = KWorld.Sky(8, 2, ByteArray(48) { it.toByte() })
        return KWorld.World(g, sky)
    }

    private fun bytes(w: KWorld.World) = ByteArrayOutputStream().also { KWorld.write(w, it) }.toByteArray()

    @Test fun fileRoundTrip() {
        val w = sample()
        val back = KWorld.read(ByteArrayInputStream(bytes(w)))
        val a = w.grid.tiles(); val b = back.grid.tiles()
        assertEquals(a.keys, b.keys)
        for (k in a.keys) {
            assertArrayEquals(a.getValue(k).ground, b.getValue(k).ground)
            assertArrayEquals(a.getValue(k).heightCm, b.getValue(k).heightCm)
            assertArrayEquals(a.getValue(k).side, b.getValue(k).side)
        }
        assertArrayEquals(w.sky!!.rgb, back.sky!!.rgb)
        assertEquals(8, back.sky!!.w)
        assertArrayEquals("same world, same bytes", bytes(w), bytes(back))
    }

    @Test fun noSkyIsFine() {
        val g = WorldGrid().also { it.addPoint(1f, 1f, 0f, 1, 2, 3, 1f); it.finish() }
        val back = KWorld.read(ByteArrayInputStream(bytes(KWorld.World(g, null))))
        assertEquals(null, back.sky)
        assertEquals(1, back.grid.tiles().size)
    }

    private fun refused(b: ByteArray, why: String) {
        try { KWorld.read(ByteArrayInputStream(b)); fail("read a $why file") } catch (e: IOException) { /* refused, as it should */ }
    }

    @Test fun damagedFilesAreRefused() {
        val good = bytes(sample())
        refused(good.copyOf().also { it[0] = 'X'.code.toByte() }, "wrong-magic")
        refused(good.copyOf().also { it[5] = 9 }, "future-version")
        refused(good.copyOf(good.size - 10), "cut-short")
        refused(good.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }, "bad-checksum")
    }
}
