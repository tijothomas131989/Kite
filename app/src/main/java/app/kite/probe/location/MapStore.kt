package app.kite.probe.location

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.data.map.KmapReader
import app.kite.probe.domain.model.MapPack
import app.kite.probe.log.AppLog
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The offline map (docs/MAP-PLAN.md, D56). The map built into the app comes from
 * `assets/maps/`; a map file the user loads from the phone's storage replaces it.
 * No internet: files only. Loaded once, off the main thread.
 */
object MapStore {
    private const val TAG = "map"
    private const val IMPORTED = "maps/imported.kmap"

    var pack by mutableStateOf<MapPack?>(null)
        private set
    /** What the map page says while there is no map, or after a failed load. */
    var status by mutableStateOf("Loading the map…")
        private set
    /** True when the map came from a file the user loaded. */
    var imported by mutableStateOf(false)
        private set

    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun ensureLoaded(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val app = context.applicationContext
        scope.launch { loadBest(app) }
    }

    /** Copies a `.kmap` file the user picked, checks it, and uses it. Returns a message for the screen. */
    suspend fun import(context: Context, uri: Uri): String = withContext(Dispatchers.IO) {
        val target = File(context.filesDir, IMPORTED)
        val tmp = File(target.path + ".tmp")
        try {
            target.parentFile?.mkdirs()
            context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                ?: return@withContext "Could not open that file"
            val p = tmp.inputStream().use { KmapReader.read(it) } // throws on a bad file
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            use(p, imported = true, ms = 0)
            "Loaded “${p.name}”"
        } catch (e: Exception) {
            tmp.delete()
            AppLog.i(TAG, "import failed: ${e.javaClass.simpleName}: ${e.message}")
            "Not a Kite map file (${e.message ?: e.javaClass.simpleName})"
        }
    }

    /** Forgets the loaded file and goes back to the map built into the app. */
    fun useBuiltIn(context: Context) {
        File(context.filesDir, IMPORTED).delete()
        val app = context.applicationContext
        scope.launch { loadBest(app) }
    }

    private fun loadBest(context: Context) {
        val t0 = SystemClock.elapsedRealtime()
        try {
            val file = File(context.filesDir, IMPORTED)
            if (file.isFile) {
                try {
                    val p = file.inputStream().use { KmapReader.read(it) }
                    use(p, imported = true, ms = SystemClock.elapsedRealtime() - t0)
                    return
                } catch (e: Exception) {
                    AppLog.i(TAG, "loaded map file unreadable, using the built-in map: ${e.message}")
                }
            }
            val name = context.assets.list("maps")?.sorted()?.firstOrNull { it.endsWith(".kmap") }
            if (name == null) {
                pack = null
                imported = false
                status = "No map in this build yet. Load a map file, or use the drive track below."
                AppLog.i(TAG, "no built-in map")
                return
            }
            val p = context.assets.open("maps/$name").use { KmapReader.read(it) }
            use(p, imported = false, ms = SystemClock.elapsedRealtime() - t0)
        } catch (e: Exception) {
            pack = null
            status = "The map could not be loaded (${e.message ?: e.javaClass.simpleName})"
            AppLog.i(TAG, "load failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private fun use(p: MapPack, imported: Boolean, ms: Long) {
        AppLog.i(
            TAG,
            "map '${p.name}' built ${p.built} imported=$imported in ${ms}ms: roads=${p.roads.count} buildings=${p.buildings.count} " +
                "areas=${p.areas.count} waterways=${p.waterways.count} places=${p.places.count} " +
                "ground=${p.ground?.let { "${it.rows}x${it.cols}" } ?: "none"}",
        )
        this.imported = imported
        pack = p
        status = ""
    }
}
