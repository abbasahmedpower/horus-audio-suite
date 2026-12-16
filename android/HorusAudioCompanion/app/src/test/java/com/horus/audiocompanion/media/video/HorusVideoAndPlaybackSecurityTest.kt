package com.horus.audiocompanion.media.video

import android.os.Process
import com.horus.audiocompanion.ExternalAudioIntentResolver
import com.horus.audiocompanion.ExternalAudioUriResolution
import com.horus.audiocompanion.media.iptv.FailoverAction
import com.horus.audiocompanion.media.iptv.IptvNetworkHelper
import com.horus.audiocompanion.media.iptv.StreamFailoverCoordinator
import com.horus.audiocompanion.service.HorusMediaSessionAccessPolicy
import com.horus.audiocompanion.service.MediaControllerTrustTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 6.1 Section 1.3 Security & Acceptance Regression Suite for Video Player,
 * IPTV Drawer/Failover, External Intents, and Exported MediaSessionService Access Control.
 */
class HorusVideoAndPlaybackSecurityTest {

    @Test
    fun mediaSessionAccessPolicy_rejectsArbitraryThirdPartyUidsAndRestrictsSystemToTransport() {
        val ownAppUid = 10250
        val thirdPartyUid = 10499

        // Own app UI gets full session & media-item control
        assertEquals(
            MediaControllerTrustTier.OWN_APP_OR_NOTIFICATION,
            HorusMediaSessionAccessPolicy.classifyController(
                controllerUid = ownAppUid,
                appUid = ownAppUid,
                isMediaNotificationController = false,
                isPlatformTrusted = false,
                isAutomotiveOrCompanion = false,
            ),
        )

        // Media3 internal notification controller gets full session control
        assertEquals(
            MediaControllerTrustTier.OWN_APP_OR_NOTIFICATION,
            HorusMediaSessionAccessPolicy.classifyController(
                controllerUid = Process.SYSTEM_UID,
                appUid = ownAppUid,
                isMediaNotificationController = true,
                isPlatformTrusted = true,
                isAutomotiveOrCompanion = false,
            ),
        )

        // SystemUI / Bluetooth AVRCP / NotificationListener gets transport-only (no URI injection)
        assertEquals(
            MediaControllerTrustTier.SYSTEM_TRANSPORT_ONLY,
            HorusMediaSessionAccessPolicy.classifyController(
                controllerUid = Process.SYSTEM_UID,
                appUid = ownAppUid,
                isMediaNotificationController = false,
                isPlatformTrusted = false,
                isAutomotiveOrCompanion = false,
            ),
        )
        assertEquals(
            MediaControllerTrustTier.SYSTEM_TRANSPORT_ONLY,
            HorusMediaSessionAccessPolicy.classifyController(
                controllerUid = thirdPartyUid,
                appUid = ownAppUid,
                isMediaNotificationController = false,
                isPlatformTrusted = true,
                isAutomotiveOrCompanion = false,
            ),
        )

        // Untrusted third-party UID is rejected outright
        assertEquals(
            MediaControllerTrustTier.REJECTED,
            HorusMediaSessionAccessPolicy.classifyController(
                controllerUid = thirdPartyUid,
                appUid = ownAppUid,
                isMediaNotificationController = false,
                isPlatformTrusted = false,
                isAutomotiveOrCompanion = false,
            ),
        )
    }

