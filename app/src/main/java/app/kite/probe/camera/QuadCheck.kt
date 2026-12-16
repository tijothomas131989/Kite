package app.kite.probe.camera

import android.content.Context
import android.graphics.BitmapFactory
import app.kite.probe.core.QuadLayout
import java.io.File

/**
 * Reads a saved still small (about 320 px wide) and finds its layout
 * (field report 1: one camera carries the 360° system's 2×2 picture).
 * Tile names the helper picks (Front, Rear, Left, Right) are kept per camera.
 */
object QuadCheck {
    fun check(file: File): QuadLayout.Result? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 320) sample *= 2
        val bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        try {
            val w = bmp.width
            val h = bmp.height
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            for (i in px.indices) {
                val c = px[i]
                px[i] = ((c shr 16 and 0xFF) * 77 + (c shr 8 and 0xFF) * 150 + (c and 0xFF) * 29) shr 8
            }
            QuadLayout.detect(px, w, h)
        } finally {
            bmp.recycle()
        }
    }.getOrNull()

    val NAMES = listOf("?", "Front", "Rear", "Left", "Right")

    fun tileName(context: Context, cameraId: String, tile: Int): String =
        context.getSharedPreferences("cameras", Context.MODE_PRIVATE).getString("tile_${cameraId}_$tile", "?") ?: "?"

    fun nextTileName(context: Context, cameraId: String, tile: Int): String {
        val next = NAMES[(NAMES.indexOf(tileName(context, cameraId, tile)) + 1) % NAMES.size]
        context.getSharedPreferences("cameras", Context.MODE_PRIVATE).edit().putString("tile_${cameraId}_$tile", next).apply()
        return next
    }
}
