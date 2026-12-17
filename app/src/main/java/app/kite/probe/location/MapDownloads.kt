package app.kite.probe.location

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.BuildConfig
import app.kite.probe.data.map.CatalogParser
import app.kite.probe.domain.model.MapCatalog
import app.kite.probe.domain.model.MapLayer
import app.kite.probe.domain.usecase.MapDownloadPlan
import app.kite.probe.log.AppLog
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Map downloads (D57, docs/MAP-PLAN.md M2), Play build only. The list of maps
 * (`catalog.json`) and the tiles come from this app's GitHub Release "maps".
 * Android's own download service fetches the tiles on Wi-Fi only and resumes
 * after a drop; each file is checked against its SHA-256 before the map uses it.
 * Nothing about the user is sent: only the file names, like any web page.
 */
object MapDownloads {
    private const val TAG = "map"
    const val BASE = "https://github.com/tijothomas131989/Kite/releases/download/maps/"
    private const val CATALOG = "maps/catalog.json"
    private const val PREFS = "map_downloads"

    /** False in the field-test build, which never goes online (D45). */
    val enabled: Boolean get() = !BuildConfig.FIELD_TEST

    var catalog by mutableStateOf<MapCatalog?>(null)
        private set
    /** File name → SHA-256 of the map files on this device (all layers). */
    var local by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    /** Areas the user downloaded (kept when other areas are deleted). */
    var kept by mutableStateOf<Set<String>>(emptySet())
        private set
    /** Layers the user wants (the map layer always). Satellite and land cover are on until switched off. */
    var layers by mutableStateOf(MapLayer.entries.toSet())
        private set
    /** Download id → file name, for the files Android is still fetching. */
    var pending by mutableStateOf<Map<Long, String>>(emptyMap())
        private set
    var doneBytes by mutableStateOf(0L)
        private set
    var totalBytes by mutableStateOf(0L)
        private set
    var checking by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
    /** True while Android holds the downloads until the device is on Wi-Fi (owner, 17 Dec: queue, then download later). */
    var waitingForWifi by mutableStateOf(false)
        private set

    /** The list of maps was fetched from GitHub in this run of the app (else it is the saved or built-in copy). */
    @Volatile private var fresh = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var watcher: Job? = null
    private var started = false

    fun tilesDir(context: Context) = File(context.filesDir, "maps/tiles")

    /** Loads what is on the device and picks up downloads that ran while the app was closed. */
    @Synchronized
    fun init(context: Context) {
        if (started) return
        started = true
        val app = context.applicationContext
        scope.launch {
            File(app.filesDir, CATALOG).takeIf { it.isFile }?.let { f ->
                runCatching { catalog = CatalogParser.parse(f.readText()) }
            }
            // First start: the copy built into the Play app, so the districts show before any Wi-Fi.
            if (catalog == null && enabled) {
                runCatching { catalog = CatalogParser.parse(app.assets.open(CATALOG).use { it.readBytes().toString(Charsets.UTF_8) }) }
            }
            local = scanLocal(app)
            val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            kept = p.getStringSet("kept", emptySet())!!.toSet()
            p.getStringSet("layers", null)?.let { saved ->
                layers = MapLayer.entries.filter { it == MapLayer.MAP || it.name in saved }.toSet()
            }
            pending = p.getStringSet("pending", emptySet())!!.mapNotNull { e ->
                e.substringBefore(':').toLongOrNull()?.let { it to e.substringAfter(':') }
            }.toMap()
            if (pending.isNotEmpty()) watch(app)
        }
    }

    /** True on Wi-Fi or another network that is not metered. */
    @SuppressLint("MissingPermission") // ACCESS_NETWORK_STATE is in the Play manifest only
    fun onWifi(context: Context): Boolean = try {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
    } catch (e: SecurityException) {
        false
    }

