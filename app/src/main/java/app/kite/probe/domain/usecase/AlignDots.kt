package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.AlignPin
import app.kite.probe.domain.model.CameraAlignment
import app.kite.probe.domain.model.RoadPoint
import kotlin.math.abs

/** Where one dot of the editor stands against what is saved. */
enum class DotState {
    /** Saved where it is shown. */
    SAVED,
    /** Moved, added or never saved. */
    UNSAVED,
    /** An outline dot nobody holds: it goes where the picture goes. */
    FREE,
}

/**
 * Saving one dot at a time (D184): the dot's own coordinates go into what is saved, and every
 * other dot there stays as it was. Dots are the road box corners (a side is its two corners) and
 * the dots that hold a pixel of the picture; such a dot is known again by that pixel, which a
 * move never changes.
 */
object AlignDots {
    /** Saved coordinates are written with four decimals. */
    private const val SAME_M = 0.001f
    private const val SAME_PX = 0.005f

    fun sameDot(a: AlignPin, b: AlignPin): Boolean = abs(a.u - b.u) < SAME_PX && abs(a.v - b.v) < SAME_PX

    private fun samePlace(a: AlignPin, b: AlignPin): Boolean =
        abs(a.x - b.x) < SAME_M && abs(a.y - b.y) < SAME_M && abs(a.z - b.z) < SAME_M

    private fun samePoint(a: RoadPoint, b: RoadPoint): Boolean = abs(a.x - b.x) < SAME_M && abs(a.y - b.y) < SAME_M

    /** The road box corners handle [handle] stands for: itself, or the two ends of a side. */
    private fun corners(handle: Int): IntArray =
        if (handle < ManualAlign.CORNERS) intArrayOf(handle)
        else intArrayOf(handle - ManualAlign.CORNERS, (handle - ManualAlign.CORNERS + 1) % ManualAlign.CORNERS)

    /** The dot of [alignment] that handle [handle] of [camera] stands for; null when no dot is held there. */
    fun pin(alignment: CameraAlignment, camera: Int, handle: Int): AlignPin? {
        val pins = alignment.pins[camera]
        return when {
            handle >= ManualAlign.OUTLINE -> pins.getOrNull(Outlines.of(camera, alignment.picture).pinOf(pins, handle - ManualAlign.OUTLINE))
            handle >= ManualAlign.HANDLES -> pins.getOrNull(handle - ManualAlign.HANDLES)
            else -> null
        }
    }

    /** How handle [handle] of [camera], as [draft] shows it, stands against [saved]. */
    fun state(saved: CameraAlignment, draft: CameraAlignment, camera: Int, handle: Int): DotState {
        val used = saved.on && saved.picture == draft.picture
        // What is saved for the picture kind on the screen.
        val kept = saved.copy(picture = draft.picture)
        if (handle < ManualAlign.HANDLES) {
            val same = corners(handle).all { samePoint(kept.quads[camera][it], draft.quads[camera][it]) }
            return if (used && same) DotState.SAVED else DotState.UNSAVED
        }
        val pin = pin(draft, camera, handle)
        if (pin == null) {
            // An outline dot put back is free only once the saved dots let it go too.
            return if (used && pin(kept, camera, handle) != null) DotState.UNSAVED else DotState.FREE
        }
        val held = kept.pins[camera].any { sameDot(it, pin) && samePlace(it, pin) }
        return if (used && held) DotState.SAVED else DotState.UNSAVED
    }

    /**
     * [saved] with handle [handle] of [camera] as [draft] has it, switched on, and nothing else
     * changed. Null when the saved dots cannot hold it so without the camera's other changes.
     */
    fun withDot(saved: CameraAlignment, draft: CameraAlignment, camera: Int, handle: Int): CameraAlignment? {
        val kept = saved.copy(on = true, picture = draft.picture)
        val next = if (handle < ManualAlign.HANDLES) {
            val moved = corners(handle)
            kept.withQuad(camera, kept.quads[camera].mapIndexed { i, p -> if (i in moved) draft.quads[camera][i] else p })
        } else {
            val pin = pin(draft, camera, handle) ?: return null
            val old = kept.pins[camera]
            val list = if (old.any { sameDot(it, pin) }) old.map { if (sameDot(it, pin)) pin else it } else old + pin
            // In the draft's order, so the added dots keep their numbers.
            val order = draft.pins[camera]
            kept.withPins(camera, list.sortedBy { p -> order.indexOfFirst { sameDot(it, p) }.let { if (it < 0) order.size else it } })
        }
        return next.takeIf { holds(it, camera) }
    }

    /** [saved] with the whole camera as [draft] has it, switched on. */
    fun withCamera(saved: CameraAlignment, draft: CameraAlignment, camera: Int): CameraAlignment =
        saved.copy(on = true, picture = draft.picture).withQuad(camera, draft.quads[camera]).withPins(camera, draft.pins[camera])

    /** [saved] without the dot [gone] of [camera] in [picture]'s kind; null when it had no such dot, or cannot stand without it. */
    fun without(saved: CameraAlignment, picture: app.kite.probe.domain.model.AlignPicture, camera: Int, gone: AlignPin): CameraAlignment? {
        val kind = saved.copy(picture = picture)
        val old = kind.pins[camera]
        if (old.none { sameDot(it, gone) }) return null
        val next = kind.withPins(camera, old.filterNot { sameDot(it, gone) })
        return next.takeIf { holds(it, camera) }?.copy(picture = saved.picture)
    }

    private fun holds(alignment: CameraAlignment, camera: Int): Boolean =
        ManualAlign.usable(alignment.quads[camera]) && ManualAlign.problem(alignment, camera) == null

    /** How many dots of [draft]'s picture kind differ from [saved]: moved, added or removed. */
    fun unsaved(saved: CameraAlignment, draft: CameraAlignment): Int {
        val kept = saved.copy(picture = draft.picture)
        var n = 0
        for (i in 0 until ManualAlign.CAMERAS) {
            n += (0 until ManualAlign.CORNERS).count { !samePoint(kept.quads[i][it], draft.quads[i][it]) }
            n += draft.pins[i].count { p -> kept.pins[i].none { sameDot(it, p) && samePlace(it, p) } }
            n += kept.pins[i].count { p -> draft.pins[i].none { sameDot(it, p) } }
        }
        return n
    }
}
