package app.kite.probe.export

import android.content.ContentValues
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import app.kite.probe.BuildConfig
import app.kite.probe.KiteApp
import app.kite.probe.BuildInfo
import app.kite.probe.camera.CameraRunner
import app.kite.probe.location.GpsMonitor
import app.kite.probe.log.AppLog
import app.kite.probe.log.SessionLog
import app.kite.probe.obd.ObdManager
import app.kite.probe.obd.Pids
import app.kite.probe.core.Retention
import app.kite.probe.domain.model.CarTestStep
import app.kite.probe.domain.model.ProblemKind
import app.kite.probe.domain.repository.DiagnosticsRepository
import app.kite.probe.report.AppInfo
import app.kite.probe.report.ObdAdapter
import app.kite.probe.report.ObdPidStat
import app.kite.probe.report.ObdSection
import app.kite.probe.report.LocationSection
import app.kite.probe.report.PackEntry
import app.kite.probe.report.Packager
import app.kite.probe.report.ProbeReport
import app.kite.probe.report.Redact
import app.kite.probe.report.ReportAnswers
import app.kite.probe.report.ReportHtml
import app.kite.probe.report.ReportJson
import app.kite.probe.report.ReportOptions
import app.kite.probe.report.Status
import app.kite.probe.report.SummaryMd
import app.kite.probe.sensors.SensorLogger
import app.kite.probe.stress.StressRunner
import app.kite.probe.trip.CarProfile
import app.kite.probe.trip.CrossCheckStore
import app.kite.probe.trip.Drive
import app.kite.probe.trip.ExpensesStore
import app.kite.probe.ui.ProbeRunner
import java.io.File
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** What an export produced. */
data class ExportResult(
    val zip: File,
    val tabletHtml: File,
    val files: Int,
    val bytes: Long,
    /** Where the copy in Documents/Kite went, or why there is none. */
    val documentsCopy: String,
)

/**
 * Builds report.json from every section, then the export zip:
 *
 * Kite-Probe-<date>-<time>-<model>/
 *   report.html, report.json, summary.md, tablet-report.html, manifest.json
 *   diagnostics/  the recorder's journal and problem records (always all of them)
 *   logs/<run>/   gps.csv, obd.csv, obd_raw.log, sensors_*.csv,
 *                 thermal.csv, camera_events.log, car_check.log
 *   media/<run>/  stills and test clips (unless left out)
 *
 * Plus a separate one-file tablet report (HTML). Redaction happens on the
 * copies only.
 */
object Exporter {

    /** The report built last, for the Share and Save buttons. */
    var latest by mutableStateOf<ExportResult?>(null)
        private set

    private fun recorder(context: Context): DiagnosticsRepository = (context.applicationContext as KiteApp).container.diagnostics

    fun buildReport(context: Context, options: ReportOptions): ProbeReport {
        val obd = obdSection(options)
        val location = locationSection(context)
        val sensors = ProbeRunner.sensors?.let { s ->
            s.copy(list = s.list.map { info -> info.copy(file = info.file ?: SensorLogger.files[info.typeId]) })
        }
        val allCameras = CameraRunner.section
        val cameras = allCameras?.let { c ->
            if (!options.omitMedia) c else c.copy(
                list = c.list.map { it.copy(stillFile = null, clipFile = null) },
                access = c.access?.let { a -> a.copy(screenCapture = a.screenCapture?.copy(stillFile = null)) },
            )
        }
        // Judge from what happened, not from what the zip includes: leaving
        // photos out must not turn "stills taken" into "no still".
        val answers = ReportAnswers.compute(ProbeRunner.device, ProbeRunner.graphics, allCameras, location, sensors, obd, StressRunner.liveSection(), stressInBuild = BuildConfig.FIELD_TEST)
        val crossCheck = if (options.omitMedia) CrossCheckStore.entries.map { it.copy(photo = null) } else CrossCheckStore.entries
        val problems = recorder(context).problems()
        return ProbeReport(
            createdAt = OffsetDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString(),
            app = AppInfo(BuildConfig.VERSION_NAME, BuildInfo.shortCommit(BuildConfig.COMMIT)),
            options = options,
            device = ProbeRunner.device,
            graphics = ProbeRunner.graphics,
            cameras = cameras,
            location = location,
            sensors = sensors,
            inputs = ProbeRunner.inputs,
            obd = obd,
            crossCheck = crossCheck,
            stress = StressRunner.liveSection(),
            answers = answers,
            crashes = problems.filter { it.kind == ProblemKind.CRASH }.map { problemLine(it) },
            unexpectedStops = problems.filter { it.kind != ProblemKind.CRASH }.map { problemLine(it) },
            carProfile = profileText(Drive.profile),
            testRun = testLines(context),
        )
    }

