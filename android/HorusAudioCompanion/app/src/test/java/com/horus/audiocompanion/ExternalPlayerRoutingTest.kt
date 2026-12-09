package com.horus.audiocompanion

import com.horus.audiocompanion.ui.HorusSection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalPlayerRoutingTest {

    @Test
    fun contentUriPlayback_allowedWithoutReadExternalStoragePermission() {
        val res = ExternalAudioIntentResolver.resolve(
            action = "android.intent.action.VIEW",
            uriString = "content://com.android.providers.downloads.documents/document/42",
            mimeType = "audio/mpeg",
        )
        assertTrue(res is ExternalAudioUriResolution.Allowed)
        val allowed = res as ExternalAudioUriResolution.Allowed
        assertEquals("content", allowed.scheme)
        assertFalse(
            "content:// URI playback MUST NOT require READ_EXTERNAL_STORAGE permission",
            allowed.requiresStoragePermission,
        )
        assertEquals("42", allowed.displayFallbackTitle)
    }

    @Test
    fun fileUriAllowed_andUnsafeSchemesOrNonAudioMimeRejected() {
        val fileOk = ExternalAudioIntentResolver.resolve(
            action = "android.intent.action.VIEW",
            uriString = "file:///storage/emulated/0/Music/song.flac",
            mimeType = "audio/flac",
        )
        assertTrue(fileOk is ExternalAudioUriResolution.Allowed)
        assertEquals("song.flac", (fileOk as ExternalAudioUriResolution.Allowed).displayFallbackTitle)

        val jsRejected = ExternalAudioIntentResolver.resolve(
            action = "android.intent.action.VIEW",
            uriString = "javascript:alert(1)",
            mimeType = "audio/mpeg",
        )
        assertTrue(jsRejected is ExternalAudioUriResolution.Rejected)

        val httpRejected = ExternalAudioIntentResolver.resolve(
            action = "android.intent.action.VIEW",
            uriString = "http://evil.example.com/a.mp3",
            mimeType = "audio/mpeg",
        )
        assertTrue(httpRejected is ExternalAudioUriResolution.Rejected)

        val videoRejected = ExternalAudioIntentResolver.resolve(
            action = "android.intent.action.VIEW",
            uriString = "content://media/external/video/9",
            mimeType = "video/mp4",
        )
        assertTrue(videoRejected is ExternalAudioUriResolution.Rejected)
    }

    @Test
    fun quickPanelGearExtraTargetTab_routesDirectlyToSettingsNotHome() {
        val settingsDecision = HorusNavigationIntentRouter.resolve(
            skipQuickBoostExtra = true,
            targetTab = "settings",
        )
        assertTrue(settingsDecision.skipQuickBoost)
        assertTrue("QuickPanel gear must open Settings, not Home", settingsDecision.openSettings)
        assertNull(settingsDecision.targetSection)

        val musicDecision = HorusNavigationIntentRouter.resolve(
            skipQuickBoostExtra = false,
            targetTab = "music",
        )
        assertTrue(musicDecision.skipQuickBoost)
        assertFalse(musicDecision.openSettings)
        assertEquals(HorusSection.MUSIC, musicDecision.targetSection)

        val defaultDecision = HorusNavigationIntentRouter.resolve(
            skipQuickBoostExtra = true,
            targetTab = null,
        )
        assertTrue(defaultDecision.skipQuickBoost)
        assertFalse(defaultDecision.openSettings)
        assertNull(defaultDecision.targetSection)
    }

    @Test
    fun dragToDismissThreshold_behavesDeterministically() {
        assertFalse(ExternalAudioIntentResolver.shouldDismissSheet(dragOffsetPx = 50f, dismissThresholdPx = 120f))
        assertTrue(ExternalAudioIntentResolver.shouldDismissSheet(dragOffsetPx = 120f, dismissThresholdPx = 120f))
        assertTrue(ExternalAudioIntentResolver.shouldDismissSheet(dragOffsetPx = 220f, dismissThresholdPx = 120f))
        assertFalse(ExternalAudioIntentResolver.shouldDismissSheet(dragOffsetPx = Float.NaN, dismissThresholdPx = 120f))
    }
}
