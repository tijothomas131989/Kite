package app.kite.probe.core

import app.kite.probe.report.Status

/**
 * Collects the outcome of each reading in a section, so the section gets an
 * honest status and plain-words notes. A reading that throws or returns null
 * never stops the rest. Pure Kotlin.
 */
class Findings {
    private val lines = ArrayList<String>()
    private var attempts = 0
    private var misses = 0

    /** Runs [block]. A null result or an exception is recorded as a miss with a reason. */
    fun <T> read(label: String, block: () -> T?): T? {
        attempts++
        val value = try {
            block()
        } catch (e: Exception) {
            miss(label, "failed (${describe(e)})")
            return null
        } catch (e: LinkageError) {
            miss(label, "failed (${describe(e)})")
            return null
        }
        if (value == null) miss(label, "not provided by this device")
        return value
    }

    /** Records a reading that could not be tried, for example because the Android version is too old. */
    fun skipped(label: String, reason: String) {
        attempts++
        miss(label, reason)
    }

    /** Adds a plain note that is not a miss, for example where a value came from. */
    fun remark(text: String) {
        lines += text
    }

    val status: Status
        get() = when {
            attempts == 0 -> Status.NOT_RUN
            misses == 0 -> Status.OK
            misses >= attempts -> Status.FAILED
            else -> Status.PARTIAL
        }

    /** One note per line. */
    val notes: String
        get() = lines.joinToString("\n")

    private fun miss(label: String, reason: String) {
        misses++
        lines += "$label: $reason"
    }

    private fun describe(e: Throwable): String {
        val msg = e.message?.takeIf { it.isNotBlank() }
        return if (msg == null) e.javaClass.simpleName else "${e.javaClass.simpleName}: $msg"
    }
}
