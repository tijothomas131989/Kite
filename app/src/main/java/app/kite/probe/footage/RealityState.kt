package app.kite.probe.footage

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.domain.usecase.FootageTrack
import app.kite.probe.domain.usecase.KWorld

/**
 * The video open in the reality view (D86) and the movement read from it so far. Kept while
 * the app runs, so going back to the Files page and in again does not read the video twice.
 */
object RealityState {
    var uri: Uri? by mutableStateOf(null)
        private set
    var name: String by mutableStateOf("")
        private set
    /** The movement read so far; replaced when another video is opened. */
    var track: FootageTrack by mutableStateOf(FootageTrack())
        private set
    var progress by mutableFloatStateOf(0f)
    var done by mutableStateOf(false)
    var error: String? by mutableStateOf(null)
    var info: FootageReader.Info? by mutableStateOf(null)
    /** Our own car in the 640×360 picture (255 = car body), once the video is read (D88). */
    var carMask: ByteArray? by mutableStateOf(null)

    /** The measured world of this video (D93), once built or loaded; null before. */
    var world: KWorld.World? by mutableStateOf(null)
    /** What stands in this video's world, as splats (D95): the stored ones, and while the world is built those being built. */
    var splatStore: app.kite.probe.domain.usecase.SplatStore? by mutableStateOf(null)
    var splats: app.kite.probe.domain.usecase.SplatCloud? by mutableStateOf(null)
    /** Its live mesh moments (D108), stored or being built. */
    var meshStore: app.kite.probe.domain.usecase.MeshStore? by mutableStateOf(null)
    /** Building the world: 0..1, or -1 when not building. */
    var worldProgress by mutableFloatStateOf(-1f)
    /** The measured 3D world was asked for (D129, "3D world (test)"): only then is it built. */
    var wantWorld by mutableStateOf(false)
    /** Building it again with every view, for replays (D127): 0..1, or -1 when not. */
    var fullProgress by mutableFloatStateOf(-1f)
    /** Where the video is watched, and whether it plays: the world is built there first (V4.1). */
    @Volatile var watchSec = 0f
    @Volatile var watchPlaying = false

    /** Why there is no world, when building it failed. */
    var worldError: String? by mutableStateOf(null)

    fun open(uri: Uri, name: String) {
        if (uri == this.uri) return
        this.uri = uri
        this.name = name
        track = FootageTrack()
        progress = 0f
        done = false
        error = null
        info = null
        carMask = null
        clearWorld()
    }

    /** Read again from the start (after an error, or a reading that was stopped half way). */
    fun restart() {
        carMask = null
        clearWorld()
        track = FootageTrack()
        progress = 0f
        done = false
        error = null
    }

    private fun clearWorld() {
        world = null
        splats = null
        splatStore?.let { runCatching { it.close() } }
        splatStore = null
        meshStore?.let { runCatching { it.close() } }
        meshStore = null
        worldProgress = -1f
        fullProgress = -1f
        worldError = null
    }
}
