package app.kite.probe.domain.repository

import app.kite.probe.domain.model.Problem
import app.kite.probe.domain.model.RunEnd
import java.io.File
import java.io.OutputStream

/**
 * The built-in recorder (docs/DIAGNOSTICS-PLAN.md). Everything stays on the
 * device until the user exports a report.
 */
interface DiagnosticsRepository {
    /** One line in the journal. Safe from any thread. */
    fun note(tag: String, message: String)

    /** The page now shown. */
    fun screen(name: String)

    /** The Home view now shown. */
    fun view(name: String)

    /** Something that could close the app has started; written to disk before this returns. */
    fun stepStarted(step: String)

    /** It ran long enough, or was left in the normal way. */
    fun stepDone(step: String)

    /** How the run before this one ended. */
    val previousEnd: RunEnd

    /** The risky steps the run before this one was in when it ended. */
    val previousSteps: Set<String>

    /** Newest first. */
    fun problems(): List<Problem>

    /** Bytes the journal and the problem records use. */
    fun storedBytes(): Long

    /** Journal and problem files, for the report: path inside the zip to file. */
    fun exportFiles(): List<Pair<String, File>>

    /** The newest [lines] journal lines, oldest first. */
    fun journal(lines: Int): List<String>

    /** The app's version and the device, in one line. */
    fun about(): String

    /** A zip of [summary], the problem records and the journal, private details struck out. */
    fun writeReport(out: OutputStream, summary: String)

    /** Removes the problem records and the earlier journal. */
    fun deleteAll()
}
