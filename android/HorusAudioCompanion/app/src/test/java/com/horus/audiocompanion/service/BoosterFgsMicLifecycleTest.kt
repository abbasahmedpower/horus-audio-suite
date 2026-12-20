package com.horus.audiocompanion.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Targeted H2 regression tests for Android 14-16 Foreground Service microphone eligibility,
 * START_STICKY null-intent safety, permission denial/revocation recovery, and exception fallback.
 */
class BoosterFgsMicLifecycleTest {
    @Test
    fun notificationDeduper_rejectsUnchangedState() {
        assertTrue(HorusNotificationStateDeduper.shouldPost(null, "state"))
        assertFalse(HorusNotificationStateDeduper.shouldPost("state", "state"))
        assertTrue(HorusNotificationStateDeduper.shouldPost("state", "changed"))
    }


    private val api36 = 36
    private val mediaPlayback = BoosterFgsMicLifecyclePolicy.FGS_TYPE_MEDIA_PLAYBACK
    private val mediaPlusMic = mediaPlayback or BoosterFgsMicLifecyclePolicy.FGS_TYPE_MICROPHONE

    @Test
    fun stickyNullIntentRestart_neverRequestsMicrophoneFgsEvenWhenPreviouslyActive() {
        val attemptedTypes = mutableListOf<Int>()
        val result = BoosterFgsMicLifecyclePolicy.promoteWithFallback(
            sdkInt = api36,
            includeMic = true,
            hasMicPermission = true,
            isStickyNullIntent = true,
            processImportance = BoosterFgsMicLifecyclePolicy.IMPORTANCE_FOREGROUND_VALUE,
            alreadyHoldingMicFgs = true,
            startForegroundWithType = { attemptedTypes += it },
            onFallbackNotify = {},
        )

        assertTrue(result.foregroundStarted)
        assertFalse("START_STICKY null intent must never acquire MICROPHONE FGS", result.micFgsAcquired)
        assertEquals(listOf(mediaPlayback), attemptedTypes)
        assertNotNull(result.failureReason)
    }

    @Test
    fun missingOrRevokedMicPermission_refusesMicFgsAndRecoversWhenGranted() {
        val deniedTypes = mutableListOf<Int>()
        val denied = BoosterFgsMicLifecyclePolicy.promoteWithFallback(
            sdkInt = api36,
            includeMic = true,
            hasMicPermission = false,
            isStickyNullIntent = false,
            processImportance = BoosterFgsMicLifecyclePolicy.IMPORTANCE_FOREGROUND_VALUE,
            alreadyHoldingMicFgs = true,
            startForegroundWithType = { deniedTypes += it },
            onFallbackNotify = {},
        )
        assertTrue(denied.foregroundStarted)
        assertFalse(denied.micFgsAcquired)
        assertEquals(listOf(mediaPlayback), deniedTypes)
        assertTrue(denied.failureReason.orEmpty().contains("permission", ignoreCase = true))

        val grantedTypes = mutableListOf<Int>()
        val recovered = BoosterFgsMicLifecyclePolicy.promoteWithFallback(
            sdkInt = api36,
            includeMic = true,
            hasMicPermission = true,
            isStickyNullIntent = false,
            processImportance = BoosterFgsMicLifecyclePolicy.IMPORTANCE_FOREGROUND_VALUE,
            alreadyHoldingMicFgs = false,
            startForegroundWithType = { grantedTypes += it },
            onFallbackNotify = {},
        )
        assertTrue(recovered.foregroundStarted)
        assertTrue(recovered.micFgsAcquired)
        assertNull(recovered.failureReason)
        assertEquals(listOf(mediaPlusMic), grantedTypes)
    }

