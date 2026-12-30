package app.kite.probe.domain.usecase

import app.kite.probe.domain.model.FileCategory
import app.kite.probe.domain.model.FileEntry
import app.kite.probe.domain.model.FileGroup
import app.kite.probe.domain.model.FileKind
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Rules of the Files page (D86): search, sorting, names, sizes. Pure, unit tested. */
object FileLibrary {
    /** One file may be at most this big (a 3-minute 360° video is about 60–120 MB). */
    const val MAX_BYTES = 2_000_000_000L
    /** Keep this much free after a copy, so the phone never fills up. */
    const val KEEP_FREE_BYTES = 300_000_000L

    private val day = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

    /** What kind of file this is, from its type, else its name. */
    fun kindOf(mime: String?, name: String): FileKind {
        val m = mime?.lowercase(Locale.ROOT).orEmpty()
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when {
            m == "application/pdf" || ext == "pdf" -> FileKind.PDF
            m.startsWith("image/") || ext in IMAGE_EXT -> FileKind.IMAGE
            m.startsWith("video/") || ext in VIDEO_EXT -> FileKind.VIDEO
            m.startsWith("text/") || ext in TEXT_EXT -> FileKind.TEXT
            else -> FileKind.OTHER
        }
    }

    /** A file's own extension, else one for its kind ("jpg" for a photo). */
    fun extensionFor(mime: String?, name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext.isNotEmpty() && ext.length <= 5 && ext.all { it.isLetterOrDigit() }) return ext
        return when (mime?.lowercase(Locale.ROOT)) {
            "application/pdf" -> "pdf"
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/heic", "image/heif" -> "heic"
            "video/mp4" -> "mp4"
            "video/quicktime" -> "mov"
            "video/3gpp" -> "3gp"
            "video/webm" -> "webm"
            "text/plain" -> "txt"
            else -> when (kindOf(mime, name)) {
                FileKind.IMAGE -> "jpg"
                FileKind.VIDEO -> "mp4"
                FileKind.PDF -> "pdf"
                FileKind.TEXT -> "txt"
                FileKind.OTHER -> "bin"
            }
        }
    }

    /**
     * A name fit to show and to store: no folders, no control or path characters, at most
     * 80 characters, never empty.
     */
    fun cleanName(raw: String?, fallback: String = "File"): String {
        val base = raw.orEmpty().substringAfterLast('/').substringAfterLast('\\')
        val clean = base.filter { it >= ' ' && it !in "\\/:*?\"<>|" }.trim().trimStart('.')
        val name = clean.ifEmpty { fallback }
        if (name.length <= 80) return name
        val ext = name.substringAfterLast('.', "")
        return if (ext.isNotEmpty() && ext.length <= 5) name.take(79 - ext.length) + "." + ext else name.take(80)
    }

    /** The shelf a file probably belongs on, from words in its name, or null. */
    fun guess(name: String): FileCategory? {
        val words = tokens(name.substringBeforeLast('.'))
        if (words.isEmpty()) return null
        return FileCategory.entries.firstOrNull { c ->
            c != FileCategory.OTHER && c.words.any { w -> if (' ' in w) name.lowercase(Locale.ROOT).contains(w) else w in words }
        }
    }

    /** "1.2 MB", "640 KB", "12 bytes". */
    fun sizeText(bytes: Long): String = when {
        bytes >= 1_000_000_000L -> String.format(Locale.ROOT, "%.1f GB", bytes / 1e9)
        bytes >= 1_000_000L -> String.format(Locale.ROOT, "%.1f MB", bytes / 1e6)
        bytes >= 1_000L -> "${bytes / 1000} KB"
        else -> "$bytes bytes"
    }

    fun dayText(ms: Long, zone: ZoneId = ZoneId.systemDefault()): String = day.format(Instant.ofEpochMilli(ms).atZone(zone))

    /** "Insurance · PDF · 1.2 MB · 23 Dec 2026". */
    fun subtitle(e: FileEntry, zone: ZoneId = ZoneId.systemDefault()): String =
        "${e.category.label} · ${e.kind.label} · ${sizeText(e.bytes)} · ${dayText(e.addedMs, zone)}"

    /**
     * True when every word of [query] is found in the file's name, its shelf (and the words
     * people use for it, "dl", "pcc"), its kind or its date. An empty query finds everything.
     */
    fun matches(e: FileEntry, query: String, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        val q = tokens(query)
        if (q.isEmpty()) return true
        val hay = buildString {
            append(e.name.lowercase(Locale.ROOT)).append(' ')
            append(e.category.label.lowercase(Locale.ROOT)).append(' ')
            e.category.words.forEach { append(it).append(' ') }
            append(e.category.group.title.lowercase(Locale.ROOT)).append(' ')
            append(e.kind.label.lowercase(Locale.ROOT)).append(' ').append(e.kind.name.lowercase(Locale.ROOT)).append(' ')
            append(dayText(e.addedMs, zone).lowercase(Locale.ROOT))
        }
        return q.all { hay.contains(it) }
    }

    /** Files matching [query] on [group] (all shelves when null), newest first. */
    fun search(all: List<FileEntry>, query: String, group: FileGroup? = null, category: FileCategory? = null, zone: ZoneId = ZoneId.systemDefault()): List<FileEntry> =
        all.asSequence()
            .filter { group == null || it.category.group == group }
            .filter { category == null || it.category == category }
            .filter { matches(it, query, zone) }
            .sortedWith(compareByDescending<FileEntry> { it.addedMs }.thenBy { it.name })
            .toList()

    fun counts(all: List<FileEntry>): Map<FileCategory, Int> = all.groupingBy { it.category }.eachCount()

    /** True for a video that may be a 360° footage file for the reality view. */
    fun canReplay(e: FileEntry): Boolean = e.kind == FileKind.VIDEO

    private fun tokens(s: String): List<String> =
        s.lowercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}°]+")).filter { it.isNotEmpty() }

    private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp")
    private val VIDEO_EXT = setOf("mp4", "mov", "3gp", "mkv", "webm", "avi", "m4v", "ts")
    private val TEXT_EXT = setOf("txt", "csv", "html", "htm", "json", "md")
}
