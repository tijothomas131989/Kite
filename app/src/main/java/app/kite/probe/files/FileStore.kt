package app.kite.probe.files

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import app.kite.probe.domain.model.FileCategory
import app.kite.probe.domain.model.FileEntry
import app.kite.probe.domain.model.FileKind
import app.kite.probe.domain.usecase.FileLibrary
import app.kite.probe.log.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * The Files page's shelves (D86). Files the user adds are copied into files/library/ (private
 * to Kite, never uploaded) with an index in files/library/index.json. Kite's own camera
 * recordings and stills are listed from where they are, not copied.
 */
object FileStore {
    @Serializable
    private data class Row(
        val id: String,
        val name: String,
        val category: String,
        val kind: String,
        val bytes: Long,
        val addedMs: Long,
        val file: String,
    )

    private val json = Json { ignoreUnknownKeys = true }
    private val ser = ListSerializer(Row.serializer())

    /** Files the user added, then Kite's recordings. */
    var all: List<FileEntry> by mutableStateOf(emptyList())
        private set
    private var added: List<FileEntry> = emptyList()
    private var found: List<FileEntry> = emptyList()

    fun dir(context: Context): File = File(context.applicationContext.filesDir, LIBRARY).also { it.mkdirs() }
    private fun index(context: Context) = File(dir(context), "index.json")

    fun file(context: Context, e: FileEntry): File = File(context.applicationContext.filesDir, e.path)

