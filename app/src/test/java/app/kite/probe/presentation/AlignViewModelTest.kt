package app.kite.probe.presentation

import app.kite.probe.domain.model.CameraAlignment
import app.kite.probe.domain.model.RoadPoint
import app.kite.probe.domain.repository.AlignmentStore
import app.kite.probe.domain.usecase.DotState
import app.kite.probe.domain.usecase.ManualAlign
import app.kite.probe.presentation.align.AlignViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The editor as it is used: move, save, leave, come back. */
class AlignViewModelTest {
    /** Keeps what it is given as the device store does: written out with four decimals. */
    private class Memory : AlignmentStore {
        var kept = ManualAlign.initial()
        private var unfinished: CameraAlignment? = null
        private fun written(a: CameraAlignment) = a.copy(
            corrected = a.corrected.map { ManualAlign.decode(ManualAlign.encode(it))!! },
            fisheye = a.fisheye.map { ManualAlign.decode(ManualAlign.encode(it))!! },
            correctedPins = a.correctedPins.map { ManualAlign.decodePins(ManualAlign.encodePins(it)) },
            fisheyePins = a.fisheyePins.map { ManualAlign.decodePins(ManualAlign.encodePins(it)) },
        )
        override fun load() = kept
        override fun save(alignment: CameraAlignment) { kept = written(alignment) }
        override fun draft() = unfinished
        override fun keepDraft(alignment: CameraAlignment?) { unfinished = alignment?.let(::written) }
    }

    private fun editor(store: Memory) = AlignViewModel(store).also { it.open() }

    private fun assertNear(a: RoadPoint, b: RoadPoint) {
        assertEquals(a.x, b.x, 0.001f)
        assertEquals(a.y, b.y, 0.001f)
    }

    @Test
    fun aDotSavedByItselfIsThereNextTimeAndAnotherNotSavedIsNot() {
        val store = Memory()
        var vm = editor(store)
        vm.select(3, 0)
        vm.move(0.2f, 0.1f)
        vm.saveDot()
        assertEquals(DotState.SAVED, vm.state.value.dot)
        val put = vm.state.value.draft.corrected[3][0]
        vm.select(3, 2)
        vm.move(0.1f, 0f)
        assertEquals(DotState.UNSAVED, vm.state.value.dot)
        assertEquals(1, vm.state.value.unsavedDots)
        assertTrue(vm.state.value.wrote)
        // "Leave without saving?": the other dot goes, the saved one stays.
        vm.close()
        vm = editor(store)
        assertTrue(store.kept.on)
        assertNear(put, vm.state.value.draft.corrected[3][0])
        assertNear(ManualAlign.DEFAULTS[3][2], vm.state.value.draft.corrected[3][2])
        assertFalse(vm.state.value.wrote)
    }

    @Test
    fun powerLostKeepsTheSavedDotAndTheUnsavedOne() {
        val store = Memory()
        var vm = editor(store)
        vm.select(3, 0)
        vm.move(0.2f, 0f)
        vm.saveDot()
        vm.select(3, 2)
        vm.move(0.1f, 0f)
        vm.settle()
        // No close(): a new editor over the same storage.
        vm = editor(store)
        assertNear(RoadPoint(ManualAlign.DEFAULTS[3][2].x + 0.1f, ManualAlign.DEFAULTS[3][2].y), vm.state.value.draft.corrected[3][2])
        assertNear(RoadPoint(ManualAlign.DEFAULTS[3][0].x + 0.2f, ManualAlign.DEFAULTS[3][0].y), store.kept.corrected[3][0])
        assertTrue(vm.state.value.restored)
    }

    @Test
    fun anOutlineDotSavedWithoutMovingStaysWhenOthersMove() {
        val store = Memory()
        val vm = editor(store)
        vm.select(3, ManualAlign.OUTLINE + 5)
        assertEquals(DotState.FREE, vm.state.value.dot)
        val at = vm.state.value.selected
        vm.saveDot()
        assertEquals(DotState.SAVED, vm.state.value.dot)
        vm.select(3, 0)
        vm.move(0.1f, 0.1f)
        assertNull(vm.state.value.problem)
        vm.select(3, ManualAlign.OUTLINE + 5)
        val now = vm.state.value.selected
        assertEquals(at.x, now.x, 0.001f)
        assertEquals(at.y, now.y, 0.001f)
        assertEquals(DotState.SAVED, vm.state.value.dot)
    }

    @Test
    fun aRemovedDotIsGoneFromWhatIsSavedToo() {
        val store = Memory()
        val vm = editor(store)
        vm.select(3, 0)
        vm.addPin(app.kite.probe.domain.usecase.Point3(1.9f, 0.6f, 0f))
        vm.saveDot()
        assertEquals(1, store.kept.correctedPins[3].size)
        vm.removePin()
        assertTrue(store.kept.correctedPins[3].isEmpty())
        assertEquals(0, vm.state.value.unsavedDots)
    }

    @Test
    fun aMoveThatCannotBeTakenSaysSo() {
        val vm = editor(Memory())
        vm.select(3, 0)
        vm.move(5f, 0f)
        assertEquals(ManualAlign.DotProblem.FOLD, vm.state.value.problem)
        assertNear(ManualAlign.DEFAULTS[3][0], vm.state.value.draft.corrected[3][0])
    }

    @Test
    fun saveAllSavesEveryDot() {
        val store = Memory()
        val vm = editor(store)
        vm.select(0, 0)
        vm.move(-0.2f, 0f)
        vm.select(3, 2)
        vm.move(0.1f, 0f)
        vm.save()
        assertFalse(vm.state.value.unsaved)
        assertEquals(0, vm.state.value.unsavedDots)
        assertEquals(DotState.SAVED, vm.state.value.dot)
    }
}
