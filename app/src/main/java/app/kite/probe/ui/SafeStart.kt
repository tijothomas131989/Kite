package app.kite.probe.ui

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import app.kite.probe.log.AppLog

/**
 * Opens another app (share menu, settings, browser) without ever crashing Kite (D72).
 * Android TV, car head units and stripped phones can lack a share menu or a settings
 * screen; then Kite says so in a short message instead of closing. Always runs on the
 * main thread, so callers may use it from background work.
 */
fun safeStart(context: Context, intent: Intent, what: String): Boolean {
    if (Looper.myLooper() != Looper.getMainLooper()) {
        Handler(Looper.getMainLooper()).post { safeStart(context, intent, what) }
        return true
    }
    return try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) { // ActivityNotFoundException, SecurityException, a too-large intent
        AppLog.i("open", "$what not opened: ${e.javaClass.simpleName}: ${e.message}")
        runCatching { Toast.makeText(context, "This device has no app for $what", Toast.LENGTH_LONG).show() }
        false
    }
}

/** The share menu for [send], or a short message where the device has none. */
fun safeShare(context: Context, send: Intent, title: String, what: String = "sharing"): Boolean =
    safeStart(context, Intent.createChooser(send, title), what)

/**
 * Starts a system picker (files, photos, save-as) without crashing where the device has
 * none, for example Android TV or a car head unit (D72). Returns false and says so.
 */
fun <I> androidx.activity.result.ActivityResultLauncher<I>.launchSafely(context: Context, input: I, what: String = "picking files"): Boolean =
    try {
        launch(input)
        true
    } catch (e: Exception) { // ActivityNotFoundException, or a picker that refuses this input
        AppLog.i("open", "$what not opened: ${e.javaClass.simpleName}: ${e.message}")
        runCatching { Toast.makeText(context, "This device has no app for $what", Toast.LENGTH_LONG).show() }
        false
    }
