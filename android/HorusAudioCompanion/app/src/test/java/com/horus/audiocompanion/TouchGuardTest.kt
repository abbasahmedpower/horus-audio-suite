package com.horus.audiocompanion

import android.view.KeyEvent
import com.horus.audiocompanion.touch.HostPlaybackLifecycle
import com.horus.audiocompanion.touch.TouchGuardDecision
import com.horus.audiocompanion.touch.TouchGuardFilter
import com.horus.audiocompanion.touch.TouchGuardSupportScope
import com.horus.earbudscore.Capability
import com.horus.earbudscore.Reading
import com.horus.earbudscore.TelemetrySource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchGuardTest {
    @Test
    fun volumeKeysAreNeverBlockedEvenWhenLocked() {
        val filter = TouchGuardFilter()
        filter.configure(lockMediaButtons = true, debounceWindowMs = 1000L)
        assertEquals(
            TouchGuardDecision.IGNORED_VOLUME_OR_NON_MEDIA,
            filter.evaluateKeyEvent(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.ACTION_DOWN, 1000L),
        )
        assertEquals(
            TouchGuardDecision.IGNORED_VOLUME_OR_NON_MEDIA,
            filter.evaluateKeyEvent(KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.ACTION_DOWN, 1050L),
        )
    }

    @Test
    fun lockMediaButtonsBlocksMediaKeyWhenEnabled() {
        val filter = TouchGuardFilter()
        filter.configure(lockMediaButtons = true, debounceWindowMs = 800L)
        assertEquals(
            TouchGuardDecision.BLOCKED_LOCKED,
            filter.evaluateKeyEvent(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.ACTION_DOWN, 1000L),
        )
    }

    @Test
    fun debounceWindowDropsRapidDoubleTapAndAllowsSpacedTap() {
        val filter = TouchGuardFilter()
        filter.configure(lockMediaButtons = false, debounceWindowMs = 700L)

        assertEquals(
            TouchGuardDecision.ALLOWED,
            filter.evaluateKeyEvent(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN, 1000L),
        )
        // 300ms later -> within 700ms window -> debounced (both DOWN and paired UP)
        assertEquals(
            TouchGuardDecision.BLOCKED_DEBOUNCE,
            filter.evaluateKeyEvent(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN, 1300L),
        )
        assertEquals(
            TouchGuardDecision.BLOCKED_DEBOUNCE,
            filter.evaluateKeyEvent(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_UP, 1340L),
        )
        // 800ms after first -> allowed
        assertEquals(
            TouchGuardDecision.ALLOWED,
            filter.evaluateKeyEvent(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN, 1800L),
        )
    }

    @Test
    fun deviceCapabilityAssessment_defaultsSafelyToAvrcpOnlyWhenCapabilityUnknownOrUnsupported() {
        val unknownAssessment = TouchGuardFilter.assessDeviceSupport(
            listOf(Capability(id = "touch_lock", state = Reading.Unknown("Not exposed by Redmi Buds 4 Lite"))),
        )
        assertEquals(TouchGuardSupportScope.AVRCP_MEDIA_KEYS_ONLY_SAFE_DEFAULT, unknownAssessment.scope)
        assertNull(unknownAssessment.verifiedCapabilityId)
        assertTrue(unknownAssessment.honestNotice.contains("cannot be intercepted"))

        val unsupportedAssessment = TouchGuardFilter.assessDeviceSupport(
            listOf(Capability(id = "touch_lock", state = Reading.Verified(false, TelemetrySource.DRIVER_PACK))),
        )
        assertEquals(TouchGuardSupportScope.AVRCP_MEDIA_KEYS_ONLY_SAFE_DEFAULT, unsupportedAssessment.scope)

        val emptyAssessment = TouchGuardFilter.assessDeviceSupport(emptyList())
        assertEquals(TouchGuardSupportScope.AVRCP_MEDIA_KEYS_ONLY_SAFE_DEFAULT, emptyAssessment.scope)

        val verifiedAssessment = TouchGuardFilter.assessDeviceSupport(
            listOf(Capability(id = "touch_lock", state = Reading.Verified(true, TelemetrySource.DRIVER_PACK))),
        )
        assertEquals(TouchGuardSupportScope.VERIFIED_DEVICE_CAPABILITY_AND_AVRCP, verifiedAssessment.scope)
        assertEquals("touch_lock", verifiedAssessment.verifiedCapabilityId)
    }

    @Test
    fun touchGuardRemainsActiveAcrossPauseStopNoPlayerScreenOffAndBtReconnect() {
        val filter = TouchGuardFilter()
        filter.configure(lockMediaButtons = true, debounceWindowMs = 800L, guardEnabled = true)

        for (phase in HostPlaybackLifecycle.entries) {
            filter.onHostLifecycleChanged(playbackLifecycle = phase, screenOn = false, bluetoothConnected = false)
            assertEquals(
                "Expected BLOCKED_LOCKED during $phase with screen off & BT disconnected",
                TouchGuardDecision.BLOCKED_LOCKED,
                filter.evaluateKeyEvent(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.ACTION_DOWN, 1000L),
            )
            // Volume keys must always pass through untouched
            assertEquals(
                TouchGuardDecision.IGNORED_VOLUME_OR_NON_MEDIA,
                filter.evaluateKeyEvent(KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.ACTION_DOWN, 1020L),
            )
        }

        // Reconnect BT & turn screen on -> still active
        filter.onHostLifecycleChanged(playbackLifecycle = HostPlaybackLifecycle.NO_PLAYER, screenOn = true, bluetoothConnected = true)
        assertTrue(filter.isGuardEffective())
        assertEquals(
            TouchGuardDecision.BLOCKED_LOCKED,
            filter.evaluateKeyEvent(KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.ACTION_DOWN, 2000L),
        )
    }
}
