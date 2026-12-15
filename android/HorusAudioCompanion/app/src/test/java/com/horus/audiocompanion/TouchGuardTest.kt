package com.horus.audiocompanion

import android.view.KeyEvent
import com.horus.audiocompanion.touch.TouchGuardDecision
import com.horus.audiocompanion.touch.TouchGuardFilter
import org.junit.Assert.assertEquals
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
        // 300ms later -> within 700ms window -> debounced
        assertEquals(
            TouchGuardDecision.BLOCKED_DEBOUNCE,
            filter.evaluateKeyEvent(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN, 1300L),
        )
        // 800ms after first -> allowed
        assertEquals(
            TouchGuardDecision.ALLOWED,
            filter.evaluateKeyEvent(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.ACTION_DOWN, 1800L),
        )
    }
}
