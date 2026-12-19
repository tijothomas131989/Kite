package app.kite.probe.domain

import app.kite.probe.domain.model.AreaKind
import app.kite.probe.domain.model.Areas
import app.kite.probe.domain.model.Buildings
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.Places
import app.kite.probe.domain.model.RoadClass
import app.kite.probe.domain.model.Roads
import app.kite.probe.domain.model.Waterways
import app.kite.probe.domain.usecase.LocalProjection

/** A small made-up map: one road north, a cross road, a house east of the road, a field west. */
internal fun worldTestPack(): MapPack {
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
