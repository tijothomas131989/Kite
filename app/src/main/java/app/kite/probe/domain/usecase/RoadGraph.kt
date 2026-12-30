package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.MapPack
import app.kite.probe.domain.model.RoadClass
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * The drivable roads of one or more map tiles as a graph, in metres around one origin
 * (docs/DRIVE-PLAN.md, directions). Flat arrays: a district is a few hundred thousand points.
 * Roads that share a point (within a metre, so tile edges join) are connected there.
 * The map has no turn restrictions, so none are applied.
 */
class RoadGraph private constructor(
    val proj: LocalProjection,
    val x: FloatArray,
    val y: FloatArray,
    /** Segment i joins node [a]\[i] and [b]\[i]; one-way segments run a to b. */
    val a: IntArray,
    val b: IntArray,
    val cls: ByteArray,
    val oneway: BooleanArray,
    /** Speed limit from the map in km/h, 0 = not mapped. */
    val limit: ByteArray,
    private val nameId: IntArray,
    private val names: Array<String>,
) {
    val nodes get() = x.size
    val segments get() = a.size

    fun name(segment: Int): String = names[nameId[segment]]

    fun length(s: Int): Float = dist(x[a[s]], y[a[s]], x[b[s]], y[b[s]])

    /** Metres a second to plan with: the map's limit where it has one, else a calm guess for the road's class. */
    fun speed(s: Int): Float {
        val byClass = CLASS_KMH[cls[s].toInt().coerceIn(0, CLASS_KMH.size - 1)]
        val l = limit[s].toInt() and 0xFF
        return (if (l > 0) min(l * 0.85f, byClass * 1.3f) else byClass) / 3.6f
    }

    // Segments at each node: compressed rows.
    private val first = IntArray(x.size + 1)
    private val at = IntArray(a.size * 2)

    // Segments by 100 m cell, for finding the road at a point.
    private val minX = x.minOrNull() ?: 0f
    private val minY = y.minOrNull() ?: 0f
    private val cols = (((x.maxOrNull() ?: 0f) - minX) / CELL).toInt() + 1
    private val rows = (((y.maxOrNull() ?: 0f) - minY) / CELL).toInt() + 1
    private val cells: HashMap<Int, IntList> = HashMap()

    init {
        for (s in a.indices) { first[a[s]]++; first[b[s]]++ }
        var sum = 0
        for (n in x.indices) { val c = first[n]; first[n] = sum; sum += c }
        first[x.size] = sum
        val fill = first.copyOf()
        for (s in a.indices) { at[fill[a[s]]++] = s; at[fill[b[s]]++] = s }
        for (s in a.indices) {
            val c0 = col(min(x[a[s]], x[b[s]])); val c1 = col(max(x[a[s]], x[b[s]]))
            val r0 = row(min(y[a[s]], y[b[s]])); val r1 = row(max(y[a[s]], y[b[s]]))
            for (r in r0..r1) for (c in c0..c1) cells.getOrPut(r * cols + c) { IntList() }.add(s)
        }
    }

    private fun col(px: Float) = ((px - minX) / CELL).toInt().coerceIn(0, cols - 1)
    private fun row(py: Float) = ((py - minY) / CELL).toInt().coerceIn(0, rows - 1)

    /** Roads meeting at a node: 2 along a road, 3 or more at a junction. */
    fun degree(node: Int) = first[node + 1] - first[node]

    fun segmentAt(node: Int, i: Int) = at[first[node] + i]

    fun other(segment: Int, node: Int) = if (a[segment] == node) b[segment] else a[segment]

    /** A point put on a road: [t] 0..1 from node a to node b, [distance] metres from where it was. */
    class Snap(val segment: Int, val t: Float, val x: Float, val y: Float, val distance: Float)

    /**
     * The nearest road within [maxM] metres of a point. With a [heading] (degrees clockwise from
     * north) roads that run that way are preferred, so a side street at a junction does not win.
     */
    fun snap(px: Float, py: Float, maxM: Float, heading: Float? = null): Snap? {
        var best: Snap? = null
        var bestScore = Float.MAX_VALUE
        val reach = (maxM / CELL).toInt() + 1
        val cx = floor((px - minX) / CELL).toInt()
        val cy = floor((py - minY) / CELL).toInt()
        for (r in max(0, cy - reach)..min(rows - 1, cy + reach)) {
            for (c in max(0, cx - reach)..min(cols - 1, cx + reach)) {
                val list = cells[r * cols + c] ?: continue
                for (i in 0 until list.size) {
                    val s = list[i]
                    val ax = x[a[s]]; val ay = y[a[s]]
                    val dx = x[b[s]] - ax; val dy = y[b[s]] - ay
                    val l2 = dx * dx + dy * dy
                    val t = if (l2 > 0f) (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0f, 1f) else 0f
                    val qx = ax + t * dx; val qy = ay + t * dy
                    val d = dist(px, py, qx, qy)
                    if (d > maxM) continue
                    val score = if (heading == null || l2 == 0f) d else d + 25f * misalignment(s, heading) / 90f
                    if (score < bestScore) { bestScore = score; best = Snap(s, t, qx, qy, d) }
                }
            }
        }
        return best
    }

    /** Degrees (0..180) between [heading] and the way segment [s] may be driven. */
    fun misalignment(s: Int, heading: Float): Float {
        val way = bearing(x[a[s]], y[a[s]], x[b[s]], y[b[s]])
        val d = abs(turn(way, heading))
        return if (oneway[s]) d else min(d, 180f - d)
    }

    /** A way along the roads: its points from start to end, and the segment each step is on. */
    class Route(
        val x: FloatArray,
        val y: FloatArray,
        /** Segment of the step from point i to point i+1. */
        val segment: IntArray,
        /** Graph node at point i, or -1 for the two ends inside a road. */
        val node: IntArray,
        val seconds: Float,
    ) {
        /** Metres from the start to each point. */
        val along = FloatArray(x.size).also { m -> for (i in 1 until x.size) m[i] = m[i - 1] + dist(x[i - 1], y[i - 1], x[i], y[i]) }
        val length get() = along.last()
    }

    /**
     * The quickest route between two snapped points (A*), or null when the roads do not join.
     * With a [heading] a start against the car's direction costs half a minute, so the route
     * does not begin with a U-turn when it does not have to.
     */
    fun route(from: Snap, to: Snap, heading: Float? = null): Route? {
        val goal = nodes
        val g = FloatArray(nodes + 1) { Float.MAX_VALUE }
        val parent = IntArray(nodes + 1) { -1 }
        val via = IntArray(nodes + 1) { -1 }
        val done = BooleanArray(nodes + 1)
        val heap = Heap()
        val gx = to.x; val gy = to.y
        fun h(n: Int) = if (n == goal) 0f else dist(x[n], y[n], gx, gy) / TOP_MPS
        fun relax(n: Int, cost: Float, p: Int, s: Int) {
            if (done[n] || cost >= g[n]) return
            g[n] = cost; parent[n] = p; via[n] = s
            heap.add(cost + h(n), n)
        }
        val s0 = from.segment
        val t0 = length(s0) / speed(s0)
        fun uTurn(towards: Int): Float {
            if (heading == null) return 0f
            val way = bearing(from.x, from.y, x[towards], y[towards])
            return if (abs(turn(way, heading)) > 120f) 30f else 0f
        }
        // Leave the start road at either end that may be driven to.
        relax(b[s0], (1 - from.t) * t0 + uTurn(b[s0]), -1, s0)
        if (!oneway[s0]) relax(a[s0], from.t * t0 + uTurn(a[s0]), -1, s0)
        val s1 = to.segment
        val t1 = length(s1) / speed(s1)
        if (s0 == s1 && (!oneway[s0] || to.t >= from.t)) relax(goal, abs(to.t - from.t) * t0, -1, s0)
        while (!heap.isEmpty()) {
            val u = heap.poll()
            if (done[u]) continue
            done[u] = true
            if (u == goal) break
            val base = g[u]
            if (u == a[s1]) relax(goal, base + to.t * t1, u, s1)
            if (u == b[s1] && !oneway[s1]) relax(goal, base + (1 - to.t) * t1, u, s1)
            for (i in first[u] until first[u + 1]) {
                val s = at[i]
                if (oneway[s] && a[s] != u) continue
                relax(other(s, u), base + length(s) / speed(s), u, s)
            }
        }
        if (!done[goal]) return null
        var count = 1
        var n = goal
        while (parent[n] >= 0) { n = parent[n]; count++ }
        val points = count + 1
        val rx = FloatArray(points); val ry = FloatArray(points)
        val seg = IntArray(points - 1); val node = IntArray(points) { -1 }
        rx[0] = from.x; ry[0] = from.y
        rx[points - 1] = to.x; ry[points - 1] = to.y
        n = goal
        var i = points - 1
        while (i > 0) {
            seg[i - 1] = via[n]
            val p = parent[n]
            if (p >= 0) { rx[i - 1] = x[p]; ry[i - 1] = y[p]; node[i - 1] = p; n = p }
            i--
        }
        return Route(rx, ry, seg, node, g[goal])
    }

    /** Collects roads tile by tile, then builds the graph. */
    class Builder(val proj: LocalProjection) {
        private val px = FloatList()
        private val py = FloatList()
        // Points by 2 m cell: the newest point of a cell, and each point's older neighbour in it.
        private val grid = LongIntMap()
        private val older = IntList(1024)
        private val sa = IntList()
        private val sb = IntList()
        private val cls = IntList()
        private val one = IntList()
        private val limit = IntList()
        private val name = IntList()
        private val names = arrayListOf("")
        private val nameIds = hashMapOf("" to 0)
        private val seen = LongIntMap()

        fun add(p: MapPack) {
            val f = MapLevels.affine(p.lat0, p.lon0, proj.lat0, proj.lon0)
            val r = p.roads
            for (i in 0 until r.count) {
                val c = r.cls[i].toInt()
                if (c >= RoadClass.PATH) continue
                val word = p.names.getOrElse(r.name[i]) { "" }
                val id = nameIds.getOrPut(word) { names.add(word); names.size - 1 }
                var last = -1
                for (k in r.starts[i] until r.starts[i + 1]) {
                    val n = node(f[0] * r.xy[2 * k] + f[1], r.xy[2 * k + 1] + f[2])
                    if (last >= 0 && n != last) {
                        // Built-in map and tiles may both hold a road: keep one copy.
                        val key = (min(last, n).toLong() shl 32) or max(last, n).toLong()
                        if (seen[key] < 0) {
                            seen[key] = 1
                            sa.add(last); sb.add(n); cls.add(c); one.add(r.flags[i].toInt() and 1)
                            limit.add(r.maxSpeed[i].toInt() and 0xFF); name.add(id)
                        }
                    }
                    last = n
                }
            }
        }

        private fun node(x: Float, y: Float): Int {
            val cx = floor(x / 2f).toLong()
            val cy = floor(y / 2f).toLong()
            for (dy in -1L..1L) for (dx in -1L..1L) {
                var n = grid[key(cx + dx, cy + dy)]
                while (n >= 0) {
                    if (abs(px[n] - x) <= JOIN_M && abs(py[n] - y) <= JOIN_M) return n
                    n = older[n]
                }
            }
            px.add(x); py.add(y)
            val k = key(cx, cy)
            older.add(grid[k])
            grid[k] = px.size - 1
            return px.size - 1
        }

        private fun key(cx: Long, cy: Long) = (cx shl 32) xor (cy and 0xFFFFFFFFL)

        fun build(): RoadGraph = RoadGraph(
            proj, px.toArray(), py.toArray(), sa.toArray(), sb.toArray(),
            ByteArray(cls.size) { cls[it].toByte() }, BooleanArray(one.size) { one[it] == 1 },
            ByteArray(limit.size) { limit[it].toByte() }, name.toArray(), names.toTypedArray(),
        )
    }

    companion object {
        private const val CELL = 100f
        private const val JOIN_M = 1f
        private const val TOP_MPS = 105f / 3.6f
        private val CLASS_KMH = floatArrayOf(80f, 60f, 50f, 45f, 40f, 30f, 22f, 14f, 8f, 4f)

        fun dist(x0: Float, y0: Float, x1: Float, y1: Float): Float {
            val dx = x1 - x0; val dy = y1 - y0
            return sqrt(dx * dx + dy * dy)
        }

        /** Degrees clockwise from north of the way from the first point to the second. */
        fun bearing(x0: Float, y0: Float, x1: Float, y1: Float): Float {
            val d = Math.toDegrees(atan2((x1 - x0).toDouble(), (y1 - y0).toDouble())).toFloat()
            return if (d < 0) d + 360f else d
        }

        /** The turn from heading [from] to heading [to]: -180..180, to the right is positive. */
        fun turn(from: Float, to: Float): Float {
            var d = (to - from) % 360f
            if (d > 180f) d -= 360f
            if (d < -180f) d += 360f
            return d
        }
    }
}

