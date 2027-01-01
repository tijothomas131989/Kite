package app.kite.probe.presentation.align

import androidx.lifecycle.ViewModel
import app.kite.probe.domain.model.AlignPicture
import app.kite.probe.domain.model.AlignPin
import app.kite.probe.domain.model.CameraAlignment
import app.kite.probe.domain.model.RoadPoint
import app.kite.probe.domain.repository.AlignmentStore
import app.kite.probe.domain.usecase.AlignDots
import app.kite.probe.domain.usecase.AlignExport
import app.kite.probe.domain.usecase.Bowl
import app.kite.probe.domain.usecase.DotState
import app.kite.probe.domain.usecase.ManualAlign
import app.kite.probe.domain.usecase.OrbitView
import app.kite.probe.domain.usecase.Outlines
import app.kite.probe.domain.usecase.PinWarp
import app.kite.probe.domain.usecase.Point3
import app.kite.probe.domain.usecase.TopView
import kotlin.math.abs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** How the road is looked at: from straight above, or on the 3D bowl from any side. */
enum class AlignMode { TOP, BOWL }

/** Which cameras the picture draws. */
enum class AlignShow { ALL, NEIGHBOURS, ALONE }

/** The steps the arrows move a dot by, with the road the close-up shows at each. */
enum class AlignStep(val metres: Float, val closeSpan: Float, val label: String) {
    FINE(0.001f, 0.4f, "1 mm"),
    MIDDLE(0.01f, 1.0f, "1 cm"),
    COARSE(0.05f, 2.5f, "5 cm"),
}

/** A dot off the road box goes no farther than this from the middle of the car, metres (the 3D views end at 90). */
private const val PIN_LIMIT_M = 100f

private fun onRoad(p: RoadPoint) = Point3(p.x, p.y, 0f)

private fun AlignPin.place() = Point3(x, y, z)

data class AlignUiState(
    val draft: CameraAlignment = ManualAlign.initial(),
    val saved: CameraAlignment = ManualAlign.initial(),
    /** The camera being placed. */
    val camera: Int = 0,
    /** Its selected handle: 0..3 a road box corner, 4..7 its side, 8 onwards an added dot, 100 onwards the outline. */
    val handle: Int = 0,
    val show: AlignShow = AlignShow.ALL,
    val step: AlignStep = AlignStep.MIDDLE,
    /** The road the top view shows; null until its size is known. */
    val view: TopView? = null,
    val mode: AlignMode = AlignMode.TOP,
    /** Where the 3D bowl is looked at from. */
    val orbit: OrbitView = OrbitView(),
    /** The middle of the close-up: still while the dot is nudged, so its movement shows. */
    val anchor: Point3 = onRoad(ManualAlign.DEFAULTS[0][0]),
    /** The next tap on the picture adds a dot. */
    val adding: Boolean = false,
    /** Why the last move or dot was not taken; null when it was. */
    val problem: ManualAlign.DotProblem? = null,
    /** Dots not saved last time were brought back. */
    val restored: Boolean = false,
    /** The selected camera is also laid half over the rest, to compare. */
    val overlap: Boolean = false,
    /** Something was saved since the editor opened. */
    val wrote: Boolean = false,
    /** The selected dot could not be saved alone: offer to save its camera (D184). */
    val needsCamera: Boolean = false,
) {
    /** The draft's placing, worked out once a draft. */
    val rig: ManualAlign.Rig by lazy { ManualAlign.rig(draft) }

    val unsaved: Boolean
        get() = draft.corrected != saved.corrected || draft.fisheye != saved.fisheye || draft.picture != saved.picture ||
            draft.correctedPins != saved.correctedPins || draft.fisheyePins != saved.fisheyePins

    /** How the selected dot stands against what is saved (D184). */
    val dot: DotState get() = AlignDots.state(saved, draft, camera, handle)

    /** How many dots are not as saved. */
    val unsavedDots: Int get() = AlignDots.unsaved(saved, draft)

    /** The camera's added dots. */
    val pins: List<AlignPin> get() = draft.pins[camera]

    /** The selected camera's outline. */
    val outline get() = Outlines.of(camera, draft.picture)

    /** Which outline handle is selected; -1 when none. */
    val outlineHandle: Int get() = if (handle >= ManualAlign.OUTLINE) handle - ManualAlign.OUTLINE else -1

    /** Where among [pins] the selection's dot is; -1 when it has none. */
    val pinIndex: Int
        get() = when {
            outlineHandle >= 0 -> outline.pinOf(pins, outlineHandle)
            handle >= ManualAlign.HANDLES -> (handle - ManualAlign.HANDLES).takeIf { it < pins.size } ?: -1
            else -> -1
        }

    /** The selected dot that holds a piece of picture: added, or a moved outline dot; else null. */
    val pin: AlignPin? get() = pins.getOrNull(pinIndex)

    /** The added dots' places in [pins], in the order they are numbered; moved outline dots are not among them. */
    val added: List<Int> get() = pins.indices.filter { outline.handleOf(pins[it]) < 0 }

    /** Where camera [i]'s outline dot [h] is: where it was put, else where its pixel shows now; null when nowhere. */
    fun outlinePlace(i: Int, h: Int): Point3? {
        val line = Outlines.of(i, draft.picture)
        val held = draft.pins[i].getOrNull(line.pinOf(draft.pins[i], h))
        return if (held != null) Bowl.shown(i, held.place()) else ManualAlign.placeOf(rig, i, line.handles[h].u, line.handles[h].v)
    }

    /** Where the selected dot is: metres round the car, z up. */
    val selected: Point3
        get() = pin?.place()
            ?: (if (outlineHandle >= 0) outlinePlace(camera, outlineHandle) else null)
            ?: onRoad(ManualAlign.handle(draft.quads[camera], if (handle < ManualAlign.HANDLES) handle else 0))

    /** The selected dot as it shows on the 3D views' surface. */
    val shown: Point3 get() = Bowl.shown(camera, selected)

    /** The cameras drawn, bit i. */
    val cameraBits: Int
        get() = when (show) {
            AlignShow.ALL -> 0b1111
            AlignShow.NEIGHBOURS -> ManualAlign.NEIGHBOURS[camera].fold(1 shl camera) { bits, j -> bits or (1 shl j) }
            AlignShow.ALONE -> 1 shl camera
        }
}

