package app.kite.probe.log

import android.util.Log

/**
 * What the app did, in plain words, one line per event. Every line goes to
 * Android's log and to the recorder's journal (Settings → Diagnostics), which
 * the report carries. Generous on purpose: a failed field test must still
 * explain itself.
 */
object AppLog {
    /** Set once at start by the recorder. */
    @Volatile var sink: ((String, String) -> Unit)? = null

    fun i(tag: String, message: String) {
        Log.i("Kite/$tag", message)
        sink?.invoke(tag, message)
    }
}
