package app.kite.probe.report

import kotlinx.serialization.Serializable
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Redaction applied while files are copied into the export. The stored
 * originals are never changed. Pure: tested in PackagerTest.
 */
object Redact {
    /** Rounds a coordinate to 3 decimals (about 110 m). Leaves anything else alone. */
    fun coordinate(text: String): String {
        val v = text.toDoubleOrNull() ?: return text
        return String.format(Locale.ROOT, "%.3f", v)
    }

    /**
     * gps.csv line: columns elapsed_ns, wall_iso, lat, lon, … The header and
     * short lines pass unchanged.
     */
    fun gpsLine(line: String): String {
        val parts = line.split(',')
        if (parts.size < 4 || parts[2].toDoubleOrNull() == null) return line
        return (parts.take(2) + coordinate(parts[2]) + coordinate(parts[3]) + parts.drop(4)).joinToString(",")
    }

    /**
     * obd_raw.log line: columns elapsed_ns, wall_iso, command, rtt_ms, reply.
     * The reply to 0902 (the VIN request) is replaced, and the VIN text, if
     * known, is removed wherever it appears.
     */
    fun obdRawLine(line: String, vin: String?): String {
        val parts = line.split(',', limit = 5)
        val out = if (parts.size == 5 && parts[2] == "0902") parts.take(4).joinToString(",") + ",VIN removed" else line
        return vinText(out, vin)
    }

    fun vinText(line: String, vin: String?): String =
        if (vin.isNullOrBlank() || vin.length < 5) line else line.replace(vin, "[VIN removed]")
}

@Serializable
data class ManifestFile(val path: String, val bytes: Long, val sha256: String)

@Serializable
data class Manifest(val createdAt: String, val root: String, val files: List<ManifestFile>)

/** One file going into the zip: from memory, or from disk with an optional per-line change. */
class PackEntry private constructor(
    val path: String,
    val bytes: ByteArray?,
    val file: File?,
    val lineTransform: ((String) -> String)?,
) {
    companion object {
        fun text(path: String, text: String) = PackEntry(path, text.toByteArray(Charsets.UTF_8), null, null)
        fun file(path: String, file: File) = PackEntry(path, null, file, null)
        fun lines(path: String, file: File, transform: (String) -> String) = PackEntry(path, null, file, transform)
    }
}

/**
 * Writes entries into one zip under a root folder, hashing each file as it
 * goes, then adds manifest.json (path, size, SHA-256 of every file).
 */
object Packager {
    fun pack(out: OutputStream, root: String, createdAt: String, entries: List<PackEntry>): Manifest {
        val files = ArrayList<ManifestFile>()
        val zip = ZipOutputStream(out.buffered(64 * 1024))
        val buffer = ByteArray(64 * 1024)
        for (e in entries) {
            zip.putNextEntry(ZipEntry("$root/${e.path}"))
            val digest = MessageDigest.getInstance("SHA-256")
            val counting = CountingStream(zip)
            val sink = DigestOutputStream(counting, digest)
            when {
                e.bytes != null -> sink.write(e.bytes)
                e.file != null && e.lineTransform != null -> e.file.inputStream().use { copyLines(it, sink, e.lineTransform) }
                e.file != null -> e.file.inputStream().use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        sink.write(buffer, 0, n)
                    }
                }
            }
            sink.flush()
            zip.closeEntry()
            files += ManifestFile(e.path, counting.count, hex(digest.digest()))
        }
        val manifest = Manifest(createdAt, root, files)
        zip.putNextEntry(ZipEntry("$root/manifest.json"))
        zip.write(ReportJson.encodeToString(Manifest.serializer(), manifest).toByteArray(Charsets.UTF_8))
        zip.closeEntry()
        zip.finish()
        zip.flush()
        return manifest
    }

    fun sha256(bytes: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun copyLines(input: InputStream, out: OutputStream, transform: (String) -> String) {
        val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
        val writer = out.writer(Charsets.UTF_8)
        while (true) {
            val line = reader.readLine() ?: break
            writer.write(transform(line))
            writer.write("\n")
        }
        writer.flush()
    }

    private fun hex(b: ByteArray): String {
        val sb = StringBuilder(b.size * 2)
        for (x in b) sb.append(String.format(Locale.ROOT, "%02x", x.toInt() and 0xFF))
        return sb.toString()
    }

    /** Counts bytes on their way into the zip; does not close the zip. */
    private class CountingStream(private val target: OutputStream) : OutputStream() {
        var count = 0L
        override fun write(b: Int) {
            target.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            target.write(b, off, len)
            count += len
        }

        override fun flush() = target.flush()
        override fun close() = Unit
    }
}
