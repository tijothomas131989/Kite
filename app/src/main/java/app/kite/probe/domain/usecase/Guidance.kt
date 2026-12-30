package app.kite.probe.domain.usecase

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Which way to go at a junction. */
enum class TurnKind(val words: String, val arrow: String) {
    LEFT("Turn left", "↰"),
    RIGHT("Turn right", "↱"),
    SLIGHT_LEFT("Bear left", "↖"),
    SLIGHT_RIGHT("Bear right", "↗"),
    SHARP_LEFT("Turn sharp left", "↙"),
    SHARP_RIGHT("Turn sharp right", "↘"),
    KEEP_LEFT("Keep left", "↖"),
    KEEP_RIGHT("Keep right", "↗"),
    U_TURN("Make a U-turn", "↶"),
    ARRIVE("You have arrived", "⚑"),
}

/** One instruction, [at] metres along the route; [road] is the name turned into, when the map has one. */
data class Turn(val kind: TurnKind, val at: Float, val road: String) {
    val text: String get() = if (road.isEmpty() || kind == TurnKind.ARRIVE) kind.words else "${kind.words} onto $road"
}

object Guidance {
    /** The instructions of a route: only where there is a choice (three or more roads meet). */
    fun turns(g: RoadGraph, r: RoadGraph.Route): List<Turn> {
        val out = ArrayList<Turn>()
        for (i in 1 until r.x.size - 1) {
            val n = r.node[i]
            if (n < 0 || g.degree(n) < 3) continue
            val inWay = bearingBefore(r, i)
            val outWay = bearingAfter(r, i)
            val t = RoadGraph.turn(inWay, outWay)
            val size = abs(t)
            var kind: TurnKind? = when {
                size > 165f -> TurnKind.U_TURN
                size > 130f -> if (t < 0) TurnKind.SHARP_LEFT else TurnKind.SHARP_RIGHT
                size > 55f -> if (t < 0) TurnKind.LEFT else TurnKind.RIGHT
                size > 25f -> if (t < 0) TurnKind.SLIGHT_LEFT else TurnKind.SLIGHT_RIGHT
                else -> null
            }
            if (kind == null) {
                // A fork: another road leaves almost as straight as ours.
                val other = nearestOther(g, r, i, inWay)
                if (other != null && abs(other) < 40f && abs(other - t) > 8f) {
                    kind = if (t < other) TurnKind.KEEP_LEFT else TurnKind.KEEP_RIGHT
                }
            }
            // A side turn that stays on the same named road needs no word.
            val road = g.name(r.segment[i])
            if (kind != null && size <= 55f && road.isNotEmpty() && road == g.name(r.segment[i - 1]) && kind != TurnKind.KEEP_LEFT && kind != TurnKind.KEEP_RIGHT) kind = null
            if (kind != null) {
                val last = out.lastOrNull()
                if (last != null && r.along[i] - last.at < 20f) out[out.size - 1] = last.copy(road = road.ifEmpty { last.road })
                else out += Turn(kind, r.along[i], road)
            }
        }
        out += Turn(TurnKind.ARRIVE, r.length, "")
        return out
    }

    /** The direction driven into point [i], measured over the last 15 m or so. */
    private fun bearingBefore(r: RoadGraph.Route, i: Int): Float {
        var j = i - 1
        while (j > 0 && r.along[i] - r.along[j] < 15f) j--
        return RoadGraph.bearing(r.x[j], r.y[j], r.x[i], r.y[i])
    }

    private fun bearingAfter(r: RoadGraph.Route, i: Int): Float {
        var j = i + 1
        while (j < r.x.size - 1 && r.along[j] - r.along[i] < 15f) j++
        return RoadGraph.bearing(r.x[i], r.y[i], r.x[j], r.y[j])
    }

    /** The turn of the straightest road at point [i] that the route does not take. */
    private fun nearestOther(g: RoadGraph, r: RoadGraph.Route, i: Int, inWay: Float): Float? {
        val n = r.node[i]
        var best: Float? = null
        for (k in 0 until g.degree(n)) {
            val s = g.segmentAt(n, k)
            if (s == r.segment[i] || s == r.segment[i - 1]) continue
            if (g.oneway[s] && g.a[s] != n) continue
            val m = g.other(s, n)
            val t = RoadGraph.turn(inWay, RoadGraph.bearing(g.x[n], g.y[n], g.x[m], g.y[m]))
            if (best == null || abs(t) < abs(best)) best = t
        }
        return best
    }

