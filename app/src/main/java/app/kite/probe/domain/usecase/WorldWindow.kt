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
     * What stands on the ground, as RGBA in [out] (n × n × 4 bytes): R = 0 for nothing, else
     * height / [MAX_H] m × 254 + 1; G, B, A = the colour of that thing's sides. Per texel the
     * tallest thing in the cells under it, then cleaned as an occupancy map is: a thing with
     * fewer than [MIN_NEIGHBOURS] of its 8 neighbours standing is dropped (a lone depth slip),
     * and each height is the median of its own and its standing neighbours' (one noisy top
     * neither spikes up nor cuts in). [scratch] holds n × n heights.
     */
    fun things(grid: WorldGrid, x0: Float, y0: Float, n: Int, res: Float, out: ByteArray, scratch: ShortArray) {
        java.util.Arrays.fill(out, 0, n * n * 4, 0)
        java.util.Arrays.fill(scratch, 0, n * n, 0)
        val per = maxOf(1, Math.round(res / WorldGrid.CELL))
        val look = Lookup(grid)
        for (j in 0 until n) for (i in 0 until n) {
            val wx = x0 + i * res; val wy = y0 + j * res
            var top = 0; var side = 0
            for (b in 0 until per) for (a in 0 until per) {
                val o = look.cell(wx + (a + 0.5f) * WorldGrid.CELL, wy + (b + 0.5f) * WorldGrid.CELL)
                if (o < 0) continue
                val h = look.tile!!.heightCm[o / 4].toInt()
                if (h > top) { top = h; side = look.tile!!.side[o / 4].toInt() and 0xFFFF }
            }
            if (top > 0) {
                val k = (j * n + i) * 4
                scratch[j * n + i] = top.toShort()
                out[k + 1] = WorldGrid.r565(side).toByte(); out[k + 2] = WorldGrid.g565(side).toByte(); out[k + 3] = WorldGrid.b565(side).toByte()
            }
        }
        val near = IntArray(9)
        for (j in 0 until n) for (i in 0 until n) {
            if (scratch[j * n + i] <= 0) continue
            var m = 0
            for (b in -1..1) for (a in -1..1) {
                val ii = i + a; val jj = j + b
                if (ii < 0 || jj < 0 || ii >= n || jj >= n) continue
                val h = scratch[jj * n + ii].toInt()
                if (h <= 0) continue
                // Insertion into the sorted few.
                var q = m++
                while (q > 0 && near[q - 1] > h) { near[q] = near[q - 1]; q-- }
                near[q] = h
            }
            val k = (j * n + i) * 4
            if (m - 1 < MIN_NEIGHBOURS) { out[k + 1] = 0; out[k + 2] = 0; out[k + 3] = 0; continue }
            out[k] = ((near[m / 2] / 100f / MAX_H).coerceAtMost(1f) * 254f + 1f).toInt().toByte()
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

    /** Of a thing's 8 neighbours, how many must stand too for it to count. */
    const val MIN_NEIGHBOURS = 2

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

    }
}
