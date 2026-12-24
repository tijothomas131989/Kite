package app.kite.probe.domain.usecase

import kotlin.math.floor

/**
 * The part of a measured world round the car, as textures for the reality view (D93, V3.4).
 * A window starts at world point ([x0], [y0]) and has [n] × [n] texels of [res] metres; row 0
 * is the window's lowest y, as OpenGL reads a texture upload. Pure Kotlin; the caller makes
 * the output arrays once.
 */
object WorldWindow {
    /**
     * What stands on the ground: per texel the tallest thing in the cells under it, in [out]
     * (n × n bytes, 0 = nothing, else height / [MAX_H] m × 254 + 1).
     */
    fun heights(grid: WorldGrid, x0: Float, y0: Float, n: Int, res: Float, out: ByteArray) {
        java.util.Arrays.fill(out, 0, n * n, 0)
        val per = maxOf(1, Math.round(res / WorldGrid.CELL))
        val look = Lookup(grid)
        for (j in 0 until n) for (i in 0 until n) {
            val wx = x0 + i * res; val wy = y0 + j * res
            var top = 0
            for (b in 0 until per) for (a in 0 until per) {
                val h = look.height(wx + (a + 0.5f) * WorldGrid.CELL, wy + (b + 0.5f) * WorldGrid.CELL)
                if (h > top) top = h
            }
            if (top > 0) out[j * n + i] = ((top / 100f / MAX_H).coerceAtMost(1f) * 254f + 1f).toInt().toByte()
        }
    }

    /** The road's colour and how sure (RGBA, n × n × 4 bytes) into [out]; A = 0 where never seen. */
    fun ground(grid: WorldGrid, x0: Float, y0: Float, n: Int, res: Float, out: ByteArray) {
        java.util.Arrays.fill(out, 0, n * n * 4, 0)
        val look = Lookup(grid)
        for (j in 0 until n) for (i in 0 until n) {
            val o = look.cell(x0 + (i + 0.5f) * res, y0 + (j + 0.5f) * res)
            if (o < 0) continue
            val g = look.tile!!.ground
            val k = (j * n + i) * 4
            out[k] = g[o]; out[k + 1] = g[o + 1]; out[k + 2] = g[o + 2]; out[k + 3] = g[o + 3]
        }
    }

    /** Height in metres above which a thing reads as full height. */
    const val MAX_H = 5f

    /** Finds cells, remembering the last tile (neighbouring texels are almost always in it). */
    private class Lookup(val grid: WorldGrid) {
        var tile: WorldGrid.Packed? = null
        private var key = Long.MIN_VALUE

        /** Byte offset of the cell's ground RGBA in [tile], or -1 when the world has nothing there. */
        fun cell(x: Float, y: Float): Int {
            val cx = floor(x / WorldGrid.CELL).toInt(); val cy = floor(y / WorldGrid.CELL).toInt()
            val k = WorldGrid.key(Math.floorDiv(cx, WorldGrid.TILE), Math.floorDiv(cy, WorldGrid.TILE))
            if (k != key) { key = k; tile = grid.tiles()[k] }
            if (tile == null) return -1
            return (Math.floorMod(cy, WorldGrid.TILE) * WorldGrid.TILE + Math.floorMod(cx, WorldGrid.TILE)) * 4
        }

        fun height(x: Float, y: Float): Int {
            val o = cell(x, y)
            return if (o < 0) 0 else tile!!.heightCm[o / 4].toInt()
        }
    }
}