    /** Fetches the list of maps (a few kB). Only on Wi-Fi, only when the user asks. */
    fun refresh(context: Context) {
        if (!enabled || checking) return
        val app = context.applicationContext
        if (!onWifi(app)) {
            message = "Connect to Wi-Fi to check for maps"
            return
        }
        scope.launch { fetchCatalog(app) }
    }

    /** Settings → Maps opened: get the newest list once per run, on Wi-Fi only. Quiet when it cannot. */
    fun autoCheck(context: Context) {
        if (!enabled || fresh || checking) return
        val app = context.applicationContext
        if (onWifi(app)) scope.launch { fetchCatalog(app) }
    }

    private suspend fun fetchCatalog(app: Context): Boolean = withContext(Dispatchers.IO) {
        checking = true
        message = ""
        try {
            val text = get(BASE + "catalog.json", 2_000_000)
            val c = CatalogParser.parse(text)
            File(app.filesDir, CATALOG).apply { parentFile?.mkdirs() }.writeText(text)
            catalog = c
            fresh = true
            message = if (c.areas.isEmpty()) "No maps published yet" else ""
            AppLog.i(TAG, "catalog built ${c.built} osm ${c.osm}: ${c.areas.size} areas, ${c.tiles.size} tiles")
            true
        } catch (e: Exception) {
            message = "Could not get the list of maps (${e.message ?: e.javaClass.simpleName})"
            AppLog.i(TAG, "catalog failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        } finally {
            checking = false
        }
    }

    /**
     * Downloads the missing or changed tiles of an area, on Wi-Fi only. Without Wi-Fi the
     * request waits in Android's download queue and starts by itself when the device
     * joins Wi-Fi, even with Kite closed (owner, 17 Dec 2026).
     */
    fun download(context: Context, areaId: String) {
        val app = context.applicationContext
        val wifi = onWifi(app)
        scope.launch {
            // On Wi-Fi, get the newest list first, so the files match it.
            if (wifi && !fresh) fetchCatalog(app)
            withContext(Dispatchers.Main) { enqueue(app, areaId, wifi) }
        }
    }

    private fun enqueue(app: Context, areaId: String, wifi: Boolean) {
        val c = catalog ?: return
        val area = c.areas.firstOrNull { it.id == areaId } ?: return
        val dm = app.getSystemService(DownloadManager::class.java) ?: run { message = "This device has no download service"; return }
        if (app.getExternalFilesDir(null) == null) {
            message = "No storage for downloads right now"
            return
        }
        val busy = pending.values.toSet()
        val need = MapDownloadPlan.needed(c, area, layers, local).filter { it.file !in busy }
        kept = kept + areaId
        save(app)
        if (need.isEmpty()) {
            message = if (busy.isEmpty()) "${area.name} is up to date" else ""
            return
        }
        val added = HashMap<Long, String>()
        for (f in need) {
            val file = f.file
            File(app.getExternalFilesDir(null), "maps-dl/$file").delete()
            val req = DownloadManager.Request(Uri.parse(BASE + file))
                .setTitle("Kite map: ${area.name}")
                .setDescription(file)
                .setAllowedNetworkTypes(DownloadManager.Request.NETWORK_WIFI)
                .setAllowedOverMetered(false)
                .setAllowedOverRoaming(false)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE)
                .setDestinationInExternalFilesDir(app, null, "maps-dl/$file")
            try {
                added[dm.enqueue(req)] = file
            } catch (e: Exception) {
                message = "Download could not start (${e.message ?: e.javaClass.simpleName})"
                AppLog.i(TAG, "enqueue failed: ${e.javaClass.simpleName}: ${e.message}")
                break
            }
        }
        pending = pending + added
        save(app)
        if (!wifi && added.isNotEmpty()) {
            waitingForWifi = true
            message = "Waiting for Wi-Fi. ${area.name} downloads by itself when this device joins Wi-Fi, even with Kite closed."
        }
        AppLog.i(TAG, "download ${area.id}: ${added.size} files, ${MapDownloadPlan.bytes(need.filter { it.file in added.values })} bytes, layers $layers")
        watch(app)
    }

