package app.kite.probe

/**
 * Version and commit as shown on screen and written into the report.
 * Pure Kotlin, no Android imports, so it is unit tested on the JVM.
 */
object BuildInfo {

    /** Placeholder when the build has no commit (a local build outside CI). */
    const val NO_COMMIT = "dev"

    /** First 7 characters of a git commit hash, or [NO_COMMIT] if [sha] is not a hash. */
    fun shortCommit(sha: String?): String {
        val s = sha?.trim().orEmpty()
        if (s.length < 7 || !s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return NO_COMMIT
        return s.substring(0, 7).lowercase()
    }

    /** One line for the Start screen, for example "Version 0.1.0 · commit abc1234". */
    fun label(versionName: String, sha: String?): String =
        "Version $versionName · commit ${shortCommit(sha)}"
}
