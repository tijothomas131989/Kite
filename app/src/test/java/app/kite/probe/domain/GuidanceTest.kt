package app.kite.probe.domain

import app.kite.probe.domain.model.Areas
import app.kite.probe.domain.model.Buildings
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.Places
import app.kite.probe.domain.model.RoadClass
import app.kite.probe.domain.model.Roads
import app.kite.probe.domain.model.Waterways
import app.kite.probe.domain.usecase.Guidance
import app.kite.probe.domain.usecase.LocalProjection
import app.kite.probe.domain.usecase.RoadCheck
import app.kite.probe.domain.usecase.RoadGraph
import app.kite.probe.domain.usecase.Turn
import app.kite.probe.domain.usecase.TurnKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

private class Way(val points: List<Pair<Float, Float>>, val oneway: Boolean = false, val name: String = "")

private fun pack(vararg ways: Way): MapPack {
    val names = arrayListOf("")
    val starts = IntArray(ways.size + 1)
    val xy = ArrayList<Float>()
    ways.forEachIndexed { i, w ->
        starts[i] = xy.size / 2
        for ((x, y) in w.points) { xy.add(x); xy.add(y) }
        if (w.name.isNotEmpty() && w.name !in names) names.add(w.name)
    }
    starts[ways.size] = xy.size / 2
    val roads = Roads(
        ways.size, starts, xy.toFloatArray(),
        cls = ByteArray(ways.size) { RoadClass.TERTIARY.toByte() },
        flags = ByteArray(ways.size) { if (ways[it].oneway) 1 else 0 },
        widthDm = IntArray(ways.size), lanes = ByteArray(ways.size), maxSpeed = ByteArray(ways.size),
        name = IntArray(ways.size) { names.indexOf(ways[it].name).coerceAtLeast(0) },
    )
    val proj = LocalProjection(9.59, 76.52)
    return MapPack(
        "Test", "2026-12-29", "© OpenStreetMap", 9.59, 76.52,
        proj.lat(-2000f), proj.lon(-2000f), proj.lat(2000f), proj.lon(2000f),
        names.toTypedArray(), roads,
        Buildings(0, IntArray(1), FloatArray(0), IntArray(0), ByteArray(0), ByteArray(0)),
        Areas(0, IntArray(1), FloatArray(0), ByteArray(0), IntArray(0)),
        Waterways(0, IntArray(1), FloatArray(0), ByteArray(0), IntArray(0)),
        Places(0, FloatArray(0), FloatArray(0), ByteArray(0), IntArray(0)), null,
    )
}

private fun graph(vararg ways: Way): RoadGraph {
    val p = pack(*ways)
    return RoadGraph.Builder(LocalProjection(p.lat0, p.lon0)).apply { add(p) }.build()
}

class GuidanceTest {
    // Main road north; East Road leaves it to the right at y = 200.
    private fun corner() = graph(
        Way(listOf(0f to 0f, 0f to 200f, 0f to 400f), name = "Main Road"),
        Way(listOf(0f to 200f, 300f to 200f), name = "East Road"),
    )

    @Test
    fun routeTurnsRightAtTheJunction() {
        val g = corner()
        assertEquals(3, (0 until g.nodes).maxOf { g.degree(it) })
        val r = g.route(g.snap(0f, 10f, 30f)!!, g.snap(290f, 200f, 30f)!!)
        assertNotNull(r)
        assertEquals(480f, r!!.length, 1f)
        val turns = Guidance.turns(g, r)
        assertEquals(listOf(TurnKind.RIGHT, TurnKind.ARRIVE), turns.map { it.kind })
        assertEquals("Turn right onto East Road", turns[0].text)
        assertEquals(190f, turns[0].at, 1f)
    }

    @Test
    fun bendWithoutAChoiceSaysNothing() {
        val g = graph(Way(listOf(0f to 0f, 0f to 200f, 200f to 200f)))
        val r = g.route(g.snap(0f, 10f, 30f)!!, g.snap(190f, 200f, 30f)!!)!!
        assertEquals(listOf(TurnKind.ARRIVE), Guidance.turns(g, r).map { it.kind })
    }

