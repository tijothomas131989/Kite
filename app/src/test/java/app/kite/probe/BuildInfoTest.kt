package app.kite.probe

import org.junit.Assert.assertEquals
import org.junit.Test

class BuildInfoTest {

    @Test
    fun shortensFullHash() {
        assertEquals("1bf3a1c", BuildInfo.shortCommit("1bf3a1c9e8d7c6b5a4f3e2d1c0b9a8f7e6d5c4b3"))
    }

    @Test
    fun lowercasesAndTrims() {
        assertEquals("abcdef1", BuildInfo.shortCommit("  ABCDEF1234  "))
    }

    @Test
    fun missingOrInvalidGivesPlaceholder() {
        assertEquals(BuildInfo.NO_COMMIT, BuildInfo.shortCommit(null))
        assertEquals(BuildInfo.NO_COMMIT, BuildInfo.shortCommit(""))
        assertEquals(BuildInfo.NO_COMMIT, BuildInfo.shortCommit("abc12"))
        assertEquals(BuildInfo.NO_COMMIT, BuildInfo.shortCommit("not-a-commit"))
    }

    @Test
    fun labelReadsWell() {
        assertEquals("Version 0.1.0 · commit 1bf3a1c", BuildInfo.label("0.1.0", "1bf3a1c9e8d7"))
        assertEquals("Version 0.1.0 · commit dev", BuildInfo.label("0.1.0", null))
    }
}