    /** Stops the downloads still running. Finished tiles stay; Download again fetches the rest. */
    fun stop(context: Context) {
        val app = context.applicationContext
        val ids = pending.keys.toLongArray()
        if (ids.isNotEmpty()) runCatching { app.getSystemService(DownloadManager::class.java)?.remove(*ids) }
        pending = emptyMap()
        save(app)
        message = "Stopped. Finished parts are kept."
    }

    /** Deletes an area's tiles that no other downloaded area uses. */
    fun delete(context: Context, areaId: String) {
        val c = catalog ?: return
        val area = c.areas.firstOrNull { it.id == areaId } ?: return
        val app = context.applicationContext
        val gone = MapDownloadPlan.removable(c, area, kept)
        val files = gone.flatMap { t -> MapLayer.entries.map { t + it.suffix } }.toSet()
        val ids = pending.filterValues { it in files }.keys.toLongArray()
        if (ids.isNotEmpty()) runCatching { app.getSystemService(DownloadManager::class.java)?.remove(*ids) }
        pending = pending.filterValues { it !in files }
        files.forEach { File(tilesDir(app), it).delete() }
        kept = kept - areaId
        save(app)
        scope.launch {
            local = scanLocal(app)
            MapStore.tilesChanged(app)
        }
        message = "${area.name} deleted"
    }

    /**
     * Turns a layer on or off. Off deletes that layer's files to free the space;
     * on takes effect with the next Download (the area cards show what is missing).
     */
    fun setLayer(context: Context, layer: MapLayer, on: Boolean) {
        if (layer == MapLayer.MAP) return
        val app = context.applicationContext
        layers = if (on) layers + layer else layers - layer
        save(app)
        AppLog.i(TAG, "layer ${layer.name} ${if (on) "on" else "off"}")
        if (!on) {
            val ids = pending.filterValues { it.endsWith(layer.suffix) }.keys.toLongArray()
            if (ids.isNotEmpty()) runCatching { app.getSystemService(DownloadManager::class.java)?.remove(*ids) }
            pending = pending.filterValues { !it.endsWith(layer.suffix) }
            save(app)
            scope.launch {
                tilesDir(app).listFiles { f -> f.name.endsWith(layer.suffix) }?.forEach { it.delete() }
                local = scanLocal(app)
                MapStore.tilesChanged(app)
            }
        } else {
            MapStore.tilesChanged(app)
        }
    }

    fun storedBytes(context: Context): Long = tilesDir(context).listFiles()?.sumOf { it.length() } ?: 0L

    private fun watch(app: Context) {
        if (watcher?.isActive == true) return
        watcher = scope.launch {
            val dm = app.getSystemService(DownloadManager::class.java) ?: return@launch
            while (isActive && pending.isNotEmpty()) {
                poll(app, dm)
                delay(1000)
            }
        }
    }

