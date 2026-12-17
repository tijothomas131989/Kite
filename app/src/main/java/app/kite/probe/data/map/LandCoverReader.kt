package app.kite.probe.data.map

import app.kite.probe.domain.model.LandCover
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream

/**
 * Reads a `.klc` land cover file (tools/map/build_imagery.py; the Rust core reads
 * the same format): gzip of "KLC1", u16 width, u16 height, f64 south, west,
 * north, east (big-endian), then width × height class bytes. Throws [IOException].
 */
object LandCoverReader {
    /** Largest grid we accept (a tile is 1024 × 1024). */
    private const val MAX_CELLS = 4096 * 4096

    fun read(input: InputStream): LandCover {
        val d = DataInputStream(GZIPInputStream(input.buffered()))
        val magic = ByteArray(4)
        d.readFully(magic)
        if (String(magic, Charsets.US_ASCII) != "KLC1") throw IOException("not a Kite land cover file")
        val w = d.readUnsignedShort()
        val h = d.readUnsignedShort()
        val s = d.readDouble()
        val west = d.readDouble()
        val n = d.readDouble()
        val e = d.readDouble()
        if (w == 0 || h == 0 || w.toLong() * h > MAX_CELLS) throw IOException("bad land cover size ${w}x$h")
        if (!(n > s && e > west) || s < -90 || n > 90 || west < -180 || e > 180) throw IOException("bad land cover box")
        val cells = ByteArray(w * h)
        try {
            d.readFully(cells)
        } catch (x: java.io.EOFException) {
            throw IOException("land cover file cut short")
        }
        return LandCover(w, h, s, west, n, e, cells)
    }
}
