package app.kite.probe.profile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.util.AtomicFile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.media.ExifInterface
import app.kite.probe.log.AppLog
import java.io.ByteArrayOutputStream
import java.io.File

/** The owner's profile (plan 4.3). On the device only; in backups when the user makes one (D59). */
data class Profile(
    val name: String = "",
    val phone: String = "",
    val email: String = "",
    /** CLDR region code, for example "IN". */
    val country: String = "IN",
    /** CLDR subdivision code without the country, for example "KL". */
    val state: String = "",
    val district: String = "",
    val city: String = "",
    val pin: String = "",
)

object ProfileStore {
    const val PREFS = "profile"
    const val PHOTO = "profile_photo.jpg"

    var profile by mutableStateOf(Profile())
        private set

    /** Bumped when the photo changes, so screens reload it. */
    var photoVersion by mutableStateOf(0)
        private set

    fun load(context: Context) {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        fun s(k: String) = p.getString(k, "") ?: ""
        profile = Profile(s("name"), s("phone"), s("email"), p.getString("country", "IN") ?: "IN", s("state"), s("district"), s("city"), s("pin"))
    }

    fun save(context: Context, new: Profile) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("name", new.name.trim()).putString("phone", new.phone.trim()).putString("email", new.email.trim())
            .putString("country", new.country).putString("state", new.state).putString("district", new.district.trim())
            .putString("city", new.city.trim()).putString("pin", new.pin.trim())
            .apply()
        profile = new
        // Only which fields are filled, never their contents.
        AppLog.i("profile", "Saved; filled: " + listOf("name" to new.name, "phone" to new.phone, "email" to new.email, "state" to new.state, "district" to new.district, "city" to new.city, "pin" to new.pin).filter { it.second.isNotBlank() }.joinToString { it.first })
    }

    fun photoFile(context: Context) = File(context.applicationContext.filesDir, PHOTO)

    /** Decoded photo, or null. Call off the main thread. */
    fun photo(context: Context): Bitmap? = photoFile(context).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

    /** Copies a picked picture as a small JPEG (at most 512 px), turned upright. Call off the main thread. */
    fun setPhoto(context: Context, uri: Uri) {
        val cr = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 512) sample *= 2
        val raw = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            ?: error("Not a picture")
        val turn = runCatching {
            cr.openInputStream(uri)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            }
        }.getOrNull() ?: 0f
        val scale = minOf(1f, 512f / maxOf(raw.width, raw.height))
        val m = Matrix().apply { postScale(scale, scale); postRotate(turn) }
        val small = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, m, true)
        val bytes = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        val f = AtomicFile(photoFile(context))
        val out = f.startWrite()
        try {
            out.write(bytes)
            f.finishWrite(out)
        } catch (e: Exception) {
            f.failWrite(out)
            throw e
        }
        photoVersion++
        AppLog.i("profile", "Photo set, ${small.width}x${small.height}, ${bytes.size} bytes")
    }

    fun removePhoto(context: Context) {
        AtomicFile(photoFile(context)).delete()
        photoVersion++
    }
}