    /** What "Run all" gave, one line per step; the report step itself is not in its own report. */
    private fun testLines(context: Context): List<String> {
        val run = (context.applicationContext as KiteApp).container.carTests.run.value
        if (run.steps.isEmpty()) return emptyList()
        return CarTestStep.entries.filter { it != CarTestStep.REPORT }.map { step ->
            val r = run.result(step)
            "${step.label}: ${r.state.name.lowercase()}" + if (r.note.isEmpty()) "" else " (${r.note})"
        }
    }

    private fun problemLine(p: app.kite.probe.domain.model.Problem) =
        "#${p.id} ${p.title} (${java.time.Instant.ofEpochMilli(p.atMs).truncatedTo(ChronoUnit.SECONDS)})"

    private fun profileText(p: CarProfile) = buildString {
        append("Name: ${p.name}\nFuel: ${p.fuelType}\nTank: ${p.tankLitres} L\nEngine: ${p.displacementLitres} L\nRed line: ${p.redlineRpm} rpm\n")
        append("Typical economy: ${p.typicalKmPerLitre} km/L\nOdometer entered: ${p.odometerKm ?: "not set"} km\nDistance measured by Kite: ${"%.1f".format(java.util.Locale.ROOT, p.appDistanceKm)} km\n")
        append("Engine hours (Kite): ${"%.1f".format(java.util.Locale.ROOT, p.engineHours)}\nLast oil change: ${p.lastOilChangeKm ?: "?"} km on ${p.lastOilChangeDate ?: "?"}, every ${p.oilIntervalKm} km or ${p.oilIntervalMonths} months")
    }

    private fun obdSection(options: ReportOptions): ObdSection? {
        val info = ObdManager.startInfo ?: return null
        val rows = ObdManager.lastRows
        val demo = ObdManager.lastWasDemo || ObdManager.isDemo
        val notes = ArrayList<String>()
        notes += info.notes
        if (demo) notes += "These values come from Kite's built-in demo car, not a real car."
        if (info.supported.isEmpty()) notes += "The adapter answered, but the car did not. Was the ignition on?"
        Pids.ALL.filter { it.pid !in info.supported }.takeIf { it.isNotEmpty() }?.let { missing ->
            notes += "Not offered by this car: " + missing.joinToString { it.label }
        }
        val status = when {
            demo -> Status.PARTIAL
            info.supported.isEmpty() -> Status.FAILED
            rows.none { it.samples > 0 } -> Status.PARTIAL
            else -> Status.OK
        }
        return ObdSection(
            status = status,
            notes = notes.joinToString("\n"),
            adapter = ObdAdapter(
                name = ObdManager.lastSource ?: ObdManager.source,
                voltage = info.adapterVoltage,
                protocol = info.protocol,
                elmVersion = info.elmVersion,
                protocolNumber = info.protocolNumber,
                multiPidWorks = ObdManager.multiPidResult,
            ),
            vin = if (options.omitVin) null else info.vin,
            supportedPids = info.supported.sorted().map { Pids.request(it) },
            pids = Pids.ALL.map { def ->
                val row = rows.firstOrNull { it.pid == def.pid }
                ObdPidStat(
                    pid = Pids.request(def.pid),
                    name = def.key,
                    unit = def.unit,
                    supported = def.pid in info.supported,
                    samples = row?.samples ?: 0,
                    achievedHz = row?.hz,
                    roundTripMsMedian = row?.rttMs,
                    noDataCount = row?.noData ?: 0,
                )
            },
            faultCodes = info.faultCodes,
            file = "obd.csv",
            rawFile = "obd_raw.log",
            demo = demo,
        )
    }

