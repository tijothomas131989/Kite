package app.kite.probe.location

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.domain.usecase.TrackBuffer

/**
 * The live track since Kite started (plan 3.9). Memory only: about 4 000
 * points, oldest dropped first. GPS logging to files is unchanged.
 */
object TrackStore {
    const val MIN_STEP_M = 5.0
    const val MAX_ACCURACY_M = 50f

    val track = TrackBuffer(4000)

    /** Bumped on every added point, so the Map page redraws. */
    var version by mutableIntStateOf(0)
        private set

    /** Called by [GpsMonitor] on the main thread for every fix. */
    fun onFix(f: GpsFix) {
        if ((f.accuracyM ?: 0f) > MAX_ACCURACY_M) return
        if (track.add(f.latitude, f.longitude, MIN_STEP_M)) version++
    }
}
