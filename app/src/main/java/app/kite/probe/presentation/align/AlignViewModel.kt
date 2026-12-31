package app.kite.probe.presentation.align

import androidx.lifecycle.ViewModel
import app.kite.probe.domain.model.AlignPicture
import app.kite.probe.domain.model.AlignPin
import app.kite.probe.domain.model.CameraAlignment
import app.kite.probe.domain.model.RoadPoint
import app.kite.probe.domain.repository.AlignmentStore
import app.kite.probe.domain.usecase.AlignExport
import app.kite.probe.domain.usecase.Bowl
import app.kite.probe.domain.usecase.ManualAlign
import app.kite.probe.domain.usecase.OrbitView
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

/** An added dot goes no farther than this from the middle of the car, metres (the 3D views end at 90). */
private const val PIN_LIMIT_M = 100f

private fun onRoad(p: RoadPoint) = Point3(p.x, p.y, 0f)

data class AlignUiState(
    val draft: CameraAlignment = ManualAlign.initial(),
    val saved: CameraAlignment = ManualAlign.initial(),
    /** The camera being placed. */
    val camera: Int = 0,
    /** Its selected handle: 0..3 a corner, 4..7 a side, 8 onwards an added dot. */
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
) {
    val unsaved: Boolean
        get() = draft.corrected != saved.corrected || draft.fisheye != saved.fisheye || draft.picture != saved.picture ||
            draft.correctedPins != saved.correctedPins || draft.fisheyePins != saved.fisheyePins

    /** The camera's added dots. */
    val pins: List<AlignPin> get() = draft.pins[camera]

    /** The added dot selected; null when a corner or side is. */
    val pin: AlignPin? get() = pins.getOrNull(handle - ManualAlign.HANDLES)

    /** Where the selected dot is kept: metres round the car, z up. */
    val selected: Point3
        get() = pin?.let { Point3(it.x, it.y, it.z) } ?: onRoad(ManualAlign.handle(draft.quads[camera], handle.coerceAtMost(ManualAlign.HANDLES - 1)))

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

    /** Saves the draft and switches it on for the reality view. */
    fun save() {
        val next = _state.value.draft.copy(on = true)
        store.save(next)
        _state.update { it.copy(draft = next, saved = next) }
    }

    /** Keeps the dots as they stand, in case they are never saved. */
    fun keep() {
        val s = _state.value
        store.keepDraft(if (s.unsaved) s.draft else null)
    }

    /** The close-up centred again on the selection, which is one this state has. */
    private fun AlignUiState.centred(): AlignUiState {
        val s = if (handle >= ManualAlign.HANDLES && pin == null) copy(handle = 0) else this
        return s.copy(anchor = s.selected)
    }

    fun select(camera: Int, handle: Int) = _state.update { it.copy(camera = camera, handle = handle, adding = false, problem = null).centred() }

    /** Picks a camera; in 3D the view turns to its side. */
    fun camera(camera: Int) {
        _state.update {
            it.copy(camera = camera, handle = if (it.handle < ManualAlign.HANDLES) it.handle else 0, problem = null).centred()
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

    fun step(step: AlignStep) = _state.update { it.copy(step = step).centred() }

    /** Moves the selected dot or side by metres on the road. */
    fun move(dx: Float, dy: Float) = _state.update { s ->
        if (s.pin == null) {
            val quad = ManualAlign.move(s.draft.quads[s.camera], s.handle, dx, dy)
            follow(taken(s, s.draft.withQuad(s.camera, quad)))
        } else {
            // In 3D from where the dot shows on the bowl; from above from the road it shows.
            val from = if (s.mode == AlignMode.BOWL) Bowl.shown(s.camera, s.selected) else Bowl.roadUnder(s.camera, s.selected)?.let(::onRoad)
            if (from == null) {
                // Up on the wall, so not in the view from above: the screen says so.
                s
            } else {
                // Far enough for any place the views show: a dot never jumps to a limit nearer than it is.
                val x = (from.x + dx).coerceIn(-PIN_LIMIT_M, PIN_LIMIT_M)
                val y = (from.y + dy).coerceIn(-PIN_LIMIT_M, PIN_LIMIT_M)
                follow(taken(s, placed(s, Point3(x, y, if (s.mode == AlignMode.BOWL) Bowl.height(x, y) else 0f))))
            }
        }
    }

    /** Puts the selected added dot at [place] (a finger dragged it over the bowl). */
    fun movePin(place: Point3) = _state.update { s -> if (s.pin == null) s else follow(taken(s, placed(s, place))) }

    /** The draft with the selected added dot at [place], holding the same piece of picture. */
    private fun placed(s: AlignUiState, place: Point3): CameraAlignment {
        val k = s.handle - ManualAlign.HANDLES
        val list = s.pins.mapIndexed { i, p -> if (i == k) p.copy(x = place.x, y = place.y, z = place.z) else p }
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

    /** Takes the selected added dot away; its piece of picture goes back. */
    fun removePin() {
        _state.update { s ->
            val k = s.handle - ManualAlign.HANDLES
            if (s.pin == null) s
            else s.copy(draft = s.draft.withPins(s.camera, s.pins.filterIndexed { i, _ -> i != k }), handle = 0, problem = null).centred()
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

    /** The camera's corner dots back to the start, and its added dots gone. */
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
