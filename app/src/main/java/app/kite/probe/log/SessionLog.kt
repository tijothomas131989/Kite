package app.kite.probe.log

import android.content.Context
import android.os.SystemClock
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * One folder per app run: files/sessions/<date-time>/. The report exporter
 * (P7) zips it. Everything stays in the app's private storage until exported.
 */
object SessionLog {
    private var dir: File? = null

    @Synchronized
    fun dir(context: Context): File {
        dir?.let { return it }
        val name = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
        val d = File(File(context.applicationContext.filesDir, "sessions"), name)
        d.mkdirs()
        dir = d
        return d
    }

    /** Every session folder, oldest first. */
    fun allSessions(context: Context): List<File> =
        File(context.applicationContext.filesDir, "sessions").listFiles { f -> f.isDirectory }.orEmpty().sortedBy { it.name }

    /** Opens (or appends to) a CSV in this session's folder, writing the header if the file is new. */
    fun csv(context: Context, name: String, header: String): CsvWriter = CsvWriter(File(dir(context), name), header)
}

/**
 * CSV writer following docs/PROBE-REPORT-SCHEMA.md: first columns elapsed_ns
 * and wall_iso, '.' decimals, UTF-8, '\n'. Buffered, flushed at most once a
 * second and on close. The row builder is reused.
 */
class CsvWriter(file: File, header: String) {
    private val isNew = !file.exists() || file.length() == 0L
    private val out: BufferedWriter = BufferedWriter(OutputStreamWriter(FileOutputStream(file, true), Charsets.UTF_8), 16 * 1024)
    private val row = StringBuilder(256)
    private var lastFlushNs = 0L

    init {
        if (isNew) {
            out.write("elapsed_ns,wall_iso,")
            out.write(header)
            out.write("\n")
        }
    }

    /** Writes one row: the two clock columns, then [fields] joined by commas. Thread-safe. */
    @Synchronized
    fun row(vararg fields: Any?) {
        row.setLength(0)
        row.append(SystemClock.elapsedRealtimeNanos()).append(',').append(Instant.now().toString())
        for (f in fields) {
            row.append(',')
            when (f) {
                null -> Unit
                is String -> appendQuoted(f)
                else -> row.append(f.toString())
            }
        }
        row.append('\n')
        out.append(row)
        val now = SystemClock.elapsedRealtimeNanos()
        if (now - lastFlushNs > 1_000_000_000L) {
            out.flush()
            lastFlushNs = now
        }
    }

    /**
     * One row of numbers without boxing: for sensor loops. Writes the clock
     * columns and the first [count] values of [values].
     */
    @Synchronized
    fun rowFloats(elapsedNs: Long, values: FloatArray, count: Int) {
        row.setLength(0)
        row.append(elapsedNs).append(',').append(Instant.now().toString())
        for (i in 0 until count) row.append(',').append(values[i])
        row.append('\n')
        out.append(row)
        val now = SystemClock.elapsedRealtimeNanos()
        if (now - lastFlushNs > 1_000_000_000L) {
            out.flush()
            lastFlushNs = now
        }
    }

    @Synchronized
    fun flush() {
        runCatching { out.flush() }
    }

    @Synchronized
    fun close() {
        runCatching { out.flush() }
        runCatching { out.close() }
    }

    private fun appendQuoted(s: String) {
        if (s.none { it == ',' || it == '"' || it == '\n' || it == '\r' }) {
            row.append(s)
            return
        }
        row.append('"')
        for (c in s) {
            when (c) {
                '"' -> row.append("\"\"")
                '\r', '\n' -> row.append('|')
                else -> row.append(c)
            }
        }
        row.append('"')
    }
}
