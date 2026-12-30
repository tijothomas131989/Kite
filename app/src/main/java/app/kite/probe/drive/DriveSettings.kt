package app.kite.probe.drive

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** The choices for recording and the car screen. Kept on this device only. */
object DriveSettings {
    private const val PREFS = "drive"
    private var app: Context? = null

    /** Record by itself whenever Kite is opened: for a car unit. Off until switched on. */
    var carMode by mutableStateOf(false)
        private set
    /** The pendrive folder the user picked, as the system's folder address. */
    var treeUri by mutableStateOf<String?>(null)
        private set
    /** The camera that gives the four views; null until found or chosen. */
    var cameraId by mutableStateOf<String?>(null)
        private set
    /** True when [cameraId] was seen to give the 2×2 picture. */
    var cameraIsQuad by mutableStateOf(false)
        private set
    /** When the pendrive is full: true deletes the oldest recordings, false stops. */
    var deleteOldest by mutableStateOf(true)
        private set
    var setupDone by mutableStateOf(false)
        private set
    /** The view Home shows. */
    var homeView by mutableStateOf<String?>(null)
        private set

    @Synchronized
    fun load(context: Context) {
        if (app != null) return
        val c = context.applicationContext
        app = c
        val p = prefs(c)
        carMode = p.getBoolean("carMode", false)
        treeUri = p.getString("tree", null)
        cameraId = p.getString("camera", null)
        cameraIsQuad = p.getBoolean("quad", false)
        deleteOldest = p.getBoolean("deleteOldest", true)
        setupDone = p.getBoolean("setupDone", false)
        homeView = p.getString("homeView", null)
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun edit() = app?.let { prefs(it).edit() }

    fun updateCarMode(on: Boolean) { carMode = on; edit()?.putBoolean("carMode", on)?.apply() }
    fun updateTree(uri: String?) { treeUri = uri; edit()?.putString("tree", uri)?.apply() }
    fun updateCamera(id: String, quad: Boolean) { cameraId = id; cameraIsQuad = quad; edit()?.putString("camera", id)?.putBoolean("quad", quad)?.apply() }
    fun updateDeleteOldest(on: Boolean) { deleteOldest = on; edit()?.putBoolean("deleteOldest", on)?.apply() }
    fun finishSetup() { setupDone = true; edit()?.putBoolean("setupDone", true)?.apply() }
    fun updateHomeView(name: String) { homeView = name; edit()?.putString("homeView", name)?.apply() }
}