    @Test
    fun backgroundImportance_blocksNewMicFgsIncludingBackgroundFgs125_butAllowsVisible200() {
        // IMPORTANCE_FOREGROUND_SERVICE (125) and IMPORTANCE_CACHED (400) are NOT eligible for a new mic FGS on API 34+
        for (bgImportance in listOf(125, 300, 400, 1000)) {
            assertFalse(
                "Importance $bgImportance must not be eligible for new mic FGS",
                BoosterFgsMicLifecyclePolicy.isEligibleForNewMicFgs(bgImportance),
            )
            val attempted = mutableListOf<Int>()
            val res = BoosterFgsMicLifecyclePolicy.promoteWithFallback(
                sdkInt = api36,
                includeMic = true,
                hasMicPermission = true,
                isStickyNullIntent = false,
                processImportance = bgImportance,
                alreadyHoldingMicFgs = false,
                startForegroundWithType = { attempted += it },
                onFallbackNotify = {},
            )
            assertTrue(res.foregroundStarted)
            assertFalse(res.micFgsAcquired)
            assertEquals(listOf(mediaPlayback), attempted)
        }

        // Visible UI (200) IS eligible for new mic FGS
        assertTrue(BoosterFgsMicLifecyclePolicy.isEligibleForNewMicFgs(200))
        val visibleAttempted = mutableListOf<Int>()
        val visibleRes = BoosterFgsMicLifecyclePolicy.promoteWithFallback(
            sdkInt = api36,
            includeMic = true,
            hasMicPermission = true,
            isStickyNullIntent = false,
            processImportance = 200,
            alreadyHoldingMicFgs = false,
            startForegroundWithType = { visibleAttempted += it },
            onFallbackNotify = {},
        )
        assertTrue(visibleRes.foregroundStarted)
        assertTrue(visibleRes.micFgsAcquired)
        assertEquals(listOf(mediaPlusMic), visibleAttempted)
    }

    @Test
    fun securityExceptionOnMicFgs_fallsBackCleanlyToMediaPlayback() {
        val calls = mutableListOf<Int>()
        var fallbackNotifyCount = 0
        val res = BoosterFgsMicLifecyclePolicy.promoteWithFallback(
            sdkInt = api36,
            includeMic = true,
            hasMicPermission = true,
            isStickyNullIntent = false,
            processImportance = BoosterFgsMicLifecyclePolicy.IMPORTANCE_FOREGROUND_VALUE,
            alreadyHoldingMicFgs = false,
            startForegroundWithType = { fgsType ->
                calls += fgsType
                if (fgsType == mediaPlusMic) {
                    throw SecurityException("Starting FGS with type microphone requires eligible state")
                }
            },
            onFallbackNotify = { fallbackNotifyCount++ },
        )

        assertEquals(listOf(mediaPlusMic, mediaPlayback), calls)
        assertTrue(res.foregroundStarted)
        assertFalse(res.micFgsAcquired)
        assertEquals(0, fallbackNotifyCount)
        assertTrue(res.failureReason.orEmpty().contains("SecurityException"))
    }

    @Test
    fun startNotAllowedExceptionOnBothPrimaryAndFallback_degradesToNotifyWithoutCrashing() {
        val calls = mutableListOf<Int>()
        var fallbackNotifyCount = 0
        val res = BoosterFgsMicLifecyclePolicy.promoteWithFallback(
            sdkInt = api36,
            includeMic = true,
            hasMicPermission = true,
            isStickyNullIntent = false,
            processImportance = BoosterFgsMicLifecyclePolicy.IMPORTANCE_FOREGROUND_VALUE,
            alreadyHoldingMicFgs = false,
            startForegroundWithType = { fgsType ->
                calls += fgsType
                // ForegroundServiceStartNotAllowedException extends ServiceStartNotAllowedException -> IllegalStateException
                throw IllegalStateException("ForegroundServiceStartNotAllowedException simulated")
            },
            onFallbackNotify = { fallbackNotifyCount++ },
        )

        assertEquals(listOf(mediaPlusMic, mediaPlayback), calls)
        assertFalse(res.foregroundStarted)
        assertFalse(res.micFgsAcquired)
        assertEquals(1, fallbackNotifyCount)
        assertNotNull(res.failureReason)
    }

    @Test
    fun alreadyHoldingMicFgs_allowsNotificationRefreshInBackgroundWhilePermissionRemainsGranted() {
        val calls = mutableListOf<Int>()
        val res = BoosterFgsMicLifecyclePolicy.promoteWithFallback(
            sdkInt = api36,
            includeMic = true,
            hasMicPermission = true,
            isStickyNullIntent = false,
            processImportance = 125, // IMPORTANCE_FOREGROUND_SERVICE
            alreadyHoldingMicFgs = true,
            startForegroundWithType = { calls += it },
            onFallbackNotify = {},
        )

        assertTrue(res.foregroundStarted)
        assertTrue(res.micFgsAcquired)
        assertEquals(listOf(mediaPlusMic), calls)
        assertNull(res.failureReason)
    }
}