    @Test
    fun videoUriValidator_allowsSafeContentPublicFileAndHttpStreams_blocksTraversalAndPrivateDirs() {
        assertTrue(HorusVideoUriValidator.isSafePlaybackUri("content://media/external/video/media/1024"))
        assertTrue(HorusVideoUriValidator.isSafePlaybackUri("file:///storage/emulated/0/Movies/sample.mp4"))
        assertTrue(HorusVideoUriValidator.isSafePlaybackUri("https://cdn.example.com/live/master.m3u8"))
        assertTrue(HorusVideoUriValidator.isSafeNetworkStreamUrl("https://cdn.example.com/live/master.m3u8"))

        // Network-only validator must reject content:// and file:// in IPTV channel rows & failover
        assertFalse(HorusVideoUriValidator.isSafeNetworkStreamUrl("content://media/external/video/media/1024"))
        assertFalse(HorusVideoUriValidator.isSafeNetworkStreamUrl("file:///storage/emulated/0/Movies/sample.mp4"))

        // Private app storage, procfs, path traversal, and dangerous schemes must be blocked everywhere
        assertFalse(HorusVideoUriValidator.isSafePlaybackUri("file:///data/data/com.horus.audiocompanion/shared_prefs/iptv.xml"))
        assertFalse(HorusVideoUriValidator.isSafePlaybackUri("file:///data/user/0/com.horus.audiocompanion/databases/iptv.db"))
        assertFalse(HorusVideoUriValidator.isSafePlaybackUri("file:///proc/self/cmdline"))
        assertFalse(HorusVideoUriValidator.isSafePlaybackUri("file:///storage/emulated/0/Movies/../../data/data/secret"))
        assertFalse(HorusVideoUriValidator.isSafePlaybackUri("file:///sdcard/%2e%2e/secret"))
        assertFalse(HorusVideoUriValidator.isSafePlaybackUri("javascript:alert(1)"))
        assertFalse(HorusVideoUriValidator.isSafePlaybackUri("intent://evil#Intent;end"))
        assertFalse(HorusVideoUriValidator.isSafePlaybackUri("http://"))
        assertFalse(HorusVideoUriValidator.isSafePlaybackUri("https://.."))
        assertFalse(HorusVideoUriValidator.isSafePlaybackUri("https://cdn.example.com/live\r\nInjected: 1"))

        // External ACTION_VIEW content URI relies on per-URI grant without broad storage permission
        val contentRes = ExternalAudioIntentResolver.resolve(
            action = "android.intent.action.VIEW",
            uriString = "content://com.android.providers.media.documents/document/audio%3A99",
            mimeType = "audio/flac",
        )
        assertTrue(contentRes is ExternalAudioUriResolution.Allowed)
        assertFalse((contentRes as ExternalAudioUriResolution.Allowed).requiresStoragePermission)
    }

    @Test
    fun iptvFailoverAndRedirectHandling_blocksUnsafeBackupsAndProtocolDowngrades() {
        val failover = StreamFailoverCoordinator(
            primaryUrl = "https://primary.example.com/live/stream.m3u8",
            backupUrls = listOf(
                "file:///data/data/com.horus.audiocompanion/files/secret",
                "javascript:evil()",
                "https://backup.example.com/live/stream.m3u8",
            ),
            maxAttemptsPerUrl = 1,
        )
        assertEquals(
            listOf(
                "https://primary.example.com/live/stream.m3u8",
                "https://backup.example.com/live/stream.m3u8",
            ),
            failover.candidates,
        )
        assertTrue(failover.onStreamError("ERR_IO") is FailoverAction.RetryCurrent)
        val switched = failover.onStreamError("ERR_IO")
        assertTrue(switched is FailoverAction.SwitchToBackup)
        assertEquals(
            "https://backup.example.com/live/stream.m3u8",
            (switched as FailoverAction.SwitchToBackup).backupUrl,
        )

        // S1 redirect downgrade invariant
        assertEquals(
            "https://cdn.example.com/v2/stream.m3u8",
            IptvNetworkHelper.resolveSafeRedirect("https://cdn.example.com/v1/stream.m3u8", "/v2/stream.m3u8"),
        )
        assertNull(IptvNetworkHelper.resolveSafeRedirect("https://cdn.example.com/v1/stream.m3u8", "http://cdn.example.com/v2/stream.m3u8"))
        assertNull(IptvNetworkHelper.resolveSafeRedirect("https://cdn.example.com/v1/stream.m3u8", "file:///etc/hosts"))
    }

    @Test
    fun sanitizePlayerErrorNotice_redactsXtreamPathsQuerySecretsUserinfoBearerAndMacs() {
        val rawExoError =
            "Unable to connect to https://vipUser:superSecret99@iptv.example.com/live/xtreamUser/xtreamPass123/402.ts?token=tok_abc987&password=p99 (Authorization: Bearer eyJhbGciOiJIUzI1NiJ9, BT AA:BB:CC:DD:EE:FF)"
        val safe = HorusVideoUriValidator.sanitizePlayerErrorNotice("ERROR_CODE_IO_NETWORK_CONNECTION_FAILED", rawExoError)

        assertFalse(safe.contains("vipUser"))
        assertFalse(safe.contains("superSecret99"))
        assertFalse(safe.contains("xtreamUser"))
        assertFalse(safe.contains("xtreamPass123"))
        assertFalse(safe.contains("tok_abc987"))
        assertFalse(safe.contains("p99"))
        assertFalse(safe.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(safe.contains("AA:BB:CC:DD:EE:FF"))
        assertTrue(safe.contains("[REDACTED]"))
        assertTrue(safe.contains("XX:XX:XX:XX:EE:FF"))
    }
}