    private fun locationSection(context: Context): LocationSection? {
        val g = GpsMonitor
        if (!g.running && g.fixCount == 0) return null
        val notes = ArrayList<String>()
        g.problem?.let { notes += it }
        if (g.fixCount == 0) notes += "No GPS fix yet. GPS needs open sky; it can take a few minutes the first time."
        return LocationSection(
            status = when {
                g.fixCount > 0 && (g.accuracyMedian() ?: 99.0) <= 10.0 -> Status.OK
                g.fixCount > 0 -> Status.PARTIAL
                else -> Status.FAILED
            },
            notes = notes.joinToString("\n"),
            constellations = g.constellations,
            satellitesUsedMax = g.maxSatellitesUsed.takeIf { it > 0 },
            accuracyMetersMedian = g.accuracyMedian(),
            rawMeasurements = g.rawMeasurements(context),
            samples = g.fixCount,
            file = "gps.csv",
        )
    }

    fun export(context: Context, options: ReportOptions): ExportResult {
        AppLog.i("export", "Building the report (reduceLocation=${options.reduceLocation}, omitVin=${options.omitVin}, omitMedia=${options.omitMedia})")
        SessionLog.flushAll()
        val sessions = SessionLog.allSessions(context).let { all ->
            // This run is always in, even when the clock is wrong (a car unit has no battery).
            val now = SessionLog.dir(context)
            if (options.allRuns) all else Retention.newest(all.map { it.name }, NEWEST_RUNS).let { keep -> all.filter { it.name in keep || it == now } }
        }
        val report = buildReport(context, options.copy(runsIncluded = sessions.size))
        val now = OffsetDateTime.now()
        val model = (ProbeRunner.device?.model ?: Build.MODEL).replace(Regex("[^A-Za-z0-9-]+"), "-").trim('-').ifEmpty { "tablet" }
        val root = "Kite-Probe-${now.format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))}-$model"
        val vin = ObdManager.startInfo?.vin

        val entries = ArrayList<PackEntry>()
        entries += PackEntry.text("report.html", ReportHtml.render(report))
        entries += PackEntry.text("report.json", ReportJson.encodeToString(ProbeReport.serializer(), report))
        entries += PackEntry.text("summary.md", SummaryMd.render(report))
        // Car expenses (D38): dates and amounts only, no SMS text.
        if (ExpensesStore.all.isNotEmpty()) entries += PackEntry.text("expenses.csv", ExpensesStore.csv())
        val tabletHtml = ReportHtml.render(report, tabletOnly = true)
        entries += PackEntry.text("tablet-report.html", tabletHtml)

        // The recorder's journal and problems: always, whichever runs are chosen.
        for ((path, f) in recorder(context).exportFiles()) {
            entries += if (options.omitVin && vin != null) PackEntry.lines(path, f) { Redact.vinText(it, vin) } else PackEntry.file(path, f)
        }

        for (session in sessions) {
            val files = session.listFiles().orEmpty().sortedBy { it.name }
            for (f in files) {
                if (f.isDirectory) {
                    if (f.name == "media" && !options.omitMedia) {
                        f.listFiles().orEmpty().sortedBy { it.name }.forEach { m -> entries += PackEntry.file("media/${session.name}/${m.name}", m) }
                    }
                    continue
                }
                val path = "logs/${session.name}/${f.name}"
                entries += when {
                    f.name == "gps.csv" && options.reduceLocation -> PackEntry.lines(path, f) { Redact.gpsLine(it) }
                    f.name == "obd_raw.log" && options.omitVin -> PackEntry.lines(path, f) { Redact.obdRawLine(it, vin) }
                    options.omitVin && vin != null && (f.name.endsWith(".log") || f.name.endsWith(".txt")) -> PackEntry.lines(path, f) { Redact.vinText(it, vin) }
                    else -> PackEntry.file(path, f)
                }
            }
        }

        // Crash clues from runs left out above still go in (field report 1: a crash file was missing).
        val all = SessionLog.allSessions(context)
        val extra = app.kite.probe.core.CrashScan.extraForExport(
            all.associate { r -> r.name to r.listFiles().orEmpty().filter { it.isFile }.map { it.name } },
            sessions.map { it.name }.toSet(),
        )
        for ((run, name) in extra) {
            val f = File(all.first { it.name == run }, name)
            val path = app.kite.probe.core.CrashScan.zipPath(run, name)
            entries += if (options.omitVin && vin != null) PackEntry.lines(path, f) { Redact.vinText(it, vin) } else PackEntry.file(path, f)
        }
        if (extra.isNotEmpty()) AppLog.i("export", "Added ${extra.size} crash files from older runs")

        val dir = File(context.cacheDir, "exports").also { d ->
            d.mkdirs()
            d.listFiles()?.forEach { it.delete() } // keep only the newest export in cache
        }
        val zip = File(dir, "$root.zip")
        val manifest = zip.outputStream().use { Packager.pack(it, root, report.createdAt, entries) }
        val tablet = File(dir, "Kite-Tablet-Report-${now.format(DateTimeFormatter.ofPattern("yyyyMMdd"))}-$model.html")
        tablet.writeText(tabletHtml)
        val copy = copyToDocuments(context, zip)
        pruneDocuments(context)
        AppLog.i("export", "Wrote ${zip.name}: ${manifest.files.size} files, ${zip.length()} bytes. Documents copy: $copy")
        return ExportResult(zip, tablet, manifest.files.size + 1, zip.length(), copy).also { latest = it }
    }

