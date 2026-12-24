package com.horus.audiocompanion.audio.boost

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * R12-Fix1 Deterministic Unit & Regression Tests:
 * 1. Primary DynamicsProcessing mode: zero LoudnessEnhancer double-stacking, protective limiter constants, AIDL-safe band counts.
 * 2. OEM fallback mode (Vivo/OnePlus): single LoudnessEnhancer with smooth anti-clipping curve when DP is unavailable.
 * 3. Rapid 50-tick slider drag coalescing converges cleanly on the exact final target without effect churn.
 * 4. Control-loss callback triggers bounded reclaim when boost is active and stays idle when boost is OFF.
 */
class R12VolumeBoosterRestorationTest {

    @Test
    fun primaryDynamicsProcessingMode_neverStacksLoudnessEnhancer_andEnforcesSafeLimiterConstants() {
        val params = HorusExternalDspParams(
            boostEnabled = true,
            targetGainDb = 16.0f,
            preampDb = 0.0f,
            bassStrength = 400,
        )
        val stage = HorusMultiStageDspMapper.computeStageGains(
            params = params,
            hasDp = true,
            hasLe = true,
            hasEq = true,
            hasBass = true,
        )
        assertTrue(stage.dpEnabled)
        assertFalse("LoudnessEnhancer must stay disabled when DynamicsProcessing is active", stage.leEnabled)
        assertEquals(0, stage.loudnessEnhancerMb)
        assertFalse("Separate Equalizer must not stack alongside DynamicsProcessing", stage.eqEnabled)
        assertFalse("Separate BassBoost must not stack alongside DynamicsProcessing", stage.bassEnabled)
        assertEquals(16.0f, stage.dpInputGainDb, 1e-4f)

        // Verify AIDL-safe band counts & protective brickwall limiter constants
        assertTrue(HorusMultiStageDspMapper.DP_EQ_BAND_COUNT <= 10)
        assertTrue(HorusMultiStageDspMapper.DP_MBC_BAND_COUNT <= 5)
        assertEquals(0.0f, HorusMultiStageDspMapper.MBC_BOOST_POST_GAIN_DB, 1e-4f)
        assertEquals(0.0f, HorusMultiStageDspMapper.LIMITER_POST_GAIN_DB, 1e-4f)
        assertTrue(HorusMultiStageDspMapper.LIMITER_THRESHOLD_DB <= -0.5f)
        assertTrue(HorusMultiStageDspMapper.LIMITER_RATIO >= 20.0f)
    }

    @Test
    fun oemFallbackMode_usesSingleLoudnessEnhancerWithAntiClippingCurveWhenDpUnavailable() {
        val lowBoost = HorusMultiStageDspMapper.computeStageGains(
            params = HorusExternalDspParams(boostEnabled = true, targetGainDb = 8.0f),
            hasDp = false,
            hasLe = true,
            hasEq = false,
            hasBass = false,
        )
        assertFalse(lowBoost.dpEnabled)
        assertTrue(lowBoost.leEnabled)
        assertEquals(800, lowBoost.loudnessEnhancerMb)

        val highBoost = HorusMultiStageDspMapper.computeStageGains(
            params = HorusExternalDspParams(boostEnabled = true, targetGainDb = 40.0f),
            hasDp = false,
            hasLe = true,
            hasEq = false,
            hasBass = false,
        )
        assertFalse(highBoost.dpEnabled)
        assertTrue(highBoost.leEnabled)
        assertTrue(
            "Fallback LoudnessEnhancer must stay softly capped <= 1800 mB (${highBoost.loudnessEnhancerMb})",
            highBoost.loudnessEnhancerMb in 1200..1800,
        )
    }

    @Test
    fun rapidSliderTicks_coalesceWithoutEffectChurn_andConvergeOnFinalTarget() {
        val createCount = AtomicInteger(0)
        val applyCount = AtomicInteger(0)
        val fakeHandle = object : HorusEffectHandle {
            override val backendType: AudioEffectBackend = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO
            var lastDb: Float = 0f
            override fun setTargetGainMillibels(mb: Int) = AudioEffectStatus.UPDATED
            override fun setEnabled(enabled: Boolean) = AudioEffectStatus.ENABLED
            override fun applyDspParams(params: HorusExternalDspParams): AudioEffectStatus {
                applyCount.incrementAndGet()
                lastDb = params.targetGainDb
                Thread.sleep(2) // Simulate brief Binder IPC latency
                return if (params.hasActiveProcessing) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
            }
            override fun hasControl() = true
            override fun release() = AudioEffectStatus.RELEASED
        }
        val factory = object : HorusAudioEffectFactory {
            override fun createForSession(sessionId: AudioSessionId, onControlLost: (AudioSessionId) -> Unit) =
                Result.failure<HorusEffectHandle>(UnsupportedOperationException())
            override fun createVerifiedGlobalSessionZero(onControlLost: (AudioSessionId) -> Unit): Result<HorusEffectHandle> {
                createCount.incrementAndGet()
                return Result.success(fakeHandle)
            }
        }
        val engine = HorusVolumeBoostEngine(factory)
        engine.setMasterEnabled(true)
        engine.setUserGlobalStackEnabled(true, DeviceRouteKey.current("Speaker"), "R12 test")

        // Fire 50 rapid slider ticks 1..50
        for (pct in 1..50) {
            engine.setIntensity(pct)
        }
        Thread.sleep(250)

        assertEquals("Effect must never be recreated during slider drag", 1, createCount.get())
        assertEquals(50, engine.state.value.requestedIntensity.percent)
        assertTrue("Expected coalescing fewer than 50 IPCs, got ${applyCount.get()}", applyCount.get() < 50)
        engine.shutdown()
    }

