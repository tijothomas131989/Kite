package app.kite.probe.domain.usecase

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.hypot

/**
 * One video's [LiveMesh] moments on disk (D108), next to its splats: written while the world is
 * built ([append], readable at once by another thread), closed by [finish]. A moment is its
 * ranges, each the difference to the one before (smooth surfaces give small numbers), deflated.
 *
 * File layout (little-endian):
 * ```
 * "KMSH"  magic, u16 version (1), u16 grid width, u16 grid height, u16 views
 * ...     moments, one after another: f32 time (s), x, y (m), heading (°), i32 bytes, the deflated ranges
 * "KMSE"  end magic, u32 moment count
 * ```
 * A file without the end (the app was stopped while building) or of another grid is refused by
 * [open]; the world is then built again.
 */
class MeshStore private constructor(private val raf: RandomAccessFile, writing: Boolean) : Closeable {
    private var times = FloatArray(64); private var xs = FloatArray(64); private var ys = FloatArray(64)
    private var offsets = LongArray(64)
    private val raw = ByteArray(LiveMesh.RANGES * 2)
    private val packed = ByteArray(LiveMesh.RANGES * 2 + 1024)
    private val deflater = Deflater(1)
    private val inflater = Inflater()
    private val head = ByteBuffer.allocate(HEAD).order(ByteOrder.LITTLE_ENDIAN)

    /** Moments held. */
    var count = 0; private set
    /** Bytes of the moments written. */
    var bytes = 0L; private set
    var finished = !writing; private set

    @Synchronized fun append(m: MeshMoment) {
        check(!finished) { "store is finished" }
        var prev = 0
        for (k in 0 until LiveMesh.RANGES) {
            val r = m.ranges[k].toInt()
            val d = r - prev; prev = r
            raw[k * 2] = d.toByte(); raw[k * 2 + 1] = (d shr 8).toByte()
        }
        deflater.reset()
        deflater.setInput(raw)
        deflater.finish()
        val n = deflater.deflate(packed)
        check(deflater.finished()) { "moment did not fit" }
        val at = raf.length()
        head.clear()
        head.putFloat(m.time).putFloat(m.x).putFloat(m.y).putFloat(m.heading).putInt(n)
        raf.seek(at)
        raf.write(head.array(), 0, HEAD)
        raf.write(packed, 0, n)
        index(m.time, m.x, m.y, at)
        bytes += HEAD + n
    }

    @Synchronized fun finish() {
        if (finished) return
        val end = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        end.put(END).putInt(count)
        raf.seek(raf.length())
        raf.write(end.array())
        raf.fd.sync()
        finished = true
    }

    @Synchronized fun time(i: Int) = times[i]

    /**
     * The moment to draw at video time [t] with the car at ([x], [y]): the latest one not after
     * [t] (by a little: a moment is the frame it was built from) within [nearM] of the car, or -1.
     */
    @Synchronized fun find(t: Float, x: Float, y: Float, nearM: Float): Int {
        var best = -1
        for (i in 0 until count) {
            if (times[i] > t + AHEAD_S) continue
            if (best >= 0 && times[i] <= times[best]) continue
            if (hypot(xs[i] - x, ys[i] - y) > nearM) continue
            best = i
        }
        return best
    }

    /** Moment [i] into [m]. */
    @Synchronized fun read(i: Int, m: MeshMoment) {
        raf.seek(offsets[i])
        raf.readFully(head.array(), 0, HEAD)
        head.clear()
        m.time = head.getFloat(); m.x = head.getFloat(); m.y = head.getFloat(); m.heading = head.getFloat()
        val n = head.getInt()
        if (n <= 0 || n > packed.size) throw IOException("damaged mesh moment $i")
        raf.readFully(packed, 0, n)
        inflater.reset()
        inflater.setInput(packed, 0, n)
        if (inflater.inflate(raw) != raw.size) throw IOException("short mesh moment $i")
        var prev = 0
        var views = 0
        var seen = false
        for (k in 0 until LiveMesh.RANGES) {
            val d = (raw[k * 2].toInt() and 0xFF) or (raw[k * 2 + 1].toInt() shl 8)
            val r = (prev + d).toShort()
            prev = r.toInt()
            m.ranges[k] = r
            if (r.toInt() != 0) seen = true
            if ((k + 1) % LiveMesh.CELLS == 0) { if (seen) views++; seen = false }
        }
        m.views = views
    }

    @Synchronized override fun close() {
        deflater.end(); inflater.end()
        raf.close()
    }

    private fun index(t: Float, x: Float, y: Float, at: Long) {
        if (count == times.size) {
            val n = count * 2
            times = times.copyOf(n); xs = xs.copyOf(n); ys = ys.copyOf(n); offsets = offsets.copyOf(n)
        }
        times[count] = t; xs[count] = x; ys[count] = y; offsets[count] = at
        count++
    }

    companion object {
        private val MAGIC = "KMSH".toByteArray()
        private val END = "KMSE".toByteArray()
        private const val VERSION = 1
        private const val START = 12
        private const val HEAD = 20
        /** A moment this much after the time watched is still the one to draw (s). */
        const val AHEAD_S = 0.05f

        fun create(file: File): MeshStore {
            file.parentFile?.mkdirs()
            file.delete()
            val raf = RandomAccessFile(file, "rw")
            val h = ByteBuffer.allocate(START).order(ByteOrder.LITTLE_ENDIAN)
            h.put(MAGIC).putShort(VERSION.toShort()).putShort(LiveMesh.GW.toShort()).putShort(LiveMesh.GH.toShort()).putShort(LiveMesh.VIEWS.toShort())
            raf.write(h.array())
            return MeshStore(raf, writing = true)
        }

        fun open(file: File): MeshStore {
            val raf = RandomAccessFile(file, "r")
            try {
                val len = raf.length()
                if (len < START + 8) throw IOException("mesh file too short")
                val h = ByteArray(START); raf.readFully(h)
                val hb = ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN)
                if (!h.copyOf(4).contentEquals(MAGIC)) throw IOException("not a mesh file")
                hb.position(4)
                if (hb.short.toInt() != VERSION || hb.short.toInt() != LiveMesh.GW || hb.short.toInt() != LiveMesh.GH || hb.short.toInt() != LiveMesh.VIEWS) {
                    throw IOException("mesh file of another grid")
                }
                val e = ByteArray(8); raf.seek(len - 8); raf.readFully(e)
                if (!e.copyOf(4).contentEquals(END)) throw IOException("mesh file not finished")
                val want = ByteBuffer.wrap(e).order(ByteOrder.LITTLE_ENDIAN).getInt(4)
                val s = MeshStore(raf, writing = false)
                var at = START.toLong()
                val head = ByteBuffer.allocate(HEAD).order(ByteOrder.LITTLE_ENDIAN)
                while (at < len - 8) {
                    raf.seek(at); raf.readFully(head.array()); head.clear()
                    val t = head.getFloat(); val x = head.getFloat(); val y = head.getFloat(); head.getFloat()
                    val n = head.getInt()
                    if (n <= 0 || at + HEAD + n > len - 8) throw IOException("damaged mesh file")
                    s.index(t, x, y, at)
                    s.bytes += HEAD + n
                    at += HEAD + n
                }
                if (s.count != want) throw IOException("mesh file holds ${s.count} moments, not $want")
                return s
            } catch (e: Exception) {
                raf.close()
                throw e
            }
        }
    }
}
