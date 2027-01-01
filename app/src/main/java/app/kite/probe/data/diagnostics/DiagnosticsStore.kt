package app.kite.probe.data.diagnostics

import app.kite.probe.domain.model.Problem
import app.kite.probe.domain.model.ProblemKind
import app.kite.probe.domain.model.RunState
import app.kite.probe.domain.usecase.DiagnosticsRules
import app.kite.probe.domain.usecase.Scrub
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The recorder's files, plain Java so it is tested without a device:
 *
 *   journal-000007.log     what happened, one line each, split in parts
 *   state.txt              what the app is doing now
 *   problems/000012-freeze.txt
 *
 * Every write goes straight to the system, so it survives the app dying.
 * [sync] puts it on the storage itself, so it also survives losing power.
 */
class DiagnosticsStore(
    private val dir: File,
    private val segmentBytes: Long = DiagnosticsRules.SEGMENT_BYTES,
    private val keepSegments: Int = DiagnosticsRules.KEEP_SEGMENTS,
    private val keepProblems: Int = DiagnosticsRules.KEEP_PROBLEMS,
) {
    private val problemDir = File(dir, "problems")
    private val stateFile = File(dir, "state.txt")
    private val lock = Any()
    private var out: FileOutputStream? = null
    private var segment = 0L
    private var written = 0L
    @Volatile private var dirty = false

    init {
        problemDir.mkdirs()
        segment = segments().lastOrNull()?.first ?: 1L
    }

    // ---- journal ----

    private fun segmentFile(n: Long) = File(dir, "journal-%06d.log".format(java.util.Locale.ROOT, n))

    private fun segments(): List<Pair<Long, File>> =
        dir.listFiles().orEmpty()
            .mapNotNull { f -> JOURNAL.matchEntire(f.name)?.let { it.groupValues[1].toLong() to f } }
            .sortedBy { it.first }

    fun append(line: String) {
        val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
        synchronized(lock) {
            runCatching {
                var o = out
                if (o != null && written + bytes.size > segmentBytes) {
                    o.close()
                    o = null
                    segment++
                }
                if (o == null) {
                    val f = segmentFile(segment)
                    written = f.length()
                    o = FileOutputStream(f, true)
                    out = o
                    val old = DiagnosticsRules.expired(segments().map { it.first }, keepSegments)
                    old.forEach { segmentFile(it).delete() }
                }
                o.write(bytes)
                written += bytes.size
                dirty = true
            }
        }
    }

    /** Forces what was written onto the storage. Not held under the lock: it can be slow. */
    fun sync() {
        if (!dirty) return
        dirty = false
        val fd = synchronized(lock) { out?.fd } ?: return
        runCatching { fd.sync() }
    }

    /** The last [lines] journal lines, reading only the end of the newest parts. */
    fun tail(lines: Int): List<String> {
        val result = ArrayDeque<String>()
        for ((_, file) in segments().asReversed()) {
            val part = runCatching { lastLines(file, lines - result.size) }.getOrDefault(emptyList())
            part.asReversed().forEach { result.addFirst(it) }
            if (result.size >= lines) break
        }
        return result.toList()
    }

    private fun lastLines(file: File, lines: Int): List<String> {
        if (lines <= 0) return emptyList()
        RandomAccessFile(file, "r").use { f ->
            val length = f.length()
            val from = maxOf(0L, length - lines * 240L)
            f.seek(from)
            val bytes = ByteArray((length - from).toInt())
            f.readFully(bytes)
            val all = String(bytes, Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }
            // The first piece is half a line when reading started in the middle.
            return (if (from > 0) all.drop(1) else all).takeLast(lines)
        }
    }

    // ---- state ----

    fun readState(): RunState? {
        val map = runCatching { stateFile.readLines() }.getOrNull()
            ?.mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }
            ?.toMap() ?: return null
        return RunState(
            run = map["run"]?.toLongOrNull() ?: return null,
            boot = map["boot"]?.toIntOrNull() ?: 0,
            version = map["version"]?.toLongOrNull() ?: 0,
            pid = map["pid"]?.toIntOrNull() ?: 0,
            foreground = map["foreground"] == "true",
            recording = map["recording"] == "true",
            screen = map["screen"].orEmpty(),
            view = map["view"].orEmpty(),
            steps = map["steps"].orEmpty().split(',').filter { it.isNotEmpty() }.toSet(),
            crashed = map["crashed"] == "true",
            beatMs = map["beat"]?.toLongOrNull() ?: 0,
            memory = map["memory"].orEmpty(),
            heat = map["heat"].orEmpty(),
        )
    }

    /** Replaces the state file in one step, on the storage before this returns. */
    @Synchronized
    fun writeState(s: RunState) {
        val text = buildString {
            append("run=").append(s.run).append('\n')
            append("boot=").append(s.boot).append('\n')
            append("version=").append(s.version).append('\n')
            append("pid=").append(s.pid).append('\n')
            append("foreground=").append(s.foreground).append('\n')
            append("recording=").append(s.recording).append('\n')
            append("screen=").append(s.screen).append('\n')
            append("view=").append(s.view).append('\n')
            append("steps=").append(s.steps.joinToString(",")).append('\n')
            append("crashed=").append(s.crashed).append('\n')
            append("beat=").append(s.beatMs).append('\n')
            append("memory=").append(s.memory).append('\n')
            append("heat=").append(s.heat).append('\n')
        }
        runCatching { writeSynced(stateFile, text) }
    }

    private fun writeSynced(file: File, text: String) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use {
            it.write(text.toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    // ---- problems ----

    private fun problemFiles(): List<Pair<Long, File>> =
        problemDir.listFiles().orEmpty()
            .mapNotNull { f -> PROBLEM.matchEntire(f.name)?.let { it.groupValues[1].toLong() to f } }
            .sortedBy { it.first }

    /** Writes a new problem and returns its id. */
    @Synchronized
    fun addProblem(kind: ProblemKind, atMs: Long, title: String, details: String): Long {
        val id = (problemFiles().lastOrNull()?.first ?: 0L) + 1
        saveProblem(Problem(id, kind, atMs, title, details))
        DiagnosticsRules.expired(problemFiles().map { it.first }, keepProblems)
            .forEach { old -> problemFiles().firstOrNull { it.first == old }?.second?.delete() }
        return id
    }

    private fun problemFile(id: Long, kind: ProblemKind) =
        File(problemDir, "%06d-%s.txt".format(java.util.Locale.ROOT, id, kind.name.lowercase(java.util.Locale.ROOT)))

    private fun saveProblem(p: Problem) {
        // A crash's trace can quote anything: private details are struck out before it is kept.
        val details = p.details.lineSequence().joinToString("\n") { Scrub.line(it) }
        val text = "at=${p.atMs}\ntitle=${p.title.replace('\n', ' ')}\n\n$details"
        runCatching { writeSynced(problemFile(p.id, p.kind), text) }
    }

    /** Changes a problem that was already written, for example how long a freeze lasted. */
    @Synchronized
    fun updateProblem(id: Long, title: String? = null, more: String = "") {
        val p = problem(id) ?: return
        saveProblem(p.copy(title = title ?: p.title, details = if (more.isEmpty()) p.details else p.details.trimEnd() + "\n\n" + more))
    }

    private fun problem(id: Long): Problem? = problemFiles().firstOrNull { it.first == id }?.let { read(it.first, it.second) }

    private fun read(id: Long, file: File): Problem? = runCatching {
        val text = file.readText()
        val head = text.substringBefore("\n\n").lines().associate { it.substringBefore('=') to it.substringAfter('=', "") }
        val kind = ProblemKind.valueOf(file.name.substringAfter('-').removeSuffix(".txt").uppercase(java.util.Locale.ROOT))
        Problem(id, kind, head["at"]?.toLongOrNull() ?: 0, head["title"].orEmpty(), text.substringAfter("\n\n", ""))
    }.getOrNull()

    /** Newest first. */
    fun problems(): List<Problem> = problemFiles().asReversed().mapNotNull { read(it.first, it.second) }

    // ---- all files ----

    fun exportFiles(): List<Pair<String, File>> =
        segments().map { "diagnostics/${it.second.name}" to it.second } +
            problemFiles().map { "diagnostics/problems/${it.second.name}" to it.second }

    /**
     * A zip for sharing: [summary] as summary.txt, then every problem record and journal part,
     * each line cleared of private details ([Scrub]) again: a crash's trace is written raw.
     */
    fun writeZip(out: OutputStream, summary: String) {
        ZipOutputStream(out.buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("summary.txt"))
            zip.write(summary.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
            for ((name, file) in exportFiles()) {
                zip.putNextEntry(ZipEntry(name))
                // A record may be deleted or rolled over while the zip is written: it is left empty.
                runCatching {
                    file.bufferedReader().useLines { lines ->
                        lines.forEach { zip.write((Scrub.line(it) + "\n").toByteArray(Charsets.UTF_8)) }
                    }
                }
                zip.closeEntry()
            }
        }
    }

    fun storedBytes(): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun deleteAll() {
        synchronized(lock) {
            runCatching { out?.close() }
            out = null
            segments().forEach { it.second.delete() }
            segment++
        }
        problemFiles().forEach { it.second.delete() }
    }

    private companion object {
        val JOURNAL = Regex("""journal-(\d+)\.log""")
        val PROBLEM = Regex("""(\d+)-[a-z]+\.txt""")
    }
}
