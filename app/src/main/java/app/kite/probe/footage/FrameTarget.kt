package app.kite.probe.footage

import android.view.Surface

/** Where a [FrameDecoder] draws its frames: a GPU texture, taken in on the thread that owns it. */
interface FrameTarget {
    val surface: Surface

    /** Waits up to [timeoutMs] for the frame the decoder just drew and takes it in; false if none came. */
    fun await(timeoutMs: Long): Boolean
}
