package app.kite.probe.drive

import android.content.Context
import android.net.Uri
import app.kite.probe.location.GpsMonitor
import app.kite.probe.log.AppLog
import app.kite.probe.trip.Drive
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The data files beside the videos of one drive: GPS, OBD, events and a summary.
 * Rows are written out at once, so a power cut loses at most a second.
 * No VIN is written.
 */
class TripLog(private val context: Context, private val folder: Uri?, inside: File, private val start: LocalDateTime) {
    private val clock = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS", Locale.ENGLISH)
    private val gps = open("gps.csv", "text/csv", inside)?.also { line(it, TripRows.GPS_HEADER) }
    private val obd = open("obd.csv", "text/csv", inside)?.also { line(it, TripRows.OBD_HEADER) }
    private val log = open("log.txt", "text/plain", inside)
    private val info = open("trip.json", "application/json", inside)
    private var lastRoad: String? = null

    private fun open(kind: String, mime: String, inside: File): OutputStream? = runCatching {
        val name = RecordingNames.data(start.toLocalTime(), kind)
        if (folder != null) PendriveStore.output(context, folder, name, mime) else FileOutputStream(File(inside, name))
    }.onFailure { AppLog.i("record", "No $kind file: ${it.message}") }.getOrNull()

    private fun line(out: OutputStream?, text: String) {
        out ?: return
        runCatching {
            out.write((text + "\n").toByteArray())
            out.flush()
        }
    }

    fun event(text: String) = line(log, "${LocalDateTime.now().format(clock)} $text")

    /** One row of each, with what is known now. */
    fun sample() {
        val road = Navigator.warning
        if (road != lastRoad) {
            lastRoad = road
            event("road check: ${road ?: "back on the map"}")
        }
        val time = LocalDateTime.now().format(clock)
        GpsMonitor.fix?.let { f ->
            line(
                gps,
                TripRows.gps(
                    time, f.latitude, f.longitude, GpsMonitor.freshSpeedKmh(), f.bearingDeg?.toDouble(), f.accuracyM?.toDouble(),
                    GpsMonitor.satellitesUsed,
                ),
            )
        }
        Drive.dash?.let { d ->
            if (d.speedObd != null || d.rpm != null || d.voltage != null) {
                line(obd, TripRows.obd(time, d.speedObd, d.rpm, d.coolantC, d.fuelPct, d.voltage))
            }
        }
    }

    /** Writes the summary (once, at the end) and closes the files. */
    fun close(camera: String, size: String, summary: String) {
        line(
            info,
            buildJsonObject {
                put("start", start.format(clock))
                put("end", LocalDateTime.now().format(clock))
                put("camera", camera)
                put("size", size)
                put("summary", summary)
                put("app", app.kite.probe.BuildInfo.label(app.kite.probe.BuildConfig.VERSION_NAME, app.kite.probe.BuildConfig.COMMIT))
            }.toString(),
        )
        for (o in listOf(gps, obd, log, info)) runCatching { o?.close() }
    }
}
