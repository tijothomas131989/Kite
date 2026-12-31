package app.kite.probe.presentation.align

import androidx.lifecycle.ViewModel
import app.kite.probe.domain.model.AlignPicture
import app.kite.probe.domain.model.CameraAlignment
import app.kite.probe.domain.model.RoadPoint
import app.kite.probe.domain.repository.AlignmentStore
import app.kite.probe.domain.usecase.AlignExport
import app.kite.probe.domain.usecase.ManualAlign
import app.kite.probe.domain.usecase.OrbitView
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

data class AlignUiState(
    val draft: CameraAlignment = ManualAlign.initial(),
    val saved: CameraAlignment = ManualAlign.initial(),
    /** The camera being placed. */
    val camera: Int = 0,
    /** Its selected handle: 0..3 a corner, 4..7 a side. */
    val handle: Int = 0,
    val show: AlignShow = AlignShow.ALL,
    val step: AlignStep = AlignStep.MIDDLE,
    /** The road the top view shows; null until its size is known. */
    val view: TopView? = null,
    val mode: AlignMode = AlignMode.TOP,
    /** Where the 3D bowl is looked at from. */
    val orbit: OrbitView = OrbitView(),
    /** The middle of the close-up: still while the dot is nudged, so its movement shows. */
    val anchor: RoadPoint = ManualAlign.DEFAULTS[0][0],
) {
    val unsaved: Boolean get() = draft.corrected != saved.corrected || draft.fisheye != saved.fisheye || draft.picture != saved.picture
    val selected: RoadPoint get() = ManualAlign.handle(draft.quads[camera], handle)

    /** The cameras drawn, bit i. */
    val cameraBits: Int
        get() = when (show) {
            AlignShow.ALL -> 0b1111
            AlignShow.NEIGHBOURS -> ManualAlign.NEIGHBOURS[camera].fold(1 shl camera) { bits, j -> bits or (1 shl j) }
            AlignShow.ALONE -> 1 shl camera
        }
}

/** The alignment editor's state: a draft of the dots, kept until saved or thrown away. */
class AlignViewModel(private val store: AlignmentStore) : ViewModel() {
    private val _state = MutableStateFlow(AlignUiState())
    val state: StateFlow<AlignUiState> = _state
    private var editing = false

    /** Starts from what is saved, unless an edit is already open (a turned screen). */
    fun open() {
        if (editing) return
        editing = true
        val saved = store.load()
        _state.value = AlignUiState(draft = saved, saved = saved).let { it.copy(anchor = it.selected) }
    }

    /** Ends the edit; unsaved moves are gone. */
    fun close() {
        editing = false
    }

    /** Saves the draft and switches it on for the reality view. */
    fun save() {
        val next = _state.value.draft.copy(on = true)
        store.save(next)
        _state.update { it.copy(draft = next, saved = next) }
    }

    fun select(camera: Int, handle: Int) = _state.update { s ->
        s.copy(camera = camera, handle = handle).let { it.copy(anchor = it.selected) }
    }

    /** Picks a camera; in 3D the view turns to its side. */
    fun camera(camera: Int) {
        select(camera, _state.value.handle)
        if (_state.value.mode == AlignMode.BOWL) faceCamera()
    }

    fun mode(mode: AlignMode) {
        if (_state.value.mode == mode) return
        _state.update { it.copy(mode = mode, anchor = it.selected) }
        if (mode == AlignMode.BOWL) faceCamera()
    }

    /** The 3D view looks out over the selected camera's dots. */
    fun faceCamera() = _state.update { it.copy(orbit = OrbitView.facing(it.camera, it.draft.quads[it.camera])) }

    fun orbit(orbit: OrbitView) = _state.update { it.copy(orbit = orbit) }

    fun picture(picture: AlignPicture) = _state.update { s ->
        s.copy(draft = s.draft.copy(picture = picture)).let { it.copy(anchor = it.selected) }
    }

    fun show(show: AlignShow) = _state.update { it.copy(show = show) }

    fun step(step: AlignStep) = _state.update { it.copy(step = step, anchor = it.selected) }

    /** Moves the selected dot or side by metres on the road. */
    fun move(dx: Float, dy: Float) = _state.update { s ->
        val next = s.draft.withQuad(s.camera, ManualAlign.move(s.draft.quads[s.camera], s.handle, dx, dy))
        val moved = s.copy(draft = next)
        // The close-up follows only when the dot would leave it.
        val at = moved.selected
        val reach = s.step.closeSpan * 0.35f
        if (abs(at.x - s.anchor.x) > reach || abs(at.y - s.anchor.y) > reach) moved.copy(anchor = at) else moved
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

    /** The close-up is centred again on the selected dot (after a drag). */
    fun settle() = _state.update { it.copy(anchor = it.selected) }

    /** The selected dot (or the two ends of the selected side) back to where it started. */
    fun resetHandle() = _state.update { s ->
        val start = ManualAlign.DEFAULTS[s.camera]
        val h = s.handle
        val ends = if (h < ManualAlign.CORNERS) setOf(h) else setOf(h - ManualAlign.CORNERS, (h - ManualAlign.CORNERS + 1) % ManualAlign.CORNERS)
        val quad = s.draft.quads[s.camera].mapIndexed { i, p -> if (i in ends) start[i] else p }
        // Going back alone could fold the picture when the others are far away: then the whole camera goes back.
        val next = s.draft.withQuad(s.camera, if (ManualAlign.usable(quad)) quad else start)
        s.copy(draft = next).let { it.copy(anchor = it.selected) }
    }

    fun resetCamera() = _state.update { s ->
        s.copy(draft = s.draft.withQuad(s.camera, ManualAlign.DEFAULTS[s.camera])).let { it.copy(anchor = it.selected) }
    }

    /** All four cameras of the picture kind in use. */
    fun resetAll() = _state.update { s ->
        var next = s.draft
        for (i in 0 until ManualAlign.CAMERAS) next = next.withQuad(i, ManualAlign.DEFAULTS[i])
        s.copy(draft = next).let { it.copy(anchor = it.selected) }
    }

    fun view(view: TopView) = _state.update { it.copy(view = view) }

    /** The dots on the screen, saved or not, as a file's text (see [AlignExport]). */
    fun export(about: String, at: String): String = AlignExport.text(_state.value.draft, about, at)
}