/** A growing list of ints without boxing. */
class IntList(start: Int = 8) {
    private var data = IntArray(start)
    var size = 0
        private set

    fun add(v: Int) {
        if (size == data.size) data = data.copyOf(max(4, size * 2))
        data[size++] = v
    }

    operator fun get(i: Int) = data[i]
    fun toArray() = data.copyOf(size)
}

/** Long to non-negative int without boxing (-1 where there is none). */
private class LongIntMap {
    private var keys = LongArray(1024)
    private var values = IntArray(1024) { -1 }
    private var size = 0

    private fun slot(k: Long, into: LongArray, v: IntArray): Int {
        var i = ((k * -7046029254386353131L) ushr 20).toInt() and (into.size - 1)
        while (v[i] >= 0 && into[i] != k) i = (i + 1) and (into.size - 1)
        return i
    }

    operator fun get(k: Long): Int = values[slot(k, keys, values)]

    operator fun set(k: Long, v: Int) {
        val i = slot(k, keys, values)
        if (values[i] < 0) size++
        keys[i] = k; values[i] = v
        if (size * 2 > keys.size) grow()
    }

    private fun grow() {
        val nk = LongArray(keys.size * 2)
        val nv = IntArray(keys.size * 2) { -1 }
        for (i in keys.indices) if (values[i] >= 0) {
            val j = slot(keys[i], nk, nv)
            nk[j] = keys[i]; nv[j] = values[i]
        }
        keys = nk; values = nv
    }
}

