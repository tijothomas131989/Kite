package app.kite.probe.location

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.kite.probe.BuildConfig
import app.kite.probe.data.map.CatalogParser
import app.kite.probe.domain.model.InstalledDistrict
import app.kite.probe.domain.model.MapCatalog
import app.kite.probe.domain.model.MapDistrict
import app.kite.probe.domain.model.MapLayer
import app.kite.probe.domain.model.QueueItem
import app.kite.probe.domain.usecase.MapQueue
import app.kite.probe.domain.usecase.TileGrid
import app.kite.probe.log.AppLog
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Map downloads (D57, D69; docs/MAP-PLAN.md M2), Play build only. Every district of
 * India is one ZIP on this app's GitHub Releases; `catalog.json` lists them by state.
 *
 * Kite's own download manager (owner, 18 Dec 2026: queue, pause, resume): districts wait
 * in a queue saved on the device; a background job fetches them one by one, on Wi-Fi
 * only, even with Kite closed and after a restart. A broken connection resumes where it
 * stopped (HTTP Range). Each file is checked against its SHA-256, and each map part inside
 * against the ZIP's own list, before the map uses it. Nothing about the user is sent.
 */
object MapDownloads {
    private const val TAG = "map"
    const val BASE = "https://github.com/tijothomas131989/Kite/releases/download/maps/"
    private const val CATALOG = "maps/catalog.json"
    private const val PREFS = "map_downloads"
    private const val JOB_ID = 4711

    /** False in the field-test build, which never goes online (D45). */
    val enabled: Boolean get() = !BuildConfig.FIELD_TEST

    /**
     * The field-test build gets maps too (D82), without going online itself (rule 1): Download
     * opens the district file in the browser, and [installFile] loads the file the browser saved.
     */
    val viaBrowser: Boolean get() = BuildConfig.FIELD_TEST

    var catalog by mutableStateOf<MapCatalog?>(null)
        private set
    /** Districts on this device. */
    var installed by mutableStateOf<Map<String, InstalledDistrict>>(emptyMap())
        private set
    /** The download queue, in order. */
    var queue by mutableStateOf<List<QueueItem>>(emptyList())
        private set
    /** The district being fetched now, and its bytes so far. */
    var running by mutableStateOf<String?>(null)
        private set
    var runningDone by mutableStateOf(0L)
        private set
    /** "Unpacking", "Checking" or empty while [running] downloads. */
    var runningStep by mutableStateOf("")
        private set
    /** Layers the user wants (the map layer always). */
    var layers by mutableStateOf(MapLayer.entries.toSet())
        private set
    /** Queue newer files of downloaded districts by itself when a new list comes (on by default). */
    var autoUpdate by mutableStateOf(true)
        private set
    /** True when downloads may run now: on Wi-Fi, or on any network when [mobileData] is on. */
    var wifi by mutableStateOf(false)
        private set
    /**
     * Also download over mobile data (D83). Off by default: the car tablet has no SIM and
     * downloads on Wi-Fi only; a phone can switch it on in Settings → Maps.
     */
    var mobileData by mutableStateOf(false)
        private set
    var checking by mutableStateOf(false)
        private set
    var message by mutableStateOf("")
    /** Old tiles from before D69 that belong to no district (kept until the user deletes them). */
    var looseTiles by mutableStateOf(0)
        private set

