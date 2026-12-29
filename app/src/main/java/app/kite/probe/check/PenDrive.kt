package app.kite.probe.check

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.system.Os
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate
import java.util.Locale

/**
 * Question 5, and the folder for recordings: Kite / Recordings / date on the
 * drive the helper picked, through Android's own folder access (no extra
 * permission). Also reads the car's own video folder for question 3.
 */
object PenDrive {
    private const val TEST_MB = 64

    /** The folder for [date] under the picked drive, made if missing. */
    fun dayFolder(context: Context, tree: Uri, date: String = LocalDate.now().toString()): Uri {
        var dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        for (name in RecordingNames.folders(date)) {
            // Picking the Kite folder itself (or inside it) must not make Kite/Kite.
            dir = child(context, tree, dir, name) ?: DocumentsContract.createDocument(
                context.contentResolver, dir, DocumentsContract.Document.MIME_TYPE_DIR, name,
            ) ?: error("the drive refused to make the folder $name")
        }
        return dir
    }

    private data class Entry(val id: String, val name: String, val size: Long, val modified: Long, val dir: Boolean)

    private fun list(context: Context, tree: Uri, documentId: String): List<Entry> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, documentId)
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val out = ArrayList<Entry>()
        context.contentResolver.query(children, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                out += Entry(c.getString(0), c.getString(1) ?: "?", c.getLong(2), c.getLong(3), c.getString(4) == DocumentsContract.Document.MIME_TYPE_DIR)
            }
        }
        return out
    }

    private fun child(context: Context, tree: Uri, parent: Uri, name: String): Uri? =
        list(context, tree, DocumentsContract.getDocumentId(parent))
            .firstOrNull { it.dir && it.name.equals(name, ignoreCase = true) }
            ?.let { DocumentsContract.buildDocumentUriUsingTree(tree, it.id) }

    fun create(context: Context, folder: Uri, name: String, mime: String): Pair<Uri, ParcelFileDescriptor> {
        val uri = DocumentsContract.createDocument(context.contentResolver, folder, mime, name) ?: error("the drive refused to make $name")
        val pfd = context.contentResolver.openFileDescriptor(uri, "rw") ?: error("the drive refused to open $name")
        return uri to pfd
    }

    /** Writes and removes a test file, measures the speed and lists the drives Android sees. */
    fun test(context: Context, tree: Uri): String {
        val lines = ArrayList<String>()
        try {
            val folder = dayFolder(context, tree)
            val (uri, pfd) = create(context, folder, "speed-test.bin", "application/octet-stream")
            val block = ByteArray(1024 * 1024) { it.toByte() }
            val start = SystemClock.elapsedRealtime()
            pfd.use {
                FileOutputStream(it.fileDescriptor).use { out ->
                    repeat(TEST_MB) { out.write(block) }
                    out.flush()
                    Os.fsync(it.fileDescriptor)
                }
            }
            val seconds = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1) / 1000.0
            DocumentsContract.deleteDocument(context.contentResolver, uri)
            lines += String.format(Locale.ROOT, "Yes: Kite/Recordings/%s made; %d MB written at %.1f MB a second.", LocalDate.now(), TEST_MB, TEST_MB / seconds)
        } catch (e: Exception) {
            lines += "No: ${e.message ?: e.javaClass.simpleName}"
        }
        lines += "Folder picked: ${DocumentsContract.getTreeDocumentId(tree)}"
        lines += volumes(context)
        return lines.joinToString("\n")
    }

    /** The drives Android sees, with their file system where it can be read. */
    fun volumes(context: Context): List<String> {
        val sm = context.getSystemService(StorageManager::class.java)
        val seen = sm?.storageVolumes.orEmpty().filter { it.isRemovable }.map { "Drive: ${it.getDescription(context)}, ${it.state}, id ${it.uuid ?: "none"}" }
        val mounts = runCatching {
            File("/proc/mounts").readLines()
                .filter { line -> line.split(' ').getOrNull(1)?.let { it.startsWith("/mnt/media_rw/") || it.startsWith("/storage/") } == true }
                .map { line -> line.split(' ').let { "Mounted: ${it[1]} as ${it[2]}" } }
        }.getOrDefault(emptyList())
        return (seen + mounts).ifEmpty { listOf("Android shows no removable drive.") }
    }

    /** The newest videos in the folder of the car's own app (two folders deep). */
    fun makerVideos(context: Context, tree: Uri): String {
        val found = ArrayList<Entry>()
        fun walk(id: String, depth: Int) {
            for (e in list(context, tree, id)) {
                if (e.dir && depth < 2) walk(e.id, depth + 1)
                else if (!e.dir && e.name.substringAfterLast('.').lowercase(Locale.ROOT) in setOf("ts", "mp4", "avi", "mkv", "mov")) found += e
            }
        }
        walk(DocumentsContract.getTreeDocumentId(tree), 0)
        val now = System.currentTimeMillis()
        val newest = found.sortedByDescending { it.modified }.take(8)
        return "Folder ${DocumentsContract.getTreeDocumentId(tree)}: ${found.size} videos\n" +
            newest.joinToString("\n") { "${it.name}, ${it.size / 1_048_576} MB, changed ${((now - it.modified) / 60_000).coerceAtLeast(0)} min ago" }
    }
}
