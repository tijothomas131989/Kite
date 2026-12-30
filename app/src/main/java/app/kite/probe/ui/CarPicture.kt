package app.kite.probe.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.kite.probe.domain.usecase.CarPaint
import app.kite.probe.log.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Where the studio picture looks at the car from (tools/car/build_car.py). */
enum class CarAngle(val file: String, val label: String) {
    FRONT_LEFT("front_left", "Front left"),
    FRONT("front", "Front"),
    FRONT_RIGHT("front_right", "Front right"),
    RIGHT("right", "Right side"),
    BACK_RIGHT("back_right", "Back right"),
    BACK("back", "Back"),
    BACK_LEFT("back_left", "Back left"),
    LEFT("left", "Left side"),
}

/**
 * The owner's car, a studio picture of Kite's own 3D model (D158) painted in [colourHex].
 * Tyres, glass, lamps and trim keep their colours; only the paint follows.
 */
@Composable
fun CarPicture(angle: CarAngle, colourHex: String?, modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    val argb = CarPaint.argb(colourHex)
    val picture by produceState(CarPictures.ready(angle, argb), angle, argb) {
        value = withContext(Dispatchers.Default) { CarPictures.make(context, angle, argb) }
    }
    Box(modifier.semantics { contentDescription = "Your car, ${angle.label.lowercase()}" }) {
        picture?.let {
            Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.matchParentSize())
        }
    }
}

/** Puts the paint on the pictures, and keeps the last few. */
private object CarPictures {
    private val kept = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun ready(angle: CarAngle, argb: Int): Bitmap? = kept.get("${angle.file}/$argb")

    @Synchronized
    fun make(context: Context, angle: CarAngle, argb: Int): Bitmap? = ready(angle, argb) ?: runCatching {
        fun load(name: String): Bitmap = context.assets.open("car/$name.webp").use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
        } ?: error("cannot decode $name")
        val base = load(angle.file)
        val paint = load("${angle.file}_paint")
        val w = base.width
        val h = base.height
        check(paint.width == w && paint.height == h) { "picture sizes differ" }
        val out = IntArray(w * h)
        base.getPixels(out, 0, w, 0, 0, w, h)
        val add = IntArray(w * h)
        paint.getPixels(add, 0, w, 0, 0, w, h)
        CarPaint.apply(out, add, argb)
        base.recycle()
        paint.recycle()
        Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888).also { kept.put("${angle.file}/$argb", it) }
    }.onFailure { AppLog.i("car", "Car picture ${angle.file}: ${it.message}") }.getOrNull()
}
