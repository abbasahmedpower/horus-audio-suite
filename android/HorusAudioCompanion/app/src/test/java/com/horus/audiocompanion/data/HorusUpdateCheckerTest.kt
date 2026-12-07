package com.horus.audiocompanion.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HorusUpdateCheckerTest {
    @Test
    fun versionComparison_respectsNumericSemVer() {
        assertTrue(HorusUpdateChecker.isNewerVersion("8.1.1", "v8.2.0"))
        assertTrue(HorusUpdateChecker.isNewerVersion("8.1.1", "8.1.2"))
        assertTrue(HorusUpdateChecker.isNewerVersion("8.1.1", "9.0.0"))
        assertFalse(HorusUpdateChecker.isNewerVersion("8.1.1", "v8.1.1"))
        assertFalse(HorusUpdateChecker.isNewerVersion("8.1.1", "8.1.1"))
        assertFalse(HorusUpdateChecker.isNewerVersion("8.1.1", "8.0.9"))
    }

    @Test
    fun parseResponse_handles404AndNetworkErrorsDistinctly() {
        val notFound = HorusUpdateChecker.parseResponse(404, null, "8.1.1")
        assertFalse(notFound.updateAvailable)
        assertTrue(notFound.statusMessage.contains("لا يوجد إصدار على GitHub بعد"))

        val badJson = HorusUpdateChecker.parseResponse(200, "not-json", "8.1.1")
        assertFalse(badJson.updateAvailable)
        assertTrue(badJson.statusMessage.contains("تعذر الفحص"))
    }
}
