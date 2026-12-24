package app.kite.probe.domain.usecase

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * One video's splats on disk (D95), in chunks of a few metres of road each, so a whole drive
 * fits however long it is and the reality view reads only the chunks near where it is. Written
 * while the world is built ([append], readable at once by another thread), closed by [finish].
 *
 * File layout (little-endian):
 * ```
 * "KSPL"  magic, u16 version (1), u16 flags (0)
 * ...     chunks, one after another: per splat [RECORD] bytes:
 *           i16 x, y (cm from the chunk's centre), i16 z (cm), u8 radius (cm),
 *           i8 facing x, y, z (×127), u8 R, G, B, u8 how sure (1..255)
 * ...     index: per chunk f32 centre x, y (m), f32 reach (m: farthest splat edge from the
 *           centre), i64 offset, i32 splat count
 * u32     chunk count
 * u32     CRC-32 of the index
 * "KSPE"  end magic
 * ```
 * A file without the end (the app was stopped while building) or with a wrong checksum is
 * refused by [open]; the world is then built again.
 */
class SplatStore private constructor(private val raf: RandomAccessFile, writing: Boolean) : Closeable {
    private var cx = FloatArray(64); private var cy = FloatArray(64); private var reach = FloatArray(64)
    private var offset = LongArray(64); private var counts = IntArray(64)
    private var io = ByteBuffer.allocate(0).order(ByteOrder.LITTLE_ENDIAN)

    /** Chunks held. */
    var chunks = 0; private set
    /** Splats held. */
    var splats = 0L; private set
    /** Changes with every chunk added. */
    var version = 0L; private set
    var finished = !writing; private set

    /**
     * Adds a chunk: [n] splats packed as [SplatCloud.pack] does, from [src]'s position (left
     * after them). Its centre is the splats' mean place.
     */
    @Synchronized fun append(src: ByteBuffer, n: Int) {
        check(!finished) { "store is finished" }
        if (n <= 0) return
        val start = src.position()
        var sx = 0.0; var sy = 0.0
        for (k in 0 until n) { sx += src.getFloat(start + k * SplatCloud.BYTES); sy += src.getFloat(start + k * SplatCloud.BYTES + 4) }
        val mx = (sx / n).toFloat(); val my = (sy / n).toFloat()
        need(n * RECORD)
        io.clear()
        var far = 0f
        for (k in 0 until n) {
            val b = start + k * SplatCloud.BYTES
            val x = src.getFloat(b); val y = src.getFloat(b + 4); val z = src.getFloat(b + 8); val r = src.getFloat(b + 12)
            io.putShort(cm(x - mx)); io.putShort(cm(y - my)); io.putShort(cm(z))
            io.put((r * 100f).roundToInt().coerceIn(0, 255).toByte())
            io.put(src.get(b + 16)); io.put(src.get(b + 17)); io.put(src.get(b + 18))
            io.put(src.get(b + 20)); io.put(src.get(b + 21)); io.put(src.get(b + 22)); io.put(src.get(b + 23))
            far = max(far, hypot(x - mx, y - my) + r)
        }
        src.position(start + n * SplatCloud.BYTES)
        if (chunks == cx.size) grow()
        val at = raf.length()
        raf.seek(at)
        raf.write(io.array(), 0, n * RECORD)
        cx[chunks] = mx; cy[chunks] = my; reach[chunks] = far; offset[chunks] = at; counts[chunks] = n
        chunks++
        splats += n
        version++
    }