/**
 * The alignment editor's state: a draft of the dots, kept until saved or thrown away. A dot is
 * where the user put it: nothing here moves one except the user's drag, arrow or reset, and a
 * move that cannot be taken is refused whole. The draft is also kept on the device after every
 * change (D175), so a car unit that loses its power loses no dots.
 */
class AlignViewModel(private val store: AlignmentStore) : ViewModel() {
    private val _state = MutableStateFlow(AlignUiState())
    val state: StateFlow<AlignUiState> = _state
    private var editing = false

    /** Starts from what is saved, or from dots not saved last time, unless an edit is already open (a turned screen). */
    fun open() {
        if (editing) return
        editing = true
        val saved = store.load()
        val kept = store.draft()
        val start = AlignUiState(draft = kept ?: saved, saved = saved)
        _state.value = start.copy(restored = kept != null && start.unsaved, anchor = start.selected)
    }

    /** Ends the edit; unsaved moves are gone. */
    fun close() {
        editing = false
        store.keepDraft(null)
    }

    /** Saves every dot and switches them on for the reality view. */
    fun save() {
        val next = _state.value.draft.copy(on = true)
        store.save(next)
        _state.update { it.copy(draft = next, saved = next, wrote = true, restored = false, needsCamera = false) }
        keep()
    }

    /**
     * Saves the selected dot alone (D184). An outline dot nobody holds is held where it shows now,
     * so that nothing moves it any more. When the saved dots cannot take this one without the
     * camera's other changes, [AlignUiState.needsCamera] asks to save the camera.
     */
    fun saveDot() {
        var s = _state.value
        if (s.outlineHandle >= 0 && s.pin == null) {
            val at = s.outlinePlace(s.camera, s.outlineHandle) ?: return
            val next = taken(s, placed(s, at))
            _state.value = next
            if (next.problem != null) return
            s = next
        }
        val next = AlignDots.withDot(s.saved, s.draft, s.camera, s.handle)
        if (next == null) {
            _state.update { it.copy(needsCamera = true) }
        } else {
            store.save(next)
            _state.update { it.copy(saved = next, wrote = true, restored = false, problem = null) }
        }
        keep()
    }

    /** Saves all dots of the selected camera, and no other camera's. */
    fun saveCamera() {
        val s = _state.value
        val next = AlignDots.withCamera(s.saved, s.draft, s.camera)
        store.save(next)
        _state.update { it.copy(saved = next, wrote = true, restored = false, needsCamera = false) }
        keep()
    }

    fun keepCamera() = _state.update { it.copy(needsCamera = false) }

    /** Keeps the dots as they stand, in case they are never saved. */
    fun keep() {
        val s = _state.value
        store.keepDraft(if (s.unsaved) s.draft else null)
    }