    /** The list of maps was fetched from GitHub in this run of the app. */
    @Volatile private var fresh = false
    @Volatile private var lastCatalogFetch = 0L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + app.kite.probe.log.LogErrors)
    private var worker: Job? = null
    private var started = false
    private val lock = Any()

    fun tilesDir(context: Context) = File(context.filesDir, "maps/tiles")
    private fun dlDir(context: Context) = File(context.filesDir, "maps/dl")
    private fun queueFile(context: Context) = File(context.filesDir, "maps/queue.json")
    private fun installedFile(context: Context) = File(context.filesDir, "maps/installed.json")

    /** Loads the list, the queue and what is on the device; starts the queue if it has work. */
    fun init(context: Context) {
        synchronized(lock) {
            if (started) return
            started = true
        }
        val app = context.applicationContext
        scope.launch {
            loadOnce(app)
            wifi = canDownload(app)
            if (enabled && MapQueue.next(queue) != null) schedule(app)
        }
    }

    @Volatile private var loaded = false

    /** Reads the saved state once per process: from [init], or from the job when Android starts Kite for it. */
    private fun loadOnce(app: Context) {
        synchronized(lock) {
            if (loaded) return
            loaded = true
            loadState(app)
        }
        File(app.filesDir, CATALOG).takeIf { it.isFile }?.let { f -> runCatching { catalog = CatalogParser.parse(f.readText()) } }
        if (catalog?.states?.isEmpty() != false) {
            // First start: the copy built into the app, so the districts show before any Wi-Fi (both builds, D82).
            runCatching { catalog = CatalogParser.parse(app.assets.open(CATALOG).use { it.readBytes().toString(Charsets.UTF_8) }) }
        }
        migrateV1(app)
        countLoose(app)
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

    /** Any working internet connection (mobile data included). */
    @SuppressLint("MissingPermission")
    fun online(context: Context): Boolean = try {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (e: SecurityException) {
        false
    }

    /** Downloads may run now: Wi-Fi, or any network when the user allowed mobile data (D83). */
    fun canDownload(context: Context): Boolean = onWifi(context) || (mobileData && online(context))

    /** True when this device can have mobile data at all (a SIM slot). The car tablet has none, so it never sees the switch. */
    fun hasMobileData(context: Context): Boolean =
        context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_TELEPHONY)

    fun setMobileData(context: Context, on: Boolean) {
        val app = context.applicationContext
        mobileData = on
        savePrefs(app)
        wifi = canDownload(app)
        AppLog.i(TAG, "mobile data for maps: $on")
        // The waiting job asked for Wi-Fi (or any network): ask again with the new rule.
        app.getSystemService(JobScheduler::class.java)?.let { js -> if (worker?.isActive != true) js.cancel(JOB_ID) }
        message = ""
        schedule(app)
    }

    fun refreshWifi(context: Context) {
        wifi = canDownload(context.applicationContext)
    }

    /** Fetches the list of maps (some 100 kB). Only on Wi-Fi, only when the user asks. */
    fun refresh(context: Context) {
        if (!enabled || checking) return
        val app = context.applicationContext
        wifi = canDownload(app)
        if (!wifi) {
            message = if (mobileData) "No internet connection" else "Connect to Wi-Fi to check for maps"
            return
        }
        scope.launch { fetchCatalog(app) }
    }

    /** Settings → Maps opened: get the newest list once per run, on Wi-Fi only. Quiet when it cannot. */
    fun autoCheck(context: Context) {
        if (!enabled) return
        val app = context.applicationContext
        wifi = canDownload(app)
        if (!fresh && !checking && wifi) scope.launch { fetchCatalog(app) }
    }

    private suspend fun fetchCatalog(app: Context): Boolean = withContext(Dispatchers.IO) {
        checking = true
        message = ""
        try {
            val text = String(get(BASE + "catalog.json", 8_000_000), Charsets.UTF_8)
            val c = CatalogParser.parse(text)
            File(app.filesDir, CATALOG).apply { parentFile?.mkdirs() }.writeText(text)
            catalog = c
            fresh = true
            lastCatalogFetch = System.currentTimeMillis()
            if (c.states.isEmpty()) message = "The maps of India are being prepared. Look again later."
            AppLog.i(TAG, "catalog format ${c.format} built ${c.built} osm ${c.osm}: ${c.states.size} states, ${c.districts.size} districts")
            if (autoUpdate) queueUpdates(app, c)
            true
        } catch (e: Exception) {
            message = "Could not get the list of maps (${e.message ?: e.javaClass.simpleName})"
            AppLog.i(TAG, "catalog failed: ${e.javaClass.simpleName}: ${e.message}")
            false
        } finally {
            checking = false
        }
    }

    private fun queueUpdates(app: Context, c: MapCatalog) {
        val due = installed.keys.mapNotNull { c.district(it) }.filter { MapQueue.needsUpdate(it, installed[it.id], layers) }
        if (due.isEmpty()) return
        edit(app) { q -> due.fold(q) { acc, d -> MapQueue.add(acc, d) } }
        AppLog.i(TAG, "auto update: ${due.joinToString { it.id }}")
        schedule(app)
    }

    // ---- The queue: what the screen calls --------------------------------------------------

    /** Adds districts to the queue. They download on Wi-Fi, now or later, even with Kite closed. */
    fun download(context: Context, districts: List<MapDistrict>) {
        if (!enabled || districts.isEmpty()) return
        val app = context.applicationContext
        edit(app) { q -> districts.fold(q) { acc, d -> MapQueue.add(acc, d) } }
        AppLog.i(TAG, "queued ${districts.joinToString { it.id }}")
        wifi = canDownload(app)
        message = when {
            wifi -> ""
            mobileData -> "Waiting for an internet connection. Downloads start by themselves, even with Kite closed."
            else -> "Waiting for Wi-Fi. Downloads start by themselves when this device joins Wi-Fi, even with Kite closed."
        }
        schedule(app)
    }

    fun pause(context: Context, id: String) = edit(context.applicationContext) { MapQueue.pause(it, id) }

    fun resume(context: Context, id: String) {
        edit(context.applicationContext) { MapQueue.resume(it, id) }
        schedule(context.applicationContext)
    }

    fun pauseAll(context: Context) = edit(context.applicationContext) { MapQueue.pauseAll(it) }

    fun resumeAll(context: Context) {
        edit(context.applicationContext) { MapQueue.resumeAll(it) }
        schedule(context.applicationContext)
    }

    fun first(context: Context, id: String) = edit(context.applicationContext) { MapQueue.first(it, id) }

    /** Takes a district off the queue and deletes the part already fetched. */
    fun cancel(context: Context, id: String) {
        val app = context.applicationContext
        edit(app) { MapQueue.remove(it, id) }
        scope.launch { File(dlDir(app), "$id.part").delete() }
    }

    /** Deletes a district's map parts that no other district on the device uses. */
    fun delete(context: Context, id: String) {
        val app = context.applicationContext
        cancel(app, id)
        scope.launch {
            val gone: List<String>
            synchronized(lock) {
                gone = MapQueue.removable(installed, id)
                installed = installed - id
                saveInstalled(app)
            }
            gone.forEach { t -> MapLayer.entries.forEach { File(tilesDir(app), t + it.suffix).delete() } }
            AppLog.i(TAG, "deleted $id: ${gone.size} tiles")
            MapStore.tilesChanged(app)
        }
    }

    /**
     * A district file the user downloaded in the browser (field-test build, D82). It must be
     * byte for byte a file from Kite's list (SHA-256), then it is unpacked like a download,
     * with every map part checked again. Returns a message for the screen.
     */
    suspend fun installFile(context: Context, uri: android.net.Uri): String = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        loadOnce(app)
        val c = catalog ?: return@withContext "The list of maps is missing from this app. Update Kite."
        val tmp = File(dlDir(app).apply { mkdirs() }, "picked.zip")
        try {
            val stream = app.contentResolver.openInputStream(uri) ?: return@withContext "Could not open that file."
            stream.use { input ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(1 shl 16)
                    var n = 0L
                    while (true) {
                        val r = input.read(buf)
                        if (r < 0) break
                        n += r
                        if (n > MAX_PICKED) throw IOException("file too large for a district map")
                        out.write(buf, 0, r)
                    }
                }
            }
            val sha = sha256(tmp)
            val d = c.districts.firstOrNull { it.file.sha256 == sha }
            if (d == null) {
                tmp.delete()
                AppLog.i(TAG, "picked file ${tmp.length()} bytes matches no district")
                return@withContext "This is not a district map from Kite's list, or it is an older copy. " +
                    "Tap Download next to your district, let the browser finish, then pick that file."
            }
            install(app, QueueItem(d.id, d.name, d.url, d.file.bytes, sha), tmp)
            "Loaded the ${d.name} map."
        } catch (e: Exception) {
            tmp.delete()
            AppLog.i(TAG, "picked file failed: ${e.javaClass.simpleName}: ${e.message}")
            "Could not load that file (${e.message ?: e.javaClass.simpleName})."
        }
    }

    private const val MAX_PICKED = 1_000_000_000L

    /** Deletes every downloaded map and empties the queue. */
    fun deleteAll(context: Context) {
        val app = context.applicationContext
        edit(app) { emptyList() }
        scope.launch {
            synchronized(lock) {
                installed = emptyMap()
                saveInstalled(app)
            }
            dlDir(app).deleteRecursively()
            tilesDir(app).deleteRecursively()
            looseTiles = 0
            AppLog.i(TAG, "deleted all maps")
            MapStore.tilesChanged(app)
        }
        message = "All downloaded maps deleted"
    }

    /** Off deletes that layer's files to free the space; on queues the districts that have the layer. */
    fun setLayer(context: Context, layer: MapLayer, on: Boolean) {
        if (layer == MapLayer.MAP) return
        val app = context.applicationContext
        layers = if (on) layers + layer else layers - layer
        savePrefs(app)
        AppLog.i(TAG, "layer ${layer.name} ${if (on) "on" else "off"}")
        scope.launch {
            if (!on) {
                tilesDir(app).listFiles { f -> f.name.endsWith(layer.suffix) }?.forEach { it.delete() }
                synchronized(lock) {
                    installed = installed.mapValues { (_, d) -> d.copy(layers = d.layers - layer) }
                    saveInstalled(app)
                }
            } else {
                catalog?.let { c ->
                    val due = installed.keys.mapNotNull { c.district(it) }.filter { MapQueue.needsUpdate(it, installed[it.id], layers) }
                    if (due.isNotEmpty()) download(app, due)
                }
            }
            MapStore.tilesChanged(app)
        }
    }

    fun setAutoUpdate(context: Context, on: Boolean) {
        autoUpdate = on
        savePrefs(context.applicationContext)
    }

    fun storedBytes(context: Context): Long = tilesDir(context).listFiles()?.sumOf { it.length() } ?: 0L

    /** Districts with a newer file or a missing layer. */
    fun updates(): List<MapDistrict> {
        val c = catalog ?: return emptyList()
        return installed.keys.mapNotNull { c.district(it) }.filter { MapQueue.needsUpdate(it, installed[it.id], layers) }
    }

    private fun edit(app: Context, change: (List<QueueItem>) -> List<QueueItem>) {
        synchronized(lock) {
            queue = change(queue)
            saveQueue(app)
        }
    }

    // ---- The background job -----------------------------------------------------------------

    /** Asks Android to run the queue on Wi-Fi (now if there is Wi-Fi), also after a restart. */
    fun schedule(context: Context) {
        if (!enabled) return
        val app = context.applicationContext
        if (MapQueue.next(queue) == null || worker?.isActive == true) return
        val js = app.getSystemService(JobScheduler::class.java) ?: return
        // Scheduling again would stop a running job; a waiting one already has the work.
        if (js.getPendingJob(JOB_ID) != null) return
        val job = JobInfo.Builder(JOB_ID, ComponentName(app, MapDownloadJob::class.java))
            .setRequiredNetworkType(if (mobileData) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED)
            .setPersisted(true)
            .setBackoffCriteria(60_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .build()
        try {
            js.schedule(job)
        } catch (e: Exception) {
            AppLog.i(TAG, "schedule failed: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    /** Runs from [MapDownloadJob]. Returns true when the job should run again later. */
    internal fun startWorker(app: Context, done: (reschedule: Boolean) -> Unit) {
        synchronized(lock) {
            if (worker?.isActive == true) {
                done(false)
                return
            }
            worker = scope.launch {
                var again = false
                try {
                    again = work(app)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.i(TAG, "worker stopped: ${e.javaClass.simpleName}: ${e.message}")
                    again = true
                } finally {
                    running = null
                    runningStep = ""
                    done(again)
                }
            }
        }
    }

    internal fun stopWorker() {
        worker?.cancel()
    }

    private suspend fun work(app: Context): Boolean {
        loadOnce(app)
        while (true) {
            wifi = canDownload(app)
            if (!wifi) return MapQueue.next(queue) != null
            // An old list could point at replaced files: get the newest once a day.
            if (System.currentTimeMillis() - lastCatalogFetch > 86_400_000L) fetchCatalog(app)
            val item = MapQueue.next(queue) ?: return false
            kotlin.coroutines.coroutineContext.ensureActive()
            running = item.id
            runningDone = item.done
            runningStep = ""
            try {
                val zip = fetch(app, item)
                if (zip != null) {
                    install(app, item, zip)
                    edit(app) { MapQueue.remove(it, item.id) }
                    message = ""
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val why = e.message ?: e.javaClass.simpleName
                AppLog.i(TAG, "download ${item.id} failed: ${e.javaClass.simpleName}: $why")
                if (!canDownload(app)) return true // the network went away: not the file's fault
                edit(app) { MapQueue.failed(it, item.id, why) }
                if (e is IOException && why.startsWith("HTTP 404")) fetchCatalog(app)
            } finally {
                running = null
                runningStep = ""
            }
        }
    }

    /**
     * Downloads one district into `maps/dl/<id>.part`, resuming from what is there.
     * Returns the finished file, or null when the user paused or cancelled it.
     */
    private suspend fun fetch(app: Context, item: QueueItem): File? {
        val dir = dlDir(app).apply { mkdirs() }
        val part = File(dir, "${item.id}.part")
        if (part.length() > item.bytes) part.delete()
        val free = app.filesDir.usableSpace
        if (free < (item.bytes - part.length()) + item.bytes * 2 + 50_000_000L) throw IOException("not enough free space on this device")
        if (part.length() < item.bytes) {
            var u = URL(item.url)
            var con: HttpURLConnection? = null
            repeat(6) {
                if (con != null) return@repeat
                val c = u.openConnection() as HttpURLConnection
                c.connectTimeout = 20_000
                c.readTimeout = 30_000
                c.instanceFollowRedirects = false
                c.setRequestProperty("User-Agent", "Kite")
                if (part.length() > 0) c.setRequestProperty("Range", "bytes=${part.length()}-")
                when (val code = c.responseCode) {
                    in 300..399 -> {
                        u = URL(u, c.getHeaderField("Location") ?: throw IOException("redirect without a target"))
                        c.disconnect()
                        if (u.protocol != "https") throw IOException("refused a non-HTTPS redirect")
                    }
                    200, 206 -> con = c
                    416 -> {
                        c.disconnect()
                        part.delete()
                        throw IOException("HTTP 416, starting again")
                    }
                    else -> {
                        c.disconnect()
                        throw IOException("HTTP $code")
                    }
                }
            }
            val c = con ?: throw IOException("too many redirects")
            try {
                val append = c.responseCode == 206
                if (!append && part.length() > 0) AppLog.i(TAG, "${item.id}: server cannot resume, starting again")
                var done = if (append) part.length() else 0L
                var lastSave = System.currentTimeMillis()
                c.inputStream.use { input ->
                    FileOutputStream(part, append).use { out ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (done > item.bytes) throw IOException("file larger than the list says")
                            val now = System.currentTimeMillis()
                            if (now - lastSave > 700) {
                                lastSave = now
                                runningDone = done
                                val still = queue.firstOrNull { it.id == item.id }
                                if (still == null || still.paused) {
                                    out.flush()
                                    edit(app) { MapQueue.progress(it, item.id, done) }
                                    AppLog.i(TAG, "${item.id} ${if (still == null) "cancelled" else "paused"} at $done bytes")
                                    if (still == null) part.delete()
                                    return null
                                }
                                edit(app) { MapQueue.progress(it, item.id, done) }
                                kotlin.coroutines.coroutineContext.ensureActive()
                            }
                        }
                    }
                }
                runningDone = done
                edit(app) { MapQueue.progress(it, item.id, done) }
            } finally {
                c.disconnect()
            }
        }
        if (part.length() != item.bytes) throw IOException("download ended early (${part.length()} of ${item.bytes} bytes)")
        runningStep = "Checking"
        if (sha256(part) != item.sha256) {
            part.delete()
            edit(app) { MapQueue.progress(it, item.id, 0) }
            throw IOException("file check failed, will fetch it again")
        }
        return part
    }

    /** Unpacks a checked district ZIP into the tiles folder. Only tile files listed in its manifest are used. */
    private fun install(app: Context, item: QueueItem, zipFile: File) {
        runningStep = "Unpacking"
        val tilesDir = tilesDir(app).apply { mkdirs() }
        val tiles = LinkedHashSet<String>()
        val got = HashSet<MapLayer>()
        ZipFile(zipFile).use { zip ->
            val manEntry = zip.getEntry("manifest.json") ?: throw IOException("map file without a manifest")
            if (manEntry.size > 2_000_000) throw IOException("manifest too large")
            val man = JSONObject(zip.getInputStream(manEntry).use { it.readBytes().toString(Charsets.UTF_8) }).getJSONObject("files")
            for (name in man.keys()) {
                val layer = MapLayer.entries.firstOrNull { name.endsWith(it.suffix) } ?: continue
                val tile = name.removeSuffix(layer.suffix)
                if (TileGrid.parse(tile)?.let { (a, b) -> TileGrid.id(a, b) } != tile) continue
                tiles += tile
                if (layer != MapLayer.MAP && layer !in layers) continue
                val info = man.getJSONObject(name)
                val entry = zip.getEntry(name) ?: throw IOException("$name missing from the map file")
                val tmp = File(tilesDir, "$name.tmp")
                val sha = zip.getInputStream(entry).use { copyHashing(it, tmp, info.getLong("bytes")) }
                if (sha != info.getString("sha256")) {
                    tmp.delete()
                    throw IOException("$name failed its check")
                }
                if (!tmp.renameTo(File(tilesDir, name))) throw IOException("could not store $name")
                got += layer
            }
        }
        if (tiles.isEmpty()) throw IOException("map file has no map parts")
        synchronized(lock) {
            installed = installed + (item.id to InstalledDistrict(item.sha256, tiles.toList(), got + MapLayer.MAP))
            saveInstalled(app)
        }
        zipFile.delete()
        AppLog.i(TAG, "installed ${item.id}: ${tiles.size} tiles, layers $got")
        MapStore.tilesChanged(app)
        countLoose(app)
    }

    private fun copyHashing(input: InputStream, dst: File, max: Long): String {
        val md = MessageDigest.getInstance("SHA-256")
        var n = 0L
        FileOutputStream(dst).use { out ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val r = input.read(buf)
                if (r < 0) break
                n += r
                if (n > max) throw IOException("map part larger than its manifest says")
                md.update(buf, 0, r)
                out.write(buf, 0, r)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    // ---- Saving -----------------------------------------------------------------------------

    private fun loadState(app: Context) {
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.getStringSet("layers", null)?.let { saved -> layers = MapLayer.entries.filter { it == MapLayer.MAP || it.name in saved }.toSet() }
        autoUpdate = p.getBoolean("auto_update", true)
        mobileData = p.getBoolean("mobile_data", false)
        runCatching {
            val a = JSONArray(queueFile(app).readText())
            queue = (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                QueueItem(
                    o.getString("id"), o.getString("name"), o.getString("url"), o.getLong("bytes"), o.getString("sha256"),
                    o.optLong("done"), o.optBoolean("paused"), o.optString("error").ifEmpty { null }, o.optInt("failures"),
                )
            }.filter { it.url.startsWith(CatalogParser.URL_PREFIX) }.distinctBy { it.id }
        }
        runCatching {
            val o = JSONObject(installedFile(app).readText())
            installed = o.keys().asSequence().associateWith { id ->
                val d = o.getJSONObject(id)
                val t = d.getJSONArray("tiles")
                val l = d.getJSONArray("layers")
                InstalledDistrict(
                    d.getString("sha256"),
                    (0 until t.length()).map { t.getString(it) },
                    (0 until l.length()).mapNotNull { i -> MapLayer.entries.firstOrNull { it.name == l.getString(i) } }.toSet(),
                )
            }
        }
    }

    private fun saveQueue(app: Context) {
        val a = JSONArray()
        queue.forEach { q ->
            a.put(
                JSONObject().put("id", q.id).put("name", q.name).put("url", q.url).put("bytes", q.bytes).put("sha256", q.sha256)
                    .put("done", q.done).put("paused", q.paused).put("error", q.error ?: "").put("failures", q.failures),
            )
        }
        writeAtomic(queueFile(app), a.toString())
    }

    private fun saveInstalled(app: Context) {
        val o = JSONObject()
        installed.forEach { (id, d) ->
            o.put(id, JSONObject().put("sha256", d.sha256).put("tiles", JSONArray(d.tiles)).put("layers", JSONArray(d.layers.map { it.name })))
        }
        writeAtomic(installedFile(app), o.toString())
    }

    private fun writeAtomic(f: File, text: String) {
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(f)) f.writeText(text)
        } catch (e: IOException) {
            AppLog.i(TAG, "save ${f.name} failed: ${e.message}")
        }
    }

    private fun savePrefs(app: Context) {
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putStringSet("layers", layers.map { it.name }.toSet())
            .putBoolean("auto_update", autoUpdate)
            .putBoolean("mobile_data", mobileData)
            .apply()
    }

    /** Before D69 Android's DownloadManager fetched single tiles: stop what it still holds. Tiles stay. */
    private fun migrateV1(app: Context) {
        val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val old = p.getStringSet("pending", null) ?: return
        val ids = old.mapNotNull { it.substringBefore(':').toLongOrNull() }.toLongArray()
        if (ids.isNotEmpty()) runCatching { app.getSystemService(DownloadManager::class.java)?.remove(*ids) }
        app.getExternalFilesDir(null)?.let { File(it, "maps-dl").deleteRecursively() }
        p.edit().remove("pending").remove("kept").apply()
        AppLog.i(TAG, "moved from single-tile downloads: stopped ${ids.size}")
    }

    private fun countLoose(app: Context) {
        val mine = installed.values.flatMap { it.tiles }.toSet()
        looseTiles = tilesDir(app).listFiles { f -> f.name.endsWith(MapLayer.MAP.suffix) }?.count { it.name.removeSuffix(MapLayer.MAP.suffix) !in mine } ?: 0
    }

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

    private fun get(url: String, max: Int): ByteArray {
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
                    200 -> return con.inputStream.use { it.readAtMost(max) }
                    404 -> throw IOException("no maps published yet")
                    else -> throw IOException("HTTP $code")
                }
            } finally {
                con.disconnect()
            }
        }
        throw IOException("too many redirects")
    }

    private fun InputStream.readAtMost(max: Int): ByteArray {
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

/**
 * Android runs this when the device is on Wi-Fi and the map queue has work (D69).
 * Declared in the Play manifest only. Android may stop it after some minutes; the
 * queue then resumes in the next run where it stopped.
 */
class MapDownloadJob : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        MapDownloads.startWorker(applicationContext) { again -> jobFinished(params, again) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        MapDownloads.stopWorker()
        return MapQueue.next(MapDownloads.queue) != null
    }
}
