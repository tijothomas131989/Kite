package app.kite.probe.ui

import android.graphics.Bitmap
import android.graphics.RectF
import app.kite.probe.domain.model.LandCover
import app.kite.probe.location.TileImagery

/**
 * Satellite pictures and land cover of the tiles on screen, ready to draw
 * (MAP-PLAN M4). Made once per map and theme off the main thread. Rectangles
 * are in map metres; bitmap row 0 is the north edge (the map canvas flips y,
 * so the drawing mirrors each picture).
 */
class ImageryDraw(draw: MapDraw, imagery: List<TileImagery>, dark: Boolean) {
    val rects: Array<RectF> = Array(imagery.size) { i ->
        val t = imagery[i]
        RectF(draw.proj.x(t.west), draw.proj.y(t.south), draw.proj.x(t.east), draw.proj.y(t.north))
    }
    val satellite: Array<Bitmap?> = Array(imagery.size) { imagery[it].satellite }
    val land: Array<Bitmap?> = Array(imagery.size) { i -> imagery[i].landCover?.let { landBitmap(it, dark) } }
    val hasSatellite = satellite.any { it != null }
    val hasLand = land.any { it != null }

    companion object {
        /** Land cover is drawn at half its resolution (about 20 m): enough under the map's own colours. */
        private const val STEP = 2

        private fun landBitmap(lc: LandCover, dark: Boolean): Bitmap {
            val w = (lc.width + STEP - 1) / STEP
            val h = (lc.height + STEP - 1) / STEP
            val px = IntArray(w * h)
            val colours = landColours(dark)
            for (r in 0 until h) {
                val row = (r * STEP) * lc.width
                for (c in 0 until w) {
                    val cls = lc.classes[row + c * STEP].toInt() and 0xFF
                    px[r * w + c] = colours[cls]
                }
            }
            val b = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            b.setPixels(px, 0, w, 0, 0, w, h)
            return b
        }

        /** Colour per WorldCover class, matching the map's own land-use colours. */
        private fun landColours(dark: Boolean): IntArray {
            val land = if (dark) 0xFF17202A.toInt() else 0xFFF2EFE9.toInt()
            val c = IntArray(256) { land }
            c[LandCover.TREES] = if (dark) 0xFF183324.toInt() else 0xFFC5DDB5.toInt()
            c[LandCover.SHRUBS] = if (dark) 0xFF1E3326.toInt() else 0xFFD6E6C3.toInt()
            c[LandCover.GRASS] = if (dark) 0xFF20362A.toInt() else 0xFFDDEFC8.toInt()
            c[LandCover.CROPS] = if (dark) 0xFF263526.toInt() else 0xFFEEF0D5.toInt()
            c[LandCover.BUILT_UP] = if (dark) 0xFF222A35.toInt() else 0xFFE4E1DE.toInt()
            c[LandCover.BARE] = if (dark) 0xFF2A2A2A.toInt() else 0xFFEDE6DA.toInt()
            c[LandCover.SNOW] = if (dark) 0xFF3A4048.toInt() else 0xFFFFFFFF.toInt()
            c[LandCover.WATER] = if (dark) 0xFF1D4E78.toInt() else 0xFFAAD3DF.toInt()
            c[LandCover.WETLAND] = if (dark) 0xFF1E3F48.toInt() else 0xFFC8E3DC.toInt()
            c[LandCover.MANGROVES] = if (dark) 0xFF183A30.toInt() else 0xFFB5D6C0.toInt()
            c[LandCover.MOSS] = if (dark) 0xFF2A3A30.toInt() else 0xFFE0E8D0.toInt()
            return c
        }
    }
}