    /** The close-up centred again on the selection, which is one this state has. */
    private fun AlignUiState.centred(): AlignUiState {
        val gone = if (outlineHandle >= 0) outlinePlace(camera, outlineHandle) == null else handle >= ManualAlign.HANDLES && pin == null
        val s = if (gone) copy(handle = 0) else this
        return s.copy(anchor = s.selected)
    }

    fun select(camera: Int, handle: Int) = _state.update { it.copy(camera = camera, handle = handle, adding = false, problem = null).centred() }

    /** Picks a camera; in 3D the view turns to its side. */
    fun camera(camera: Int) {
        _state.update {
            // A road box or outline dot has its like on every camera; an added one does not.
            val same = it.handle < ManualAlign.HANDLES || it.handle >= ManualAlign.OUTLINE
            it.copy(camera = camera, handle = if (same) it.handle else 0, problem = null).centred()
        }
        if (_state.value.mode == AlignMode.BOWL) faceCamera()
    }

    fun mode(mode: AlignMode) {
        if (_state.value.mode == mode) return
        _state.update { it.copy(mode = mode, problem = null).centred() }
        if (mode == AlignMode.BOWL) faceCamera()
    }

    /** The 3D view looks out over the selected camera's dots. */
    fun faceCamera() = _state.update { it.copy(orbit = OrbitView.facing(it.camera, it.draft.quads[it.camera])) }

    fun orbit(orbit: OrbitView) = _state.update { it.copy(orbit = orbit) }

    fun picture(picture: AlignPicture) {
        _state.update { it.copy(draft = it.draft.copy(picture = picture), problem = null, adding = false).centred() }
        keep()
    }

    fun show(show: AlignShow) = _state.update { it.copy(show = show) }

    fun overlap(on: Boolean) = _state.update { it.copy(overlap = on) }

    fun step(step: AlignStep) = _state.update { it.copy(step = step).centred() }

    /** Moves the selected dot by metres: a road box dot on the road, any other along the surface. */
    fun move(dx: Float, dy: Float) = _state.update { s ->
        if (s.handle < ManualAlign.HANDLES) {
            val quad = ManualAlign.move(s.draft.quads[s.camera], s.handle, dx, dy)
            // Refused whole, and said so: a move that takes no dot with it looks like a lost one.
            if (quad == s.draft.quads[s.camera] && (dx != 0f || dy != 0f)) s.copy(problem = ManualAlign.DotProblem.FOLD)
            else follow(taken(s, s.draft.withQuad(s.camera, quad)))
        } else {
            // Far enough for any place the views show: a dot never jumps to a limit nearer than it is.
            val from = s.shown
            val x = (from.x + dx).coerceIn(-PIN_LIMIT_M, PIN_LIMIT_M)
            val y = (from.y + dy).coerceIn(-PIN_LIMIT_M, PIN_LIMIT_M)
            follow(taken(s, placed(s, Point3(x, y, Bowl.height(x, y)))))
        }
    }

    /** A finger dragged the selected dot to [place] on the surface. */
    fun drag(place: Point3) {
        val s = _state.value
        if (s.handle >= ManualAlign.HANDLES) {
            _state.update { follow(taken(it, placed(it, place))) }
        } else {
            val road = Bowl.roadUnder(s.camera, place) ?: return
            val at = ManualAlign.handle(s.draft.quads[s.camera], s.handle)
            move(road.x - at.x, road.y - at.y)
        }
    }

    /**
     * The draft with the selection's dot at [place], holding the same piece of picture; an outline
     * dot moved for the first time becomes a dot of its own here.
     */
    private fun placed(s: AlignUiState, place: Point3): CameraAlignment {
        val k = s.pinIndex
        val list = if (k >= 0) {
            s.pins.mapIndexed { i, p -> if (i == k) p.copy(x = place.x, y = place.y, z = place.z) else p }
        } else {
            val at = s.outline.handles.getOrNull(s.outlineHandle) ?: return s.draft
            s.pins + AlignPin(place.x, place.y, place.z, at.u, at.v)
        }
        return s.draft.withPins(s.camera, list)
    }

    /**
     * [s] with [next] as its draft, or unchanged with the reason when the dots of the camera could
     * not all be held so. (A draft already broken may be changed, so that it can be put right.)
     */
    private fun taken(s: AlignUiState, next: CameraAlignment): AlignUiState {
        val problem = ManualAlign.problem(next, s.camera)
        return if (problem != null && ManualAlign.problem(s.draft, s.camera) == null) s.copy(problem = problem)
        else s.copy(draft = next, problem = null, restored = false)
    }

