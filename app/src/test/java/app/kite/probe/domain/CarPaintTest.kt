package app.kite.probe.domain

import app.kite.probe.domain.usecase.CarPaint
import org.junit.Assert.assertEquals
import org.junit.Test

class CarPaintTest {
    @Test
    fun colourTextBecomesOpaqueArgb() {
        assertEquals(0xFFB3261E.toInt(), CarPaint.argb("#B3261E"))
        assertEquals(CarPaint.DEFAULT, CarPaint.argb(null))
        assertEquals(CarPaint.DEFAULT, CarPaint.argb("red"))
    }

    @Test
    fun whereThereIsNoPaintTheCarKeepsItsOwnColour() {
        // Tyres, glass and lamps have no paint in the mask picture: any colour leaves them alone.
        val base = intArrayOf(0xFF101010.toInt(), 0x00000000, 0xFFC81E14.toInt())
        for (colour in intArrayOf(0xFFFFFFFF.toInt(), 0xFF0000FF.toInt())) {
            val px = base.copyOf()
            CarPaint.apply(px, IntArray(3) { 0xFF000000.toInt() }, colour)
            assertEquals(base.toList(), px.toList())
        }
    }

    @Test
    fun paintTakesTheChosenColour() {
        val white = intArrayOf(0xFFFFFFFF.toInt())
        val px = intArrayOf(0xFF000000.toInt())
        CarPaint.apply(px, white, 0xFFB3261E.toInt())
        assertEquals(0xFFB3261E.toInt(), px[0])
    }
}