    /** Keeps a copy in Documents/Kite/ (Android 10+, no permission needed). */
    private fun copyToDocuments(context: Context, file: File): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "not on Android 9 and older: use Save to…"
        return try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOCUMENTS + "/Kite")
            }
            val resolver = context.contentResolver
            val uri: Uri = resolver.insert(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
                ?: return "Android refused the copy"
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            "Documents/Kite/${file.name}"
        } catch (e: Exception) {
            "copy failed (${e.javaClass.simpleName})"
        }
    }

    /** Deletes every report zip this app put in Documents/Kite. For "Delete all my data". */
    fun deleteDocumentCopies(context: Context) = pruneDocuments(context, keep = 0)

    /** Keeps only the newest [keep] Kite zips in Documents/Kite (ours only; Android 10+). */
    private fun pruneDocuments(context: Context, keep: Int = NEWEST_DOCUMENT_COPIES) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        runCatching {
            val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val found = ArrayList<Pair<Long, String>>()
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                arrayOf(Environment.DIRECTORY_DOCUMENTS + "/Kite/", "Kite-Probe-%.zip"),
                null,
            )?.use { c ->
                while (c.moveToNext()) found += c.getLong(0) to c.getString(1)
            }
            val old = found.sortedBy { it.second }.dropLast(keep)
            for ((id, name) in old) {
                context.contentResolver.delete(android.content.ContentUris.withAppendedId(collection, id), null, null)
                AppLog.i("export", "Removed old copy Documents/Kite/$name")
            }
        }
    }

    const val NEWEST_RUNS = 3
    const val NEWEST_DOCUMENT_COPIES = 3

    /** Copies [file] to a place the user picked with "Save to…" (for example a USB drive). */
    fun saveTo(context: Context, file: File, target: Uri): String = try {
        context.contentResolver.openOutputStream(target)?.use { out -> file.inputStream().use { it.copyTo(out) } }
        AppLog.i("export", "Saved ${file.name} to a picked place")
        "Saved."
    } catch (e: Exception) {
        "Could not save: ${e.message}"
    }

    /** Total size of all logs and media on the tablet, in bytes. */
    fun storedBytes(context: Context): Long =
        SessionLog.allSessions(context).sumOf { s -> s.walkTopDown().filter { it.isFile }.sumOf { it.length() } }

    /** Deletes every earlier run's folder. The current run stays. Returns how many were deleted. */
    fun deleteOldRuns(context: Context): Int {
        val current = SessionLog.dir(context)
        val old = SessionLog.allSessions(context).filter { it != current }
        old.forEach { it.deleteRecursively() }
        AppLog.i("export", "Deleted ${old.size} earlier runs")
        return old.size
    }
}
