package app.kite.probe.data.map

import app.kite.probe.domain.model.Country
import app.kite.probe.domain.model.WorldOutline
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Reads the world outline built into the app (`assets/maps/world.kwld`, written by
 * tools/map/build_world.py; D91). Pure Java I/O, so it runs in unit tests.
 */
object WorldReader {
    fun read(input: InputStream): WorldOutline {
        val d = DataInputStream(BufferedInputStream(GZIPInputStream(input), 1 shl 16))
        val magic = ByteArray(4).also { d.readFully(it) }
        if (String(magic, Charsets.US_ASCII) != "KWLD") throw IOException("Not a Kite world file")
        val version = d.readUnsignedByte()
        if (version != 1) throw IOException("World file version $version")
        val levels = d.readUnsignedByte()
        val count = java.lang.Short.reverseBytes(d.readShort()).toInt() and 0xFFFF
        return WorldOutline(List(levels) { List(count) { country(d) } })
    }

    private fun country(d: DataInputStream): Country {
        val nameBytes = ByteArray(d.readUnsignedByte()).also { d.readFully(it) }
        val lx = java.lang.Float.intBitsToFloat(Integer.reverseBytes(d.readInt()))
        val ly = java.lang.Float.intBitsToFloat(Integer.reverseBytes(d.readInt()))
        val rank = d.readUnsignedByte()
        val ringCount = java.lang.Short.reverseBytes(d.readShort()).toInt() and 0xFFFF
        val box = floatArrayOf(Float.MAX_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE)
        val rings = List(ringCount) {
            val n = Integer.reverseBytes(d.readInt())
            if (n < 0 || n > 2_000_000) throw IOException("Ring with $n points")
            val xy = FloatArray(n * 2)
            var x = 0L; var y = 0L
            for (i in 0 until n) {
                x += zigzag(d); y += zigzag(d)
                val lon = x / Q; val lat = y / Q
                xy[2 * i] = lon; xy[2 * i + 1] = lat
                if (lon < box[0]) box[0] = lon; if (lat < box[1]) box[1] = lat
                if (lon > box[2]) box[2] = lon; if (lat > box[3]) box[3] = lat
            }
            xy
        }
        return Country(String(nameBytes, Charsets.UTF_8), lx, ly, rank, rings, box)
    }

    private fun zigzag(d: DataInputStream): Long {
        var result = 0L
        var shift = 0
        while (true) {
            val b = d.read()
            if (b < 0) throw EOFException()
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) break
            shift += 7
            if (shift > 63) throw IOException("Bad number in world file")
        }
        return (result ushr 1) xor -(result and 1)
    }

    private const val Q = 10000f
}