    /** The close-up follows only when the dot would leave it. */
    private fun follow(s: AlignUiState): AlignUiState {
        val at = s.selected
        val reach = s.step.closeSpan * 0.35f
        return if (abs(at.x - s.anchor.x) > reach || abs(at.y - s.anchor.y) > reach) s.copy(anchor = at) else s
    }

    /**
     * One press of an arrow: [dirX], [dirY] are −1, 0 or 1, as seen on the screen (in 3D, turned to
     * the car's nearest axis).
     */
    fun nudge(dirX: Int, dirY: Int) {
        val s = _state.value
        val dir = if (s.mode == AlignMode.BOWL) s.orbit.arrow(dirX, dirY) else RoadPoint(dirX.toFloat(), dirY.toFloat())
        move(dir.x * s.step.metres, dir.y * s.step.metres)
    }

    /** After a drag: the close-up is centred again on the dot, and the dots are kept. */
    fun settle() {
        _state.update { it.centred() }
        keep()
    }

    /** Waits for a tap on the picture to add a dot there, or stops waiting. */
    fun adding(on: Boolean) = _state.update {
        if (on && it.pins.size >= PinWarp.MAX_PINS) it.copy(problem = ManualAlign.DotProblem.FULL)
        else it.copy(adding = on, problem = null)
    }

    /**
     * A dot for the camera at [place], holding what it shows there now: the picture does not
     * change until the dot is moved.
     */
    fun addPin(place: Point3) {
        _state.update { s ->
            val pin = ManualAlign.pinAt(s.draft, s.camera, place.x, place.y, place.z)
                ?: return@update s.copy(problem = ManualAlign.DotProblem.UNSEEN)
            val next = taken(s, s.draft.withPins(s.camera, s.pins + pin))
            if (next.problem != null) next else next.copy(adding = false, handle = ManualAlign.HANDLES + next.pins.size - 1).centred()
        }
        keep()
    }

    /**
     * Takes the selection's dot away, from what is saved too: an added dot goes, a held outline
     * dot goes back with the picture.
     */
    fun removePin() {
        val before = _state.value
        val gone = before.pin
        val left = gone?.let { AlignDots.without(before.saved, before.draft.picture, before.camera, it) }
        if (left != null) {
            store.save(left)
            _state.update { it.copy(saved = left, wrote = true) }
        }
        _state.update { s ->
            val k = s.pinIndex
            if (k < 0) s
            else s.copy(
                draft = s.draft.withPins(s.camera, s.pins.filterIndexed { i, _ -> i != k }),
                handle = if (s.outlineHandle >= 0) s.handle else 0,
                problem = null,
            ).centred()
        }
        keep()
    }

    /** The selected dot (or the two ends of the selected side) back to where it started. */
    fun resetHandle() {
        _state.update { s ->
            val start = ManualAlign.DEFAULTS[s.camera]
            val h = s.handle
            if (h >= ManualAlign.HANDLES) return@update s
            val ends = if (h < ManualAlign.CORNERS) setOf(h) else setOf(h - ManualAlign.CORNERS, (h - ManualAlign.CORNERS + 1) % ManualAlign.CORNERS)
            val quad = s.draft.quads[s.camera].mapIndexed { i, p -> if (i in ends) start[i] else p }
            // Refused when going back alone would fold the picture: no other dot is moved for it.
            if (!ManualAlign.usable(quad)) s.copy(problem = ManualAlign.DotProblem.FOLD)
            else taken(s, s.draft.withQuad(s.camera, quad)).centred()
        }
        keep()
    }

    /** The camera's road box back to the start, and its added and outline dots gone. */
    fun resetCamera() {
        _state.update { s ->
            s.copy(draft = s.draft.withQuad(s.camera, ManualAlign.DEFAULTS[s.camera]).withPins(s.camera, emptyList()), problem = null).centred()
        }
        keep()
    }

    /** All four cameras of the picture kind in use. */
    fun resetAll() {
        _state.update { s ->
            var next = s.draft
            for (i in 0 until ManualAlign.CAMERAS) next = next.withQuad(i, ManualAlign.DEFAULTS[i]).withPins(i, emptyList())
            s.copy(draft = next, problem = null).centred()
        }
        keep()
    }

    fun view(view: TopView) = _state.update { it.copy(view = view) }

    /** The dots on the screen, saved or not, as a file's text (see [AlignExport]). */
    fun export(about: String, at: String): String = AlignExport.text(_state.value.draft, about, at)
}
