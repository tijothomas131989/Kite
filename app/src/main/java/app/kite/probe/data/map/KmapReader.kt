package app.kite.probe.data.map

import app.kite.probe.domain.model.Areas
import app.kite.probe.domain.model.Buildings
import app.kite.probe.domain.model.DemGrid
import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.Places
import app.kite.probe.domain.model.Roads
import app.kite.probe.domain.model.Waterways
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Reads a `.kmap` file (format in docs/MAP-PLAN.md, written by tools/map/build_pack.py).
 * Pure Java I/O, so it runs in unit tests. Throws [IOException] on a bad file.
 */
object KmapReader {
    const val VERSION = 1

    fun read(input: InputStream): MapPack {
        val d = DataInputStream(BufferedInputStream(GZIPInputStream(input), 1 shl 16))
        val magic = ByteArray(4).also { d.readFully(it) }
        if (String(magic, Charsets.US_ASCII) != "KMAP") throw IOException("Not a Kite map file")
        val version = d.readUnsignedShort()
        if (version != VERSION) throw IOException("Map file version $version; this Kite reads version $VERSION")
        val name = d.text()
        val built = d.text()
        val sources = d.text()
        val lat0 = d.readDouble(); val lon0 = d.readDouble()
        val s = d.readDouble(); val w = d.readDouble(); val n = d.readDouble(); val e = d.readDouble()
        val names = Array(d.varInt()) { d.text() }

        var roads = Roads(0, IntArray(1), FloatArray(0), ByteArray(0), ByteArray(0), IntArray(0), ByteArray(0), ByteArray(0), IntArray(0))
        var buildings = Buildings(0, IntArray(1), FloatArray(0), IntArray(0), ByteArray(0), ByteArray(0))
        var areas = Areas(0, IntArray(1), FloatArray(0), ByteArray(0), IntArray(0))
        var waterways = Waterways(0, IntArray(1), FloatArray(0), ByteArray(0), IntArray(0))
        var places = Places(0, FloatArray(0), FloatArray(0), ByteArray(0), IntArray(0))
        var ground: DemGrid? = null

        while (true) {
            val tag = d.readUnsignedByte()
            if (tag == 0) break
            val count = d.varInt()
            when (tag) {
                1 -> {
                    val cls = ByteArray(count); val flags = ByteArray(count); val width = IntArray(count)
                    val lanes = ByteArray(count); val speed = ByteArray(count); val nm = IntArray(count)
                    val pts = Points(count)
                    for (i in 0 until count) {
                        cls[i] = d.readByte(); flags[i] = d.readByte(); width[i] = d.varInt()
                        lanes[i] = d.readByte(); speed[i] = d.readByte(); nm[i] = d.varInt()
                        pts.line(d, i)
                    }
                    roads = Roads(count, pts.starts, pts.done(), cls, flags, width, lanes, speed, nm)
                }
                2 -> {
                    val height = IntArray(count); val levels = ByteArray(count); val kind = ByteArray(count)
                    val pts = Points(count)
                    for (i in 0 until count) {
                        height[i] = d.varInt(); levels[i] = d.readByte(); kind[i] = d.readByte()
                        pts.line(d, i)
                    }
                    buildings = Buildings(count, pts.starts, pts.done(), height, levels, kind)
                }
                3, 4 -> {
                    val kind = ByteArray(count); val nm = IntArray(count)
                    val pts = Points(count)
                    for (i in 0 until count) {
                        kind[i] = d.readByte(); nm[i] = d.varInt()
                        pts.line(d, i)
                    }
                    if (tag == 3) areas = Areas(count, pts.starts, pts.done(), kind, nm)
                    else waterways = Waterways(count, pts.starts, pts.done(), kind, nm)
                }
                5 -> {
                    val x = FloatArray(count); val y = FloatArray(count); val kind = ByteArray(count); val nm = IntArray(count)
                    for (i in 0 until count) {
                        kind[i] = d.readByte(); nm[i] = d.varInt()
                        x[i] = d.sVarInt() / 10f; y[i] = d.sVarInt() / 10f
                    }
                    places = Places(count, x, y, kind, nm)
                }
                // Ground height: 6 in decimetres, 7 in whole metres (high ground, D85).
                6, 7 -> {
                    val lat = d.readDouble(); val lon = d.readDouble(); val step = d.readDouble()
                    val rows = d.varInt(); val cols = d.varInt()
                    if (rows < 2 || cols < 2 || rows.toLong() * cols > 4_000_000) throw IOException("Ground grid $rows × $cols is not usable")
                    val dm = ShortArray(rows * cols) { d.readShort() }
                    ground = DemGrid(lat, lon, step, rows, cols, dm, if (tag == 7) 1f else 0.1f)
                }
                else -> throw IOException("Unknown map section $tag (a newer map file?)")
            }
        }
        return MapPack(name, built, sources, lat0, lon0, s, w, n, e, names, roads, buildings, areas, waterways, places, ground)
    }

    /** Collects delta-coded points of one layer into one growing float array. */
    private class Points(count: Int) {
        val starts = IntArray(count + 1)
        private var xy = FloatArray(1024)
        private var n = 0

        fun line(d: DataInputStream, i: Int) {
            starts[i] = n
            val k = d.varInt()
            if (k > 1_000_000) throw IOException("Line with $k points")
            var x = 0; var y = 0
            repeat(k) {
                x += d.sVarInt(); y += d.sVarInt()
                if (n * 2 + 2 > xy.size) xy = xy.copyOf(xy.size * 2)
                xy[n * 2] = x / 10f
                xy[n * 2 + 1] = y / 10f
                n++
            }
            starts[i + 1] = n
        }

        fun done(): FloatArray = xy.copyOf(n * 2)
    }

    private fun DataInputStream.varInt(): Int {
        var result = 0L
        var shift = 0
        while (true) {
            val b = read()
            if (b < 0) throw EOFException()
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) break
            shift += 7
            if (shift > 35) throw IOException("Bad number in map file")
        }
        if (result > Int.MAX_VALUE) throw IOException("Number too large in map file")
        return result.toInt()
    }

    private fun DataInputStream.sVarInt(): Int {
        val v = varInt()
        return (v ushr 1) xor -(v and 1)
    }

    private fun DataInputStream.text(): String {
        val len = varInt()
        if (len > 1_000_000) throw IOException("Text of $len bytes")
        val b = ByteArray(len).also { readFully(it) }
        return String(b, Charsets.UTF_8)
    }
}
