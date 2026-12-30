package app.kite.probe.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class CameraTurnTest {
    @Test
    fun onlyACarUnitsImpossibleTurnIsUndone() {
        assertEquals(90, CameraTurn.toUndo(90, naturalLandscape = true))
        assertEquals(270, CameraTurn.toUndo(270, naturalLandscape = true))
        assertEquals(0, CameraTurn.toUndo(180, naturalLandscape = true))
        assertEquals(0, CameraTurn.toUndo(0, naturalLandscape = true))
        assertEquals(0, CameraTurn.toUndo(90, naturalLandscape = false))
    }

    @Test
    fun undoingAQuarterTurnMovesEachCornerOneStepRound() {
        // Android turned the picture 90° clockwise, so the copy's top left is read from the turned picture's top right.
        assertArrayEquals(floatArrayOf(1f, 1f), CameraTurn.corners(90).copyOfRange(4, 6), 0f)
        assertArrayEquals(floatArrayOf(0f, 0f), CameraTurn.corners(270).copyOfRange(4, 6), 0f)
        assertArrayEquals(floatArrayOf(0f, 1f), CameraTurn.corners(0).copyOfRange(4, 6), 0f)
    }
}
