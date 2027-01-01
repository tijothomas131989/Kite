package app.kite.probe.domain

import app.kite.probe.domain.model.AlignPicture
import app.kite.probe.domain.model.CameraAlignment
import app.kite.probe.domain.model.RoadPoint
import app.kite.probe.domain.usecase.AlignDots
import app.kite.probe.domain.usecase.DotState
import app.kite.probe.domain.usecase.ManualAlign
import app.kite.probe.domain.usecase.Outlines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Saving one dot at a time (D184). */
class AlignDotsTest {
    private val start = ManualAlign.initial()
    private val right = 3

    private fun CameraAlignment.corner(camera: Int, k: Int, dx: Float, dy: Float): CameraAlignment =
        withQuad(camera, quads[camera].mapIndexed { i, p -> if (i == k) RoadPoint(p.x + dx, p.y + dy) else p })

    private fun CameraAlignment.dot(camera: Int, x: Float, y: Float): CameraAlignment =
        withPins(camera, pins[camera] + ManualAlign.pinAt(this, camera, x, y, 0f)!!)

    private fun CameraAlignment.shift(camera: Int, k: Int, dx: Float): CameraAlignment =
        withPins(camera, pins[camera].mapIndexed { i, p -> if (i == k) p.copy(x = p.x + dx) else p })

    @Test
    fun nothingIsSavedBeforeASave() {
        assertEquals(DotState.UNSAVED, AlignDots.state(start, start, right, 0))
        assertEquals(DotState.FREE, AlignDots.state(start, start, right, ManualAlign.OUTLINE))
        assertEquals(0, AlignDots.unsaved(start, start))
    }

    @Test
    fun savingOneCornerLeavesTheOthersAsSaved() {
        val draft = start.corner(right, 0, 0.2f, 0.1f).corner(right, 1, 0.3f, 0f)
        assertEquals(2, AlignDots.unsaved(start, draft))
        val saved = AlignDots.withDot(start, draft, right, 0)!!
        assertTrue(saved.on)
        assertEquals(draft.corrected[right][0], saved.corrected[right][0])
        assertEquals(start.corrected[right][1], saved.corrected[right][1])
        assertEquals(DotState.SAVED, AlignDots.state(saved, draft, right, 0))
        assertEquals(DotState.UNSAVED, AlignDots.state(saved, draft, right, 1))
        // The side between them is saved only when both its ends are.
        assertEquals(DotState.UNSAVED, AlignDots.state(saved, draft, right, ManualAlign.CORNERS))
        assertEquals(1, AlignDots.unsaved(saved, draft))
    }

    @Test
    fun savingOneAddedDotKeepsTheRestAndTheNumbers() {
        val draft = start.dot(right, 1.9f, 0.6f).dot(right, 1.9f, -0.6f).shift(right, 0, 0.1f).shift(right, 1, -0.1f)
        // The second first, then the first: saved in the draft's order all the same.
        var saved = AlignDots.withDot(start, draft, right, ManualAlign.HANDLES + 1)!!
        assertEquals(listOf(draft.pins[right][1]), saved.pins[right])
        assertEquals(DotState.UNSAVED, AlignDots.state(saved, draft, right, ManualAlign.HANDLES))
        saved = AlignDots.withDot(saved, draft, right, ManualAlign.HANDLES)!!
        assertEquals(draft.pins[right], saved.pins[right])
        assertEquals(0, AlignDots.unsaved(saved, draft))
    }

    @Test
    fun savedDotsComeBackFromStorageWhereTheyWerePut() {
        val draft = start.corner(right, 0, 0.123456f, 0.07f).dot(right, 1.9f, 0.6f).shift(right, 0, 0.0987f)
        var saved = AlignDots.withDot(start, draft, right, 0)!!
        saved = AlignDots.withDot(saved, draft, right, ManualAlign.HANDLES)!!
        // As the store writes and reads them.
        val read = saved.copy(
            corrected = saved.corrected.map { ManualAlign.decode(ManualAlign.encode(it))!! },
            correctedPins = saved.correctedPins.map { ManualAlign.decodePins(ManualAlign.encodePins(it)) },
        )
        assertEquals(DotState.SAVED, AlignDots.state(read, draft, right, 0))
        assertEquals(DotState.SAVED, AlignDots.state(read, draft, right, ManualAlign.HANDLES))
        assertEquals(0, AlignDots.unsaved(read, draft))
    }

    @Test
    fun aHeldOutlineDotIsSavedAndPutBackNeedsItGoneFromTheSavedToo() {
        val line = Outlines.of(right, AlignPicture.CORRECTED)
        val at = ManualAlign.placeOf(ManualAlign.rig(start), right, line.handles[5].u, line.handles[5].v)!!
        val draft = start.withPins(right, listOf(app.kite.probe.domain.model.AlignPin(at.x, at.y, at.z, line.handles[5].u, line.handles[5].v)))
        val handle = ManualAlign.OUTLINE + 5
        assertEquals(DotState.UNSAVED, AlignDots.state(start, draft, right, handle))
        val saved = AlignDots.withDot(start, draft, right, handle)!!
        assertEquals(DotState.SAVED, AlignDots.state(saved, draft, right, handle))
        assertEquals(DotState.UNSAVED, AlignDots.state(saved, start, right, handle))
        val left = AlignDots.without(saved, AlignPicture.CORRECTED, right, draft.pins[right][0])
        assertNotNull(left)
        assertEquals(DotState.FREE, AlignDots.state(left!!, start, right, handle))
    }

    @Test
    fun aCornerThatFitsOnlyWithTheOthersIsNotSavedAlone() {
        // Both far corners go far to the right: one alone would cross the other.
        val draft = start.corner(right, 0, 3.0f, 0f).corner(right, 1, 3.0f, 0f)
        assertTrue(ManualAlign.usable(draft.quads[right]))
        assertNull(AlignDots.withDot(start, draft, right, 0))
        val saved = AlignDots.withCamera(start, draft, right)
        assertEquals(draft.corrected[right], saved.corrected[right])
        assertEquals(start.corrected[0], saved.corrected[0])
        assertEquals(DotState.SAVED, AlignDots.state(saved, draft, right, 0))
    }
}
