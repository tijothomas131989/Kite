package app.kite.probe.drive

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import android.system.Os
import java.io.File
import java.io.OutputStream
import java.time.LocalDate

/**
 * The pendrive, through Android's folder picker: the user picks it once and Kite
 * writes only Kite/Recordings/<date> inside it. No storage permission.
 */
object PendriveStore {
    /** Keeps access to the folder the user picked. */
    fun keep(context: Context, tree: Uri) {
        context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        DriveSettings.updateTree(tree.toString())
    }

    /** The folder for [date], making Kite/Recordings/date as needed; throws with the reason. */
    fun dayFolder(context: Context, tree: Uri, date: LocalDate): Uri {
        var dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        // If the folder picked is Kite, or Recordings, do not make it again inside itself.
        var names = RecordingNames.folders(date)
        val picked = name(context, dir)
        if (picked == RecordingNames.ROOT) names = names.drop(1)
        if (picked == RecordingNames.RECORDINGS) names = names.drop(2)
        for (n in names) {
            dir = child(context, tree, dir, n)?.uri
                ?: DocumentsContract.createDocument(context.contentResolver, dir, DocumentsContract.Document.MIME_TYPE_DIR, n)
                ?: error("could not make the folder $n")
        }
        return dir
    }

    fun create(context: Context, folder: Uri, name: String, mime: String): Pair<Uri, ParcelFileDescriptor> {
        val file = DocumentsContract.createDocument(context.contentResolver, folder, mime, name) ?: error("could not make $name")
        val pfd = context.contentResolver.openFileDescriptor(file, "rw") ?: error("could not open $name")
        return file to pfd
    }

    fun output(context: Context, folder: Uri, name: String, mime: String): OutputStream {
        val file = DocumentsContract.createDocument(context.contentResolver, folder, mime, name) ?: error("could not make $name")
        return context.contentResolver.openOutputStream(file, "w") ?: error("could not open $name")
    }

    fun delete(context: Context, document: Uri) {
        runCatching { DocumentsContract.deleteDocument(context.contentResolver, document) }
    }

    /** Free bytes on the drive that holds the open file [pfd]; null when the system will not say. */
    fun freeBytes(pfd: ParcelFileDescriptor): Long? = runCatching {
        val s = Os.fstatvfs(pfd.fileDescriptor)
        s.f_bavail * s.f_frsize
    }.getOrNull()

    data class Child(val uri: Uri, val name: String, val size: Long, val folder: Boolean)

    fun children(context: Context, tree: Uri, folder: Uri): List<Child> {
        val list = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(folder))
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val out = ArrayList<Child>()
        context.contentResolver.query(list, columns, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                out += Child(
                    DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0)),
                    c.getString(1) ?: "",
                    c.getLong(2),
                    c.getString(3) == DocumentsContract.Document.MIME_TYPE_DIR,
                )
            }
        }
        return out
    }

    private fun child(context: Context, tree: Uri, parent: Uri, name: String): Child? =
        children(context, tree, parent).firstOrNull { it.folder && it.name == name }

    private fun name(context: Context, doc: Uri): String? =
        context.contentResolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    /** Makes room by the loop rules; returns how many files went. */
    fun makeRoom(context: Context, tree: Uri, today: LocalDate, driveStart: String, free: Long, wanted: Long): Int {
        val recordings = recordingsFolder(context, tree) ?: return 0
        val files = HashMap<StoredFile, Uri>()
        for (d in children(context, tree, recordings).filter { it.folder }) {
            for (f in children(context, tree, d.uri).filter { !it.folder }) files[StoredFile(d.name, f.name, f.size)] = f.uri
        }
        val gone = LoopRules.toDelete(files.keys.toList(), free, wanted, today.toString(), driveStart)
        gone.forEach { s -> files[s]?.let { delete(context, it) } }
        return gone.size
    }

    /** The folder that holds the date folders, found again from the picked one. */
    private fun recordingsFolder(context: Context, tree: Uri): Uri? {
        var dir = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        var names = listOf(RecordingNames.ROOT, RecordingNames.RECORDINGS)
        val picked = name(context, dir)
        if (picked == RecordingNames.ROOT) names = names.drop(1)
        if (picked == RecordingNames.RECORDINGS) names = emptyList()
        for (n in names) dir = child(context, tree, dir, n)?.uri ?: return null
        return dir
    }

    /** The drives Android shows, and their formats where /proc/mounts says. */
    fun volumes(context: Context): String {
        val sm = context.getSystemService(StorageManager::class.java)
        val mounts = runCatching { File("/proc/mounts").readLines() }.getOrDefault(emptyList())
        val formats = mounts.filter { "/media_rw/" in it || " /storage/" in it }
            .mapNotNull { line -> line.split(' ').takeIf { it.size > 2 }?.let { "${it[1].substringAfterLast('/')}: ${it[2]}" } }
            .distinct()
        val seen = sm.storageVolumes.joinToString { "${it.getDescription(context)}${if (it.isRemovable) " (removable)" else ""} ${it.state}" }
        return "Drives: $seen. Formats: ${formats.joinToString().ifBlank { "not readable" }}."
    }

    /** Writes 64 MB to the folder and times it, then removes the file; returns the report line. */
    fun test(context: Context, tree: Uri): String {
        val folder = dayFolder(context, tree, LocalDate.now())
        val (file, pfd) = create(context, folder, "write-test.bin", "application/octet-stream")
        try {
            val block = ByteArray(1 shl 20) { (it % 251).toByte() }
            val start = System.nanoTime()
            ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
                repeat(64) { out.write(block) }
                out.flush()
                out.fd.sync()
            }
            val seconds = (System.nanoTime() - start) / 1e9
            return "Wrote 64 MB at %.1f MB/s.".format(64 * 1.048576 / seconds)
        } finally {
            delete(context, file)
        }
    }

    /** The maker's own recordings on the drive (files with video endings, two levels deep), newest names first. */
    fun makerVideos(context: Context, tree: Uri): String {
        val found = ArrayList<String>()
        fun look(folder: Uri, path: String, depth: Int) {
            for (c in children(context, tree, folder)) {
                if (c.folder) {
                    if (depth < 2 && c.name != RecordingNames.ROOT) look(c.uri, "$path${c.name}/", depth + 1)
                } else if (c.name.substringAfterLast('.').lowercase() in listOf("ts", "mp4", "mkv", "avi", "mov", "h264")) {
                    found += "$path${c.name} (${c.size / 1_000_000} MB)"
                }
            }
        }
        look(DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)), "", 0)
        return if (found.isEmpty()) "No video files in this folder." else "${found.size} video file(s), for example: ${found.sortedDescending().take(8).joinToString()}."
    }
}
