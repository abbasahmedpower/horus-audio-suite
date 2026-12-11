package com.horus.audiocompanion.media.iptv

import com.horus.audiocompanion.bluetooth.EarbudsImageAssetSpec
import com.horus.audiocompanion.bluetooth.EarbudsImageHttpFetcher
import com.horus.audiocompanion.bluetooth.EarbudsImageRepository
import com.horus.audiocompanion.bluetooth.EarbudsImageResolver
import com.horus.audiocompanion.bluetooth.EarbudsImageSlot
import com.horus.audiocompanion.bluetooth.PersistedImageLoadState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class StepB2IptvHttpAndEarbudImagesTest {
    private fun appMainDir(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "app/src/main")
            if (candidate.exists()) return candidate
            val nested = File(dir, "android/HorusAudioCompanion/app/src/main")
            if (nested.exists()) return nested
            dir = dir.parentFile
        }
        error("Could not locate app/src/main")
    }

    @Test
    fun networkSecurityConfig_keepsGlobalCleartextDisabled() {
        val xml = File(appMainDir(), "res/xml/network_security_config.xml").readText()
        assertTrue(xml.contains("""<base-config cleartextTrafficPermitted="false">"""))
    }

    @Test
    fun iptvCleartextConsentGate_requiresConsentOnlyForHttpAndBlocksUnsafeSchemes() {
        val httpUrl = "http://iptv.local/live/ch1.m3u8"
        val httpsUrl = "https://stream.example.com/live/ch1.m3u8"

        assertTrue(IptvPlaybackPolicy.requiresCleartextConsent(httpUrl, userConsentedCleartext = false))
        assertFalse(IptvPlaybackPolicy.isAllowedPlaybackUrl(httpUrl, userConsentedCleartext = false))

        assertFalse(IptvPlaybackPolicy.requiresCleartextConsent(httpUrl, userConsentedCleartext = true))
        assertTrue(IptvPlaybackPolicy.isAllowedPlaybackUrl(httpUrl, userConsentedCleartext = true))

        assertFalse(IptvPlaybackPolicy.requiresCleartextConsent(httpsUrl, userConsentedCleartext = false))
        assertTrue(IptvPlaybackPolicy.isAllowedPlaybackUrl(httpsUrl, userConsentedCleartext = false))

        assertFalse(IptvPlaybackPolicy.isAllowedPlaybackUrl("javascript:alert(1)", userConsentedCleartext = true))
        assertFalse(IptvPlaybackPolicy.isAllowedPlaybackUrl("file:///etc/passwd", userConsentedCleartext = true))
    }

    @Test
    fun earbudImageStore_persistsUserProvidedImageAndRejectsHashMismatch() = runBlocking {
        val tempRoot = Files.createTempDirectory("horus_stepb2_img").toFile()
        try {
            val bytes = "user-bud-webp".toByteArray()
            val saved = EarbudsImageResolver.persistUserProvidedImage(
                filesDir = tempRoot,
                modelId = "M2231E1",
                slot = EarbudsImageSlot.CASE,
                rawBytes = bytes,
            )
            assertEquals(PersistedImageLoadState.PERSISTENT_LOCAL, saved.loadState)
            assertNotNull(saved.file)
            assertTrue(saved.file!!.absolutePath.replace('\\', '/').endsWith("/earbuds/M2231E1/case.webp"))

            val badSpec = EarbudsImageAssetSpec(
                url = "https://example.com/m2231e1/right.webp",
                sha256 = "f".repeat(64),
                license = "Owner-Provided",
                sourcePage = "https://example.com/m2231e1",
                fetchedDate = "2026-12-11",
            )
            val repo = EarbudsImageRepository(
                filesDir = tempRoot,
                fetcher = object : EarbudsImageHttpFetcher {
                    override suspend fun fetchBytes(url: String, maxBytes: Int) = Result.success("tampered".toByteArray())
                },
                isWifiConnected = { true },
                delayFn = {},
            )
            val rejected = repo.resolveSlot("M2231E1", EarbudsImageSlot.RIGHT, badSpec)
            assertEquals(PersistedImageLoadState.HASH_MISMATCH_REJECTED, rejected.loadState)
            assertNull(rejected.file)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
