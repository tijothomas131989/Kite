package app.kite.probe.domain.usecase

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream

/**
 * The `.kworld` file (D93, REALITY-PLAN V3.3): one video's measured world, kept on the device
 * next to the video so the reality view opens it at once the next time.
 *
 * Layout (all numbers big-endian):
 * ```
 * "KWLD"  magic, 4 bytes
 * u16     format version (2; 1 had no driven cells and no depth-edge filter, so it is built again)
 * u16     flags (0)
 * f32     cell size, metres (0.1)
 * u16     cells a tile side (64)
 * u32     length of the packed body that follows
 * ...     body, deflated:
 *           u32 tile count, then per tile: i32 tx, i32 ty,
 *               cells × 4 bytes road RGBA (A = how sure, 0 = never seen),
 *               cells × i16 height (cm, 0 = nothing stands there, -1 = our car drove there),
 *               cells × u16 side colour (RGB 5-6-5)
 *           u16 sky width, u16 sky height (0, 0 = no sky), width × height × 3 bytes RGB,
 *               rows top first, columns clockwise from the start heading
 * u32     CRC-32 of the body before deflating
 * ```
 * A file with another magic, version, cell size or tile size, or a wrong checksum, is refused
 * with an [IOException] that says why; the reality view then builds the world again.
 */
object KWorld {
    const val VERSION = 2
    private val MAGIC = byteArrayOf('K'.code.toByte(), 'W'.code.toByte(), 'L'.code.toByte(), 'D'.code.toByte())
    private const val MAX_TILES = 1 shl 16
    private const val MAX_SKY = 4096

    /** Sky panorama: [w] × [h] RGB, rows top first, columns clockwise from the start heading. */
    class Sky(val w: Int, val h: Int, val rgb: ByteArray) {
        init { require(w in 0..MAX_SKY && h in 0..MAX_SKY && rgb.size == w * h * 3) { "sky is ${w}x$h with ${rgb.size} bytes" } }
    }

    class World(val grid: WorldGrid, val sky: Sky?)

    fun write(world: World, out: OutputStream) {
        val raw = ByteArrayOutputStream()
        val crc = CRC32()
        DataOutputStream(raw).use { d ->
            val tiles = world.grid.tiles()
            d.writeInt(tiles.size)
            val keys = tiles.keys.sorted() // same world, same bytes
            for (k in keys) {
                val p = tiles.getValue(k)
                d.writeInt(WorldGrid.tx(k)); d.writeInt(WorldGrid.ty(k))
                d.write(p.ground)
                for (v in p.heightCm) d.writeShort(v.toInt())
                for (v in p.side) d.writeShort(v.toInt())
            }
            val sky = world.sky
            d.writeShort(sky?.w ?: 0); d.writeShort(sky?.h ?: 0)
            if (sky != null) d.write(sky.rgb)
        }
        val body = raw.toByteArray()
        crc.update(body)
        val packed = ByteArrayOutputStream()
        DeflaterOutputStream(packed).use { it.write(body) }
        val z = packed.toByteArray()
        val d = DataOutputStream(out)
        d.write(MAGIC)
        d.writeShort(VERSION); d.writeShort(0)
        d.writeFloat(WorldGrid.CELL)
        d.writeShort(WorldGrid.TILE)
        d.writeInt(z.size)
        d.write(z)
        d.writeInt(crc.value.toInt())
        d.flush()
    }

    fun read(input: InputStream): World {
        val d = DataInputStream(input)
        try {
            val m = ByteArray(4).also { d.readFully(it) }
            if (!m.contentEquals(MAGIC)) throw IOException("not a Kite world file")
            val version = d.readUnsignedShort()
            if (version != VERSION) throw IOException("world file version $version, this app reads $VERSION")
            d.readUnsignedShort()
            val cell = d.readFloat()
            val tile = d.readUnsignedShort()
            if (cell != WorldGrid.CELL || tile != WorldGrid.TILE) throw IOException("world grid ${cell} m × $tile, this app uses ${WorldGrid.CELL} m × ${WorldGrid.TILE}")
            val len = d.readInt()
            if (len < 0 || len > 1 shl 30) throw IOException("world body length $len")
            val z = ByteArray(len).also { d.readFully(it) }
            val want = d.readInt().toLong() and 0xFFFFFFFFL
            val body = InflaterInputStream(z.inputStream()).use { it.readBytes() }
            val crc = CRC32().also { it.update(body) }
            if (crc.value != want) throw IOException("world file is damaged (checksum)")
            val b = DataInputStream(body.inputStream())
            val grid = WorldGrid()
            val n = b.readInt()
            if (n < 0 || n > MAX_TILES) throw IOException("world has $n tiles")
            repeat(n) {
                val tx = b.readInt(); val ty = b.readInt()
                val p = WorldGrid.Packed()
                b.readFully(p.ground)
                for (i in 0 until WorldGrid.N) p.heightCm[i] = b.readShort()
                for (i in 0 until WorldGrid.N) p.side[i] = b.readShort()
                grid.put(WorldGrid.key(tx, ty), p)
            }
            val w = b.readUnsignedShort(); val h = b.readUnsignedShort()
            if (w > MAX_SKY || h > MAX_SKY) throw IOException("sky ${w}x$h")
            val sky = if (w > 0 && h > 0) Sky(w, h, ByteArray(w * h * 3).also { b.readFully(it) }) else null
            if (b.available() != 0) throw IOException("world file has ${b.available()} bytes too many")
            return World(grid, sky)
        } catch (e: EOFException) {
            throw IOException("world file is cut short", e)
        }
    }
}