/** A growing list of floats without boxing. */
private class FloatList {
    private var data = FloatArray(1024)
    var size = 0
        private set

    fun add(v: Float) {
        if (size == data.size) data = data.copyOf(size * 2)
        data[size++] = v
    }

    operator fun get(i: Int) = data[i]
    fun toArray() = data.copyOf(size)
}

/** Smallest first, over node numbers. */
private class Heap {
    private var key = FloatArray(1024)
    private var value = IntArray(1024)
    private var size = 0

    fun isEmpty() = size == 0

    fun add(k: Float, v: Int) {
        if (size == key.size) { key = key.copyOf(size * 2); value = value.copyOf(size * 2) }
        var i = size++
        while (i > 0) {
            val p = (i - 1) / 2
            if (key[p] <= k) break
            key[i] = key[p]; value[i] = value[p]; i = p
        }
        key[i] = k; value[i] = v
    }

    fun poll(): Int {
        val top = value[0]
        val k = key[--size]; val v = value[size]
        var i = 0
        while (true) {
            var c = 2 * i + 1
            if (c >= size) break
            if (c + 1 < size && key[c + 1] < key[c]) c++
            if (key[c] >= k) break
            key[i] = key[c]; value[i] = value[c]; i = c
        }
        if (size > 0) { key[i] = k; value[i] = v }
        return top
    }
}