    private suspend fun poll(app: Context, dm: DownloadManager) {
        var done = 0L
        var total = 0L
        var paused = 0
        val finished = HashMap<Long, Boolean>()
        val ids = pending.keys.toLongArray()
        try {
            dm.query(DownloadManager.Query().setFilterById(*ids))?.use { cur ->
                val idCol = cur.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
                val stCol = cur.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                val soFar = cur.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                val size = cur.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                val reason = cur.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
                val seen = HashSet<Long>()
                while (cur.moveToNext()) {
                    val id = cur.getLong(idCol)
                    seen += id
                    done += cur.getLong(soFar).coerceAtLeast(0)
                    total += cur.getLong(size).coerceAtLeast(0)
                    when (cur.getInt(stCol)) {
                        DownloadManager.STATUS_PENDING, DownloadManager.STATUS_PAUSED -> paused++
                        DownloadManager.STATUS_SUCCESSFUL -> finished[id] = true
                        DownloadManager.STATUS_FAILED -> {
                            finished[id] = false
                            AppLog.i(TAG, "file ${pending[id]} failed, reason ${cur.getInt(reason)}")
                        }
                    }
                }
                ids.filter { it !in seen }.forEach { finished[it] = false } // removed outside Kite
            }
        } catch (e: Exception) {
            AppLog.i(TAG, "download query failed: ${e.javaClass.simpleName}: ${e.message}")
            return
        }
        doneBytes = done
        totalBytes = total
        waitingForWifi = paused > 0 && !onWifi(app)
        if (finished.isEmpty()) return
        var failed = 0
        for ((id, ok) in finished) {
            val file = pending[id] ?: continue
            var installed = ok && install(app, file, keepOnMismatch = !fresh)
            // Queued with an older list of maps (no Wi-Fi then): get the new list and check again.
            if (ok && !installed && !fresh && fetchCatalog(app)) installed = install(app, file, keepOnMismatch = false)
            if (!installed) failed++
            runCatching { if (!ok) dm.remove(id) }
        }
        pending = pending - finished.keys
        save(app)
        local = scanLocal(app)
        if (failed > 0) message = "$failed map part(s) failed. Tap Download to try again."
        if (pending.isEmpty()) {
            if (failed == 0) message = "Maps ready"
            withContext(Dispatchers.IO) { MapStore.tilesChanged(app) }
        }
    }

    /** Checks the downloaded file against the catalog and moves it into the app's own storage. */
    private fun install(app: Context, file: String, keepOnMismatch: Boolean = false): Boolean {
        val c = catalog ?: return false
        val want = MapDownloadPlan.find(c, file) ?: return false
        val src = File(app.getExternalFilesDir(null), "maps-dl/${want.file}")
        return try {
            val sha = sha256(src)
            if (sha != want.sha256 || src.length() != want.bytes) throw IOException("check failed")
            val dir = tilesDir(app).apply { mkdirs() }
            val dst = File(dir, want.file)
            if (!src.renameTo(dst)) {
                src.copyTo(dst, overwrite = true)
                src.delete()
            }
            true
        } catch (e: Exception) {
            AppLog.i(TAG, "file $file not used: ${e.message}${if (keepOnMismatch) " (checking against a newer list)" else ""}")
            if (!keepOnMismatch) src.delete()
            false
        }
    }

    private fun scanLocal(app: Context): Map<String, String> =
        tilesDir(app).listFiles { f -> MapLayer.entries.any { f.name.endsWith(it.suffix) } }?.associate { it.name to sha256(it) } ?: emptyMap()

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun save(app: Context) {
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet("kept", kept)
            .putStringSet("layers", layers.map { it.name }.toSet())
            .putStringSet("pending", pending.map { "${it.key}:${it.value}" }.toSet())
            .apply()
    }

    private fun get(url: String, max: Int): String {
        var u = URL(url)
        repeat(5) {
            val con = u.openConnection() as HttpURLConnection
            con.connectTimeout = 20_000
            con.readTimeout = 30_000
            con.instanceFollowRedirects = false
            con.setRequestProperty("User-Agent", "Kite")
            try {
                when (val code = con.responseCode) {
                    in 300..399 -> {
                        u = URL(u, con.getHeaderField("Location") ?: throw IOException("redirect without a target"))
                        if (u.protocol != "https") throw IOException("refused a non-HTTPS redirect")
                    }
                    200 -> {
                        val bytes = con.inputStream.use { it.readNBytesCompat(max) }
                        return String(bytes, Charsets.UTF_8)
                    }
                    404 -> throw IOException("no maps published yet")
                    else -> throw IOException("HTTP $code")
                }
            } finally {
                con.disconnect()
            }
        }
        throw IOException("too many redirects")
    }

    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > max) throw IOException("map list too large")
        }
        return out.toByteArray()
    }
}