    /** Reads the index and looks for recordings. Off the main thread. */
    suspend fun load(context: Context) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val rows = runCatching { json.decodeFromString(ser, index(app).readText()) }.getOrDefault(emptyList())
        added = rows.mapNotNull { r ->
            val e = FileEntry(r.id, r.name, FileCategory.ofSlug(r.category), runCatching { FileKind.valueOf(r.kind) }.getOrDefault(FileKind.OTHER), r.bytes, r.addedMs, "$LIBRARY/${r.file}")
            e.takeIf { file(app, it).isFile }
        }
        found = scanRecordings(app)
        publish()
    }

    private fun publish() { all = added + found }

    /** Camera recordings and stills Kite made (files/sessions/…/media and …/stress). */
    private fun scanRecordings(context: Context): List<FileEntry> {
        val root = File(context.filesDir, "sessions")
        val out = ArrayList<FileEntry>()
        root.listFiles().orEmpty().forEach { session ->
            for (sub in listOf("media", "stress")) {
                File(session, sub).listFiles().orEmpty().forEach { f ->
                    val kind = FileLibrary.kindOf(null, f.name)
                    if (f.isFile && f.length() > 0 && (kind == FileKind.VIDEO || kind == FileKind.IMAGE)) {
                        val rel = f.relativeTo(context.filesDir).path
                        out += FileEntry("rec:$rel", "${session.name} ${f.name}", FileCategory.RECORDING, kind, f.length(), f.lastModified(), rel, found = true)
                    }
                }
            }
        }
        return out
    }

    sealed interface Added {
        data class Ok(val entry: FileEntry) : Added
        data class Failed(val why: String) : Added
    }

    /**
     * Copies [uri] (from the photo picker, the file picker or the camera) onto [category]'s
     * shelf. Checks the size and free space first; a half-copied file is removed.
     */
    suspend fun add(context: Context, uri: Uri, category: FileCategory?, nameHint: String? = null): Added = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val cr = app.contentResolver
        var display: String? = nameHint
        var size = -1L
        runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    if (display == null && !c.isNull(0)) display = c.getString(0)
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        val mime = runCatching { cr.getType(uri) }.getOrNull()
        val name = FileLibrary.cleanName(display, "File")
        if (size > FileLibrary.MAX_BYTES) return@withContext Added.Failed("$name is too big (${FileLibrary.sizeText(size)}).")
        val d = dir(app)
        if (size > 0 && d.usableSpace - size < FileLibrary.KEEP_FREE_BYTES) {
            return@withContext Added.Failed("Not enough free space for $name (${FileLibrary.sizeText(size)}).")
        }
        val id = UUID.randomUUID().toString()
        val stored = "$id.${FileLibrary.extensionFor(mime, name)}"
        val target = File(d, stored)
        val copied = runCatching {
            cr.openInputStream(uri)?.use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > FileLibrary.MAX_BYTES) error("too big")
                        out.write(buf, 0, n)
                    }
                    total
                }
            } ?: error("could not open")
        }
        val bytes = copied.getOrElse {
            target.delete()
            AppLog.i("files", "Add failed: ${it.javaClass.simpleName} ${it.message}")
            return@withContext Added.Failed(if (it.message == "too big") "$name is too big." else "Could not read $name.")
        }
        val kind = FileLibrary.kindOf(mime, name)
        val cat = category ?: FileLibrary.guess(name) ?: if (kind == FileKind.VIDEO) FileCategory.RECORDING else FileCategory.OTHER
        val e = FileEntry(id, name, cat, kind, bytes, System.currentTimeMillis(), "$LIBRARY/$stored")
        added = listOf(e) + added
        save(app)
        AppLog.i("files", "Added a ${kind.name} to ${cat.slug} (${FileLibrary.sizeText(bytes)})")
        Added.Ok(e)
    }

    /** Saves [text] (the car health summary) as a report on the Health shelf. */
    suspend fun addHealthReport(context: Context, text: String): FileEntry = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val id = UUID.randomUUID().toString()
        val stored = "$id.txt"
        val f = File(dir(app), stored)
        f.writeText(text)
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("d MMM yyyy HH.mm"))
        val e = FileEntry(id, "Car health $stamp.txt", FileCategory.HEALTH, FileKind.TEXT, f.length(), System.currentTimeMillis(), "$LIBRARY/$stored")
        added = listOf(e) + added
        save(app)
        AppLog.i("files", "Saved a health report")
        e
    }

    /** A camera photo goes here first, then [add] files it. */
    fun captureTarget(context: Context): Pair<File, Uri> {
        val f = File(dir(context), "camera-capture.jpg")
        f.delete()
        return f to uriOf(context, f)
    }

    suspend fun rename(context: Context, e: FileEntry, name: String) = change(context, e) { it.copy(name = FileLibrary.cleanName(name, it.name)) }

    suspend fun move(context: Context, e: FileEntry, to: FileCategory) = change(context, e) { it.copy(category = to) }

    private suspend fun change(context: Context, e: FileEntry, f: (FileEntry) -> FileEntry) = withContext(Dispatchers.IO) {
        if (e.found) return@withContext
        added = added.map { if (it.id == e.id) f(it) else it }
        save(context.applicationContext)
    }

    suspend fun delete(context: Context, e: FileEntry) = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        file(app, e).delete()
        if (e.found) {
            found = found.filterNot { it.id == e.id }
            publish()
        } else {
            added = added.filterNot { it.id == e.id }
            save(app)
        }
        AppLog.i("files", "Deleted a ${e.kind.name} from ${e.category.slug}")
    }

    private fun save(context: Context) {
        publish()
        val rows = added.map { Row(it.id, it.name, it.category.slug, it.kind.name, it.bytes, it.addedMs, it.path.removePrefix("$LIBRARY/")) }
        val f = index(context)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(json.encodeToString(ser, rows))
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    /** A content address other apps may read once the user taps Open or Share. */
    fun uriOf(context: Context, f: File): Uri = FileProvider.getUriForFile(context, context.packageName + ".files", f)

    fun mimeOf(e: FileEntry): String = when (e.kind) {
        FileKind.PDF -> "application/pdf"
        FileKind.IMAGE -> when (e.path.substringAfterLast('.').lowercase()) {
            "png" -> "image/png"; "webp" -> "image/webp"; "heic", "heif" -> "image/heic"; else -> "image/jpeg"
        }
        FileKind.VIDEO -> "video/*"
        FileKind.TEXT -> "text/plain"
        FileKind.OTHER -> "application/octet-stream"
    }

    /** Total size of the files the user added. */
    fun addedBytes(): Long = added.sumOf { it.bytes }

    const val LIBRARY = "library"
}
