package com.horus.audiocompanion.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HorusUpdateCheckerTest {
    @Test
    fun versionComparison_respectsNumericSemVer() {
        assertTrue(HorusUpdateChecker.isNewerVersion("8.1.0", "v8.2.0"))
        assertTrue(HorusUpdateChecker.isNewerVersion("8.1.0", "8.1.1"))
        assertTrue(HorusUpdateChecker.isNewerVersion("8.1.0", "9.0.0"))
        assertFalse(HorusUpdateChecker.isNewerVersion("8.1.0", "v8.1.0"))
        assertFalse(HorusUpdateChecker.isNewerVersion("8.1.0", "8.1.0"))
        assertFalse(HorusUpdateChecker.isNewerVersion("8.1.0", "8.0.9"))
    }
}