    @Test
    fun controlLossCallback_reclaimsBoundedWhenActive_andStaysIdleWhenBoostOff() {
        val createCount = AtomicInteger(0)
        var capturedLossCb: ((AudioSessionId) -> Unit)? = null
        val reclaimLatch = CountDownLatch(2)

        val factory = object : HorusAudioEffectFactory {
            override fun createForSession(sessionId: AudioSessionId, onControlLost: (AudioSessionId) -> Unit) =
                Result.failure<HorusEffectHandle>(UnsupportedOperationException())
            override fun createVerifiedGlobalSessionZero(onControlLost: (AudioSessionId) -> Unit): Result<HorusEffectHandle> {
                capturedLossCb = onControlLost
                createCount.incrementAndGet()
                reclaimLatch.countDown()
                return Result.success(
                    object : HorusEffectHandle {
                        override val backendType = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO
                        override fun setTargetGainMillibels(mb: Int) = AudioEffectStatus.UPDATED
                        override fun setEnabled(enabled: Boolean) = AudioEffectStatus.ENABLED
                        override fun applyDspParams(params: HorusExternalDspParams) =
                            if (params.hasActiveProcessing) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
                        override fun hasControl() = true
                        override fun release() = AudioEffectStatus.RELEASED
                    },
                )
            }
        }

        val engine = HorusVolumeBoostEngine(factory)
        engine.setMasterEnabled(true)
        engine.setIntensity(40)
        engine.setUserGlobalStackEnabled(true, DeviceRouteKey.current("Speaker"), "R12 reclaim test")
        Thread.sleep(100)
        assertEquals(1, createCount.get())

        // Simulate OEM revoking control while boost is active -> must reclaim once
        capturedLossCb?.invoke(AudioSessionId(0))
        assertTrue("Expected bounded reclaim when boost is active", reclaimLatch.await(1500, TimeUnit.MILLISECONDS))
        assertEquals(2, createCount.get())

        // Turn boost OFF -> subsequent control loss must stay idle (zero recreations)
        engine.setMasterEnabled(false)
        Thread.sleep(80)
        val countBeforeOffLoss = createCount.get()
        capturedLossCb?.invoke(AudioSessionId(0))
        Thread.sleep(400)
        assertEquals("Control loss while boost OFF must stay idle", countBeforeOffLoss, createCount.get())
        engine.shutdown()
    }

    @Test
    fun setBoostIndex_reaches200_500_and1000WithoutClamping_andReportsHasControlConflict() {
        val appliedGains = mutableListOf<Float>()
        var grantControl = true

        val factory = object : HorusAudioEffectFactory {
            override fun createForSession(sessionId: AudioSessionId, onControlLost: (AudioSessionId) -> Unit) =
                Result.failure<HorusEffectHandle>(UnsupportedOperationException())
            override fun createVerifiedGlobalSessionZero(onControlLost: (AudioSessionId) -> Unit): Result<HorusEffectHandle> {
                return Result.success(
                    object : HorusEffectHandle {
                        override val backendType = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO
                        override fun setTargetGainMillibels(mb: Int) = AudioEffectStatus.UPDATED
                        override fun setEnabled(enabled: Boolean) = if (grantControl) AudioEffectStatus.ENABLED else AudioEffectStatus.CONTROL_NOT_GRANTED
                        override fun applyDspParams(params: HorusExternalDspParams): AudioEffectStatus {
                            appliedGains += params.targetGainDb
                            if (!grantControl) return AudioEffectStatus.CONTROL_NOT_GRANTED
                            return if (params.hasActiveProcessing) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
                        }
                        override fun hasControl() = grantControl
                        override fun release() = AudioEffectStatus.RELEASED
                    },
                )
            }
        }

        val engine = HorusVolumeBoostEngine(factory)
        val route = DeviceRouteKey.current("Speaker")
        val unlocked = ExtremeBoostOptIn(enabled = true)

        // 200% -> +12.0 dB
        engine.setBoostIndex(enabled = true, boostIndex = 200, extremeOptIn = unlocked)
        engine.setUserGlobalStackEnabled(true, route, "R12 200% test")
        assertTrue(engine.awaitIdleForTest())
        assertEquals(12.0f, engine.state.value.targetGainDb.db, 0.01f)
        assertEquals(AudioEffectStatus.ENABLED, engine.state.value.activeStatus)

        // 500% -> +20.0 dB
        engine.setBoostIndex(enabled = true, boostIndex = 500, extremeOptIn = unlocked)
        assertTrue(engine.awaitIdleForTest())
        assertEquals(20.0f, engine.state.value.targetGainDb.db, 0.01f)

        // 1000% -> +30.0 dB
        engine.setBoostIndex(enabled = true, boostIndex = 1000, extremeOptIn = unlocked)
        assertTrue(engine.awaitIdleForTest())
        assertEquals(30.0f, engine.state.value.targetGainDb.db, 0.01f)
        assertEquals(30.0f, appliedGains.last(), 0.01f)

        // Competing booster steals control (hasControl == false) -> truthfully reports CONTROL_NOT_GRANTED
        engine.releaseAll()
        assertTrue(engine.awaitIdleForTest())
        grantControl = false
        engine.setBoostIndex(enabled = true, boostIndex = 500, extremeOptIn = unlocked)
        engine.setUserGlobalStackEnabled(true, route, "R12 conflict test")
        assertTrue(engine.awaitIdleForTest())
        assertEquals(AudioEffectStatus.CONTROL_NOT_GRANTED, engine.state.value.activeStatus)
        assertTrue(
            "Expected conflict reason when hasControl==false, got ${engine.state.value.lastFailureReason}",
            engine.state.value.lastFailureReason?.contains("control", ignoreCase = true) == true,
        )
        engine.shutdown()
    }
}