    @Test
    fun oneWayRoadIsNotDrivenBackwards() {
        // A one-way road east, and a longer two-way way back round.
        val g = graph(
            Way(listOf(0f to 0f, 200f to 0f), oneway = true),
            Way(listOf(200f to 0f, 200f to 100f, 0f to 100f, 0f to 0f)),
        )
        val east = g.route(g.snap(10f, 0f, 20f)!!, g.snap(190f, 0f, 20f)!!)!!
        assertEquals(180f, east.length, 1f)
        val back = g.route(g.snap(190f, 0f, 20f)!!, g.snap(10f, 0f, 20f)!!)!!
        assertEquals(420f, back.length, 1f)
    }

    @Test
    fun roadsThatDoNotJoinGiveNoRoute() {
        val g = graph(Way(listOf(0f to 0f, 100f to 0f)), Way(listOf(0f to 300f, 100f to 300f)))
        assertNull(g.route(g.snap(10f, 0f, 20f)!!, g.snap(10f, 300f, 20f)!!))
    }

    @Test
    fun roadsMeetingWithinAMetreAreJoined() {
        // As at the edge of two map tiles.
        val g = graph(Way(listOf(0f to 0f, 100f to 0f)), Way(listOf(100.4f to 0.3f, 200f to 0f)))
        assertNotNull(g.route(g.snap(10f, 0f, 20f)!!, g.snap(190f, 0f, 20f)!!))
    }

    @Test
    fun progressFollowsTheRoute() {
        val g = corner()
        val r = g.route(g.snap(0f, 10f, 30f)!!, g.snap(290f, 200f, 30f)!!)!!
        val p = Guidance.progress(r, 3f, 110f, 0)
        assertEquals(100f, p.along, 1f)
        assertEquals(3f, p.off, 0.5f)
        assertEquals(500f, Guidance.progress(r, -500f, 110f, 0).off, 2f)
    }

    @Test
    fun speaksOnceAheadAndOnceAtTheTurn() {
        val s = Guidance.Speaker()
        val turn = Turn(TurnKind.LEFT, 500f, "")
        assertNull(s.say(turn, 400f, 36f))
        assertEquals("In 200 metres, turn left", s.say(turn, 190f, 36f))
        assertNull(s.say(turn, 150f, 36f))
        assertEquals("Turn left", s.say(turn, 35f, 36f))
        assertNull(s.say(turn, 20f, 36f))
    }

    @Test
    fun wrongWayOnAOneWayRoadAfterAWhile() {
        val g = graph(Way(listOf(0f to 0f, 0f to 500f), oneway = true))
        val check = RoadCheck()
        assertEquals(RoadCheck.State.OK, check.update(g, 2f, 100f, 180f, 30f, 5f, 0))
        assertEquals(RoadCheck.State.WRONG_WAY, check.update(g, 2f, 60f, 180f, 30f, 5f, 7_000))
        assertEquals(RoadCheck.State.OK, check.update(g, 2f, 80f, 0f, 30f, 5f, 8_000))
    }

    @Test
    fun farFromEveryRoadIsNotOnTheMap() {
        val g = graph(Way(listOf(0f to 0f, 0f to 500f)))
        val check = RoadCheck()
        check.update(g, 200f, 100f, 0f, 30f, 5f, 0)
        assertEquals(RoadCheck.State.NOT_ON_MAP, check.update(g, 200f, 150f, 0f, 30f, 5f, 7_000))
    }

    @Test
    fun distancesAndTimesReadShort() {
        assertEquals("80 m", Guidance.distanceText(78f))
        assertEquals("350 m", Guidance.distanceText(340f))
        assertEquals("1.2 km", Guidance.distanceText(1234f))
        assertEquals("14 km", Guidance.distanceText(14_200f))
        assertEquals("1 h 5 min", Guidance.timeText(3900f))
    }
}