    /** "80 m", "350 m", "1.2 km", "14 km". */
    fun distanceText(m: Float): String = when {
        m < 100 -> "${max(0, (m / 10).roundToInt() * 10)} m"
        m < 950 -> "${(m / 50).roundToInt() * 50} m"
        m < 9950 -> "${(m / 100).roundToInt() / 10.0} km"
        else -> "${(m / 1000).roundToInt()} km"
    }

    fun timeText(seconds: Float): String {
        val min = max(1, (seconds / 60).roundToInt())
        return if (min < 60) "$min min" else "${min / 60} h ${min % 60} min"
    }

    /** What to say, or null: once well ahead of a turn and once at it. */
    class Speaker {
        private var turn: Turn? = null
        private var early = false
        private var now = false

        fun say(next: Turn, distance: Float, speedKmh: Float): String? {
            if (turn != next) { turn = next; early = false; now = false }
            val nowAt = max(40f, speedKmh / 3.6f * 4f)
            if (next.kind == TurnKind.ARRIVE) {
                if (now || distance > nowAt) return null
                now = true
                return "You have arrived"
            }
            if (!now && distance <= nowAt) { now = true; early = true; return next.text }
            val earlyAt = max(200f, speedKmh / 3.6f * 15f)
            if (!early && distance <= earlyAt && distance > nowAt * 1.5f) {
                early = true
                return "In ${spoken(distance)}, ${next.text.replaceFirstChar { it.lowercase() }}"
            }
            return null
        }

        private fun spoken(m: Float) = if (m < 950) "${(m / 50).roundToInt() * 50} metres" else "${(m / 100).roundToInt() / 10.0} kilometres"
    }

    /** Where the car is on the route. */
    class Progress(val along: Float, val off: Float, val step: Int)

    /**
     * Puts the car on the route, looking near the last place first so a route that passes the
     * same spot twice keeps its order. [Progress.off] is the distance from the route.
     */
    fun progress(r: RoadGraph.Route, x: Float, y: Float, lastStep: Int): Progress {
        val near = nearest(r, x, y, max(0, lastStep - 3), minOf(r.x.size - 2, lastStep + 60))
        return if (near.off < 40f) near else nearest(r, x, y, 0, r.x.size - 2)
    }

    private fun nearest(r: RoadGraph.Route, x: Float, y: Float, from: Int, to: Int): Progress {
        var best = Progress(0f, Float.MAX_VALUE, from)
        for (i in from..to) {
            val dx = r.x[i + 1] - r.x[i]; val dy = r.y[i + 1] - r.y[i]
            val l2 = dx * dx + dy * dy
            val t = if (l2 > 0f) (((x - r.x[i]) * dx + (y - r.y[i]) * dy) / l2).coerceIn(0f, 1f) else 0f
            val d = RoadGraph.dist(x, y, r.x[i] + t * dx, r.y[i] + t * dy)
            if (d < best.off) best = Progress(r.along[i] + t * (r.along[i + 1] - r.along[i]), d, i)
        }
        return best
    }
}

/** The real road against the map: is the car on a mapped road, and the right way on it (check level A). */
class RoadCheck {
    enum class State { OK, NOT_ON_MAP, WRONG_WAY }

    private var seen = State.OK
    private var since = 0L

    /** The state so far; a change counts only after it has lasted [HOLD_MS]. */
    var state = State.OK
        private set

    fun update(g: RoadGraph, x: Float, y: Float, heading: Float?, speedKmh: Float, accuracyM: Float, nowMs: Long): State {
        val now = if (speedKmh < 12f || accuracyM > 25f) {
            // Slow or an unsure position: say nothing new.
            since = nowMs
            return state
        } else {
            val reach = max(30f, accuracyM * 1.5f)
            val road = g.snap(x, y, reach, heading)
            when {
                road == null -> State.NOT_ON_MAP
                // The snap prefers a road that runs the car's way, so this is the only road here.
                heading != null && road.distance < 15f && g.misalignment(road.segment, heading) > 135f -> State.WRONG_WAY
                else -> State.OK
            }
        }
        if (now != seen) { seen = now; since = nowMs }
        if (nowMs - since >= HOLD_MS || now == State.OK) state = now
        return state
    }

    private companion object {
        const val HOLD_MS = 6_000L
    }
}
