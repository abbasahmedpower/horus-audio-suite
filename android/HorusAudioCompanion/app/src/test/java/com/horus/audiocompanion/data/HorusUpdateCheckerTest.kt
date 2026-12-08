package com.horus.audiocompanion.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HorusUpdateCheckerTest {
    @Test
    fun versionComparison_respectsNumericSemVer() {
        assertTrue(HorusUpdateChecker.isNewerVersion("9.0.0", "v9.1.0"))
        assertTrue(HorusUpdateChecker.isNewerVersion("9.0.0", "9.0.1"))
        assertTrue(HorusUpdateChecker.isNewerVersion("9.0.0", "10.0.0"))
        assertFalse(HorusUpdateChecker.isNewerVersion("9.0.0", "v9.0.0"))
        assertFalse(HorusUpdateChecker.isNewerVersion("9.0.0", "9.0.0"))
        assertFalse(HorusUpdateChecker.isNewerVersion("9.0.0", "8.1.1"))
    }

    @Test
    fun parseResponse_handles404AndNetworkErrorsDistinctly() {
        val notFound = HorusUpdateChecker.parseResponse(404, null, "9.0.0")
        assertFalse(notFound.updateAvailable)
        assertTrue(notFound.statusMessage.contains("لا يوجد إصدار على GitHub بعد"))

        val badJson = HorusUpdateChecker.parseResponse(200, "not-json", "9.0.0")
        assertFalse(badJson.updateAvailable)
        assertTrue(badJson.statusMessage.contains("تعذر الفحص"))
    }
}