    /** Writes the index and the end; after this the file opens with [open]. */
    @Synchronized fun finish() {
        if (finished) return
        val b = ByteBuffer.allocate(chunks * INDEX_ENTRY).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until chunks) { b.putFloat(cx[i]); b.putFloat(cy[i]); b.putFloat(reach[i]); b.putLong(offset[i]); b.putInt(counts[i]) }
        val crc = CRC32().also { it.update(b.array(), 0, b.position()) }
        val tail = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
        tail.putInt(chunks); tail.putInt(crc.value.toInt()); tail.put(END)
        raf.seek(raf.length())
        raf.write(b.array(), 0, b.position())
        raf.write(tail.array())
        raf.fd.sync()
        finished = true
    }

    @Synchronized fun centreX(i: Int) = cx[i]
    @Synchronized fun centreY(i: Int) = cy[i]
    @Synchronized fun reach(i: Int) = reach[i]
    @Synchronized fun count(i: Int) = counts[i]

    /** Distance (m) from ([x], [y]) to chunk [i]'s nearest edge; 0 inside it. */
    @Synchronized fun distance(i: Int, x: Float, y: Float): Float = max(0f, hypot(cx[i] - x, cy[i] - y) - reach[i])

    /** Chunk [i]'s splats into [out] as [SplatCloud.pack] writes them, from its position, in [out]'s byte order. */
    @Synchronized fun load(i: Int, out: ByteBuffer) {
        val n = counts[i]
        need(n * RECORD)
        raf.seek(offset[i])
        raf.readFully(io.array(), 0, n * RECORD)
        io.clear()
        val mx = cx[i]; val my = cy[i]
        for (k in 0 until n) {
            out.putFloat(mx + io.short / 100f); out.putFloat(my + io.short / 100f); out.putFloat(io.short / 100f)
            out.putFloat((io.get().toInt() and 0xFF) / 100f)
            out.put(io.get()); out.put(io.get()); out.put(io.get()); out.put(0)
            out.put(io.get()); out.put(io.get()); out.put(io.get()); out.put(io.get())
        }
    }

    @Synchronized override fun close() = raf.close()

    private fun need(bytes: Int) {
        if (io.capacity() < bytes) io = ByteBuffer.allocate(max(bytes, io.capacity() * 2)).order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun grow() {
        val n = cx.size * 2
        cx = cx.copyOf(n); cy = cy.copyOf(n); reach = reach.copyOf(n); offset = offset.copyOf(n); counts = counts.copyOf(n)
    }

    companion object {
        const val RECORD = 14
        private const val INDEX_ENTRY = 24
        private const val VERSION = 1
        private val MAGIC = "KSPL".toByteArray()
        private val END = "KSPE".toByteArray()

        private fun cm(m: Float): Short = (m * 100f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()

        /** A new, empty store at [file] (replacing what was there), to [append] to. */
        fun create(file: File): SplatStore {
            file.parentFile?.mkdirs()
            val raf = RandomAccessFile(file, "rw")
            raf.setLength(0)
            val h = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            h.put(MAGIC); h.putShort(VERSION.toShort()); h.putShort(0)
            raf.write(h.array())
            return SplatStore(raf, writing = true)
        }

        /** A finished store, or an [IOException] that says why not. */
        fun open(file: File): SplatStore {
            val raf = RandomAccessFile(file, "r")
            try {
                val len = raf.length()
                if (len < 20) throw IOException("splat file too short")
                val h = ByteArray(8).also { raf.readFully(it) }
                if (!h.copyOf(4).contentEquals(MAGIC)) throw IOException("not a Kite splat file")
                val v = ByteBuffer.wrap(h, 4, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                if (v != VERSION) throw IOException("splat file version $v, this app reads $VERSION")
                raf.seek(len - 12)
                val t = ByteArray(12).also { raf.readFully(it) }
                if (!t.copyOfRange(8, 12).contentEquals(END)) throw IOException("splat file was not finished")
                val tb = ByteBuffer.wrap(t).order(ByteOrder.LITTLE_ENDIAN)
                val n = tb.int; val want = tb.int.toLong() and 0xFFFFFFFFL
                val at = len - 12 - n.toLong() * INDEX_ENTRY
                if (n < 0 || at < 8) throw IOException("splat file index is damaged")
                val idx = ByteArray(n * INDEX_ENTRY)
                raf.seek(at); raf.readFully(idx)
                if (CRC32().also { it.update(idx) }.value != want) throw IOException("splat file is damaged (checksum)")
                val s = SplatStore(raf, writing = false)
                val b = ByteBuffer.wrap(idx).order(ByteOrder.LITTLE_ENDIAN)
                repeat(n) {
                    if (s.chunks == s.cx.size) s.grow()
                    val i = s.chunks
                    s.cx[i] = b.float; s.cy[i] = b.float; s.reach[i] = b.float; s.offset[i] = b.long; s.counts[i] = b.int
                    if (s.offset[i] < 8 || s.offset[i] + s.counts[i].toLong() * RECORD > at) throw IOException("splat file chunk $i is out of place")
                    s.splats += s.counts[i]
                    s.chunks++
                }
                return s
            } catch (e: Exception) {
                raf.close()
                throw if (e is IOException) e else IOException("splat file unreadable: ${e.message}", e)
            }
        }
    }
}

/**
 * Picks the splats the reality view draws (D95): the stored chunks nearest the car first, as
 * many as [capacity] holds, then the splats still being built. Run off the drawing thread; it
 * reads the store's file. Buffers are the caller's, made once.
 */
object SplatNear {
    /**
     * Into [out] (from 0; its byte order is kept): chunks of [store] within [nearM] of ([x], [y]),
     * nearest first, then all of [live]. Returns the splat count. [order] is scratch of at least
     * the store's chunk count (grown and returned if too small).
     */
    fun gather(store: SplatStore?, live: SplatCloud?, x: Float, y: Float, nearM: Float, capacity: Int, out: ByteBuffer, order: IntArray): Pair<Int, IntArray> {
        out.clear()
        var n = 0
        var chunks = 0
        var ord = order
        // The live set and the store's chunk count are read together: the builder moves
        // splats from one to the other under the same lock.
        if (live != null) synchronized(live) {
            require(capacity >= live.capacity) { "room for $capacity splats, the live set holds up to ${live.capacity}" }
            live.pack(out, 0)
            n = live.count
            chunks = store?.chunks ?: 0
        } else chunks = store?.chunks ?: 0
        if (store == null || chunks == 0) return n to ord
        if (ord.size < chunks) ord = IntArray(chunks * 2)
        var m = 0
        for (i in 0 until chunks) if (store.distance(i, x, y) < nearM) ord[m++] = i
        // Nearest first (insertion sort: a few dozen chunks).
        for (a in 1 until m) {
            val v = ord[a]; val dv = store.distance(v, x, y)
            var b = a - 1
            while (b >= 0 && store.distance(ord[b], x, y) > dv) { ord[b + 1] = ord[b]; b-- }
            ord[b + 1] = v
        }
        for (a in 0 until m) {
            val c = store.count(ord[a])
            if (n + c > capacity) break
            store.load(ord[a], out)
            n += c
        }
        return n to ord
    }
}
