package app.kite.probe.drive

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.domain.repository.DiagnosticsRepository
import app.kite.probe.domain.usecase.DiagnosticsRules
import app.kite.probe.log.AppLog

/** The choices for recording and the car screen. Kept on this device only. */
object DriveSettings {
    private const val PREFS = "drive"
    private const val VIEW_STEP = "view:"
    private var app: Context? = null

    /** The recorder: it remembers a view that was starting when Kite ended. Set before [load]. */
    var diagnostics: DiagnosticsRepository? = null
    private var starting: String? = null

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
        // Kite ended while a picture view was starting: open "My car" instead of ending again.
        val recorder = diagnostics ?: return
        val closed = recorder.previousSteps.firstOrNull { it.startsWith(VIEW_STEP) }?.removePrefix(VIEW_STEP)
        val guard = DiagnosticsRules.viewGuard(closed != null, recorder.previousEnd, p.getInt("viewStrikes", 0))
        p.edit().putInt("viewStrikes", guard.strikes).apply()
        if (guard.fallBack) {
            fellBack = true
            viewBefore = homeView
            homeView = "CAR"
            p.edit().putString("homeView", "CAR").apply()
            AppLog.i("home", "Kite ended while opening the $closed view: opening My car this time")
        }
    }

    private var fellBack = false
    private var viewBefore: String? = null

    /** A picture view (map or camera) is starting. On disk at once, so it survives a crash. */
    fun viewStarting(name: String) {
        viewSettled()
        starting = name
        diagnostics?.stepStarted(VIEW_STEP + name)
    }

    /** The view ran long enough, or was left in the normal way. */
    fun viewSettled() {
        val name = starting ?: return
        starting = null
        diagnostics?.stepDone(VIEW_STEP + name)
        edit()?.putInt("viewStrikes", 0)?.apply()
    }

    /** The view Home shows now, for the recorder. */
    fun viewShown(name: String) {
        diagnostics?.view(name)
    }

    /** CI screenshots stop Kite in the middle of a view on purpose: that is no crash. */
    fun forgetViewFallback() {
        if (!fellBack) return
        fellBack = false
        homeView = viewBefore
        edit()?.putString("homeView", viewBefore)?.apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun edit() = app?.let { prefs(it).edit() }

    fun updateCarMode(on: Boolean) { carMode = on; edit()?.putBoolean("carMode", on)?.apply() }
    fun updateTree(uri: String?) { treeUri = uri; edit()?.putString("tree", uri)?.apply() }
    fun updateCamera(id: String, quad: Boolean) { cameraId = id; cameraIsQuad = quad; edit()?.putString("camera", id)?.putBoolean("quad", quad)?.apply() }
    fun updateDeleteOldest(on: Boolean) { deleteOldest = on; edit()?.putBoolean("deleteOldest", on)?.apply() }
    fun finishSetup() { setupDone = true; edit()?.putBoolean("setupDone", true)?.apply() }
    fun updateHomeView(name: String) {
        if (name != homeView) AppLog.i("home", "Home view chosen: $name")
        homeView = name
        edit()?.putString("homeView", name)?.apply()
    }
}
