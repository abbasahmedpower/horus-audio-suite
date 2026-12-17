package com.horus.audiocompanion.audio.boost

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class HorusVolumeBoostEngineTest {

    private class FakeEffectHandle(
        private val failEnable: Boolean = false,
        private val failUpdate: Boolean = false,
    ) : HorusEffectHandle {
        override val backendType = AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER
        var lastGainMb = 0
        var enabled = false
        var releasedCount = 0
        var controlGranted = true

        override fun setTargetGainMillibels(mb: Int): AudioEffectStatus {
            if (failUpdate) return AudioEffectStatus.UPDATE_FAILED
            lastGainMb = mb
            return AudioEffectStatus.UPDATED
        }

        override fun setEnabled(enabled: Boolean): AudioEffectStatus {
            if (failEnable) return AudioEffectStatus.CONTROL_NOT_GRANTED
            this.enabled = enabled
            return if (enabled) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
        }

        override fun hasControl(): Boolean = controlGranted
        override fun release(): AudioEffectStatus {
            releasedCount++
            enabled = false
            return AudioEffectStatus.RELEASED
        }
    }

    @Test
    fun policy_enforcesGainLimitsAndMillibelConversion() {
        assertEquals(600, HorusBoostPolicy.dbToMillibels(6.0f).millibels)
        assertEquals(0, HorusBoostPolicy.dbToMillibels(0.0f).millibels)
        assertEquals(12.0f, HorusBoostPolicy.intensityToTargetGainDb(RequestedBoostIntensity(50), BoostPolicyTier.DEFAULT_SAFE).db, 1e-5f)
        assertEquals(24.0f, HorusBoostPolicy.intensityToTargetGainDb(RequestedBoostIntensity(100), BoostPolicyTier.DEFAULT_SAFE).db, 1e-5f)
        assertEquals(12.0f, HorusBoostPolicy.intensityToTargetGainDb(RequestedBoostIntensity(50), BoostPolicyTier.EXTENDED).db, 1e-5f)
        assertEquals(64.0f, HorusBoostPolicy.intensityToTargetGainDb(RequestedBoostIntensity(100), BoostPolicyTier.EXTENDED).db, 1e-5f)
        assertEquals(12.0f, HorusBoostPolicy.intensityToTargetGainDb(RequestedBoostIntensity(50), BoostPolicyTier.LAB).db, 1e-5f)
        assertEquals(120.0f, HorusBoostPolicy.intensityToTargetGainDb(RequestedBoostIntensity(100), BoostPolicyTier.LAB).db, 1e-5f)
        assertEquals(12000, HorusBoostPolicy.dbToMillibels(120.0f).millibels)

        assertNull(HorusBoostPolicy.validateGainDb(25.0f, BoostPolicyTier.DEFAULT_SAFE))
        assertNull(HorusBoostPolicy.validateGainDb(121.0f, BoostPolicyTier.LAB))
        assertNull(HorusBoostPolicy.validateGainDb(-1.0f, BoostPolicyTier.LAB))
        assertNull(HorusBoostPolicy.validateGainDb(Float.NaN, BoostPolicyTier.LAB))

        // Warning tiers 20 / 36 / 48 / 64
        assertNull(HorusBoostPolicy.requiredWarningTier(20.0f))
        assertEquals(20, HorusBoostPolicy.requiredWarningTier(20.1f))
        assertEquals(36, HorusBoostPolicy.requiredWarningTier(36.1f))
        assertEquals(48, HorusBoostPolicy.requiredWarningTier(48.1f))
        assertEquals(64, HorusBoostPolicy.requiredWarningTier(64.1f))

        // Pro tier up to +64.0 dB allowed directly; >64.0 dB gated behind Extreme Boost unlock confirmation
        val at64 = HorusBoostPolicy.applyBoost(audioSessionId = 42, enabled = true, gainDb = 64.0f, userConfirmedHighGain = false)
        assertTrue(at64.enabled)
        assertFalse(at64.highBoostWarningShown)
        assertEquals(6400, at64.targetGainMb)

        val above64Unconfirmed = HorusBoostPolicy.applyBoost(audioSessionId = 42, enabled = true, gainDb = 64.1f, userConfirmedHighGain = false)
        assertFalse(above64Unconfirmed.enabled)
        assertTrue(above64Unconfirmed.highBoostWarningShown)
        assertEquals(0, above64Unconfirmed.targetGainMb)

        val above64Confirmed = HorusBoostPolicy.applyBoost(audioSessionId = 42, enabled = true, gainDb = 120.0f, userConfirmedHighGain = true)
        assertTrue(above64Confirmed.enabled)
        assertFalse(above64Confirmed.highBoostWarningShown)
        assertEquals(12000, above64Confirmed.targetGainMb)

        // Session < 0 must be rejected in applyBoost (Session 0 is valid global mix)
        val invalidSession = HorusBoostPolicy.applyBoost(audioSessionId = -1, enabled = true, gainDb = 10.0f, userConfirmedHighGain = true)
        assertFalse(invalidSession.enabled)

        // +120 dB full-scale sine (0 dBFS) through SoftwarePcmProcessor must stay <= -1.0 dBTP (0.89125)
        val dsp = com.horus.audiocompanion.audio.SoftwarePcmProcessor(sampleRate = 48000, limiterCeilingDb = -1.0f)
        dsp.updateFilters(FloatArray(10) { 0f }, preampDb = 0f, digitalGainDb = 120.0f)
        val sine = FloatArray(2048) { idx ->
            kotlin.math.sin(2.0 * kotlin.math.PI * 440.0 * (idx / 2) / 48000.0).toFloat()
        }
        dsp.processStereoInterleaved(sine, bypass = false, eqBypass = false, safetyLimiterEnabled = true)
        val peak = sine.maxOf { kotlin.math.abs(it) }
        val ceilingLinear = Math.pow(10.0, -1.0 / 20.0).toFloat()
        assertTrue("True peak $peak exceeded -1.0 dBTP ($ceilingLinear)", peak <= ceilingLinear + 1e-3f)
    }

    @Test
    fun engine_rejectsInvalidAndOwnSessionsAndNeverRecreatesOnSliderDrag() {
        val creations = AtomicInteger(0)
        val handle = FakeEffectHandle()
        val factory = HorusAudioEffectFactory { _, _ ->
            creations.incrementAndGet()
            Result.success(handle)
        }
        val engine = HorusVolumeBoostEngine(factory, ownPackageName = "com.horus.audiocompanion")

        // Reject session 0 and blank package
        engine.onThirdPartySessionOpened("com.spotify.music", 0)
        engine.onThirdPartySessionOpened("", 55)
        // Reject own package to prevent double DSP stacking
        engine.onThirdPartySessionOpened("com.horus.audiocompanion", 77)
        engine.awaitIdleForTest()
        assertEquals(0, creations.get())

        // Valid third-party session open + duplicate open
        engine.setMasterEnabled(true)
        engine.setIntensity(50) // +12.0 dB = 1200 mB
        engine.onThirdPartySessionOpened("com.spotify.music", 101)
        engine.onThirdPartySessionOpened("com.spotify.music", 101) // duplicate must be idempotent
        engine.awaitIdleForTest()
        assertEquals(1, creations.get())
        assertTrue(handle.enabled)
        assertEquals(1200, handle.lastGainMb)

        // Rapid slider drags: 0 re-creations!
        for (pct in listOf(10, 25, 60, 85, 100)) {
            engine.setIntensity(pct)
        }
        engine.awaitIdleForTest()
        assertEquals("Slider drag must NEVER recreate AudioEffect", 1, creations.get())
        assertEquals(2400, handle.lastGainMb)

        // Close releases exactly once
        engine.onThirdPartySessionClosed("com.spotify.music", 101)
        engine.awaitIdleForTest()
        assertEquals(1, handle.releasedCount)
        assertEquals(0, engine.state.value.activeSessions.size)
        engine.shutdown()
    }

    @Test
    fun engine_handlesCreationFailureEnableFailureAndControlLossGracefully() {
        val failCreateFactory = HorusAudioEffectFactory { _, _ ->
            Result.failure(UnsupportedOperationException("No hardware effect"))
        }
        val e1 = HorusVolumeBoostEngine(failCreateFactory)
        e1.setMasterEnabled(true)
        e1.setIntensity(50)
        e1.onThirdPartySessionOpened("com.google.android.youtube", 202)
        e1.awaitIdleForTest()
        assertEquals(AudioEffectStatus.UNSUPPORTED, e1.state.value.activeSessions.first().status)
        e1.shutdown()

        val failEnableHandle = FakeEffectHandle(failEnable = true)
        val e2 = HorusVolumeBoostEngine({ _, _ -> Result.success(failEnableHandle) })
        e2.setMasterEnabled(true)
        e2.setIntensity(50)
        e2.onThirdPartySessionOpened("com.google.android.youtube", 203)
        e2.awaitIdleForTest()
        assertEquals(AudioEffectStatus.CONTROL_NOT_GRANTED, e2.state.value.activeSessions.first().status)
        assertEquals(1, failEnableHandle.releasedCount)
        e2.shutdown()

        // Control ownership loss callback
        var lostCallback: ((AudioSessionId) -> Unit)? = null
        val h3 = FakeEffectHandle()
        val e3 = HorusVolumeBoostEngine({ _, onLost ->
            lostCallback = onLost
            Result.success(h3)
        })
        e3.setMasterEnabled(true)
        e3.setIntensity(50)
        e3.onThirdPartySessionOpened("com.example.player", 303)
        e3.awaitIdleForTest()
        lostCallback?.invoke(AudioSessionId(303))
        e3.awaitIdleForTest()
        assertEquals(AudioEffectStatus.CONTROL_NOT_GRANTED, e3.state.value.activeStatus)
        e3.shutdown()
        assertEquals(1, h3.releasedCount)
        assertFalse(e3.state.value.masterEnabled)
    }

    @Test
    fun engine_doesNotClaimEnabledAtZeroGainOrNoTargets_andPreservesSessionZeroFailureState() {
        val routeKey = DeviceRouteKey("Xiaomi", "23117RA68G", 36, "Phone Speaker")
        val verifiedS0 = TruthProbeEvaluator.evaluateMeasurement(
            "LoudnessEnhancer(0)", 0, true, true, true, 6f, -30f, -24.5f, ProbeMeasurementMethod.VISUALIZER_RMS,
        )
        val rec = DeviceTruthProbeRecord(routeKey, 100L, verifiedS0, verifiedS0, verifiedS0)

        var failS0Create = false
        var failS0EnableAfterCreate = false
        val s0Handle = FakeEffectHandle()
        val factory = object : HorusAudioEffectFactory {
            override fun createForSession(
                sessionId: AudioSessionId,
                onControlLost: (AudioSessionId) -> Unit,
            ): Result<HorusEffectHandle> = Result.failure(UnsupportedOperationException("none"))

            override fun createVerifiedGlobalSessionZero(
                onControlLost: (AudioSessionId) -> Unit,
            ): Result<HorusEffectHandle> {
                if (failS0Create) return Result.failure(IllegalStateException("HAL creation refused"))
                return Result.success(
                    object : HorusEffectHandle {
                        override val backendType = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO
                        override fun setTargetGainMillibels(mb: Int) = s0Handle.setTargetGainMillibels(mb)
                        override fun setEnabled(enabled: Boolean): AudioEffectStatus {
                            if (enabled && failS0EnableAfterCreate) return AudioEffectStatus.CONTROL_NOT_GRANTED
                            return s0Handle.setEnabled(enabled)
                        }
                        override fun hasControl() = true
                        override fun release() = s0Handle.release()
                    },
                )
            }
        }

        val engine = HorusVolumeBoostEngine(factory)

        // 1) Boost ON with 0% slider -> STANDBY_ZERO_GAIN & DISABLED (never ENABLED)
        engine.setIntensity(0)
        engine.setMasterEnabled(true)
        engine.awaitIdleForTest()
        assertEquals(AudioEffectStatus.DISABLED, engine.state.value.activeStatus)
        assertEquals(BoostActivationState.STANDBY_ZERO_GAIN, engine.state.value.activationState)

        // 2) Boost ON with >0% slider but zero targets -> WAITING_FOR_TARGET & DISABLED (never ENABLED)
        engine.setIntensity(50)
        engine.awaitIdleForTest()
        assertEquals(AudioEffectStatus.DISABLED, engine.state.value.activeStatus)
        assertEquals(BoostActivationState.WAITING_FOR_TARGET, engine.state.value.activationState)

        // 3) Opt-in verified Session-0 while masterEnabled=true & 50% -> ACTIVE_SUPPORTED_TARGET
        engine.setGlobalMixEnabled(true, rec, routeKey)
        engine.awaitIdleForTest()
        assertTrue(engine.state.value.globalMixEnabled)
        assertEquals(AudioEffectStatus.ENABLED, engine.state.value.activeStatus)
        assertEquals(BoostActivationState.ACTIVE_SUPPORTED_TARGET, engine.state.value.activationState)

        // 4) Repeated OFF/ON where Session-0 creation fails on re-enable -> must NOT overwrite globalMixEnabled=false!
        engine.setMasterEnabled(false)
        engine.awaitIdleForTest()
        assertEquals(BoostActivationState.OFF, engine.state.value.activationState)

        failS0Create = true
        // Wait: globalMixEnabled was still true while OFF, so turning ON triggers ensureGlobalHandleLocked
        // which calls disableGlobalMixLocked when creation fails; setMasterEnabled must preserve that!
        // First clear existing handle via route reset + re-enable opt-in under failure:
        engine.onOutputRouteChanged(routeKey, isHeadsetDisconnect = false)
        engine.awaitIdleForTest()
        failS0Create = false
        engine.setGlobalMixEnabled(true, rec, routeKey)
        engine.awaitIdleForTest()
        failS0EnableAfterCreate = true
        engine.setIntensity(100)
        engine.setMasterEnabled(true)
        engine.awaitIdleForTest()
        assertFalse("Stale cur must not restore globalMixEnabled=true on failure", engine.state.value.globalMixEnabled)
        assertEquals(AudioEffectStatus.CONTROL_NOT_GRANTED, engine.state.value.activeStatus)
        assertEquals(BoostActivationState.FAILED, engine.state.value.activationState)
        assertTrue(s0Handle.releasedCount >= 1)

        engine.shutdown()
    }

    @Test
    fun userGlobalStackAndDspParams_attachWithoutWaitingAndPropagateNightModeBassMute() {
        var lastParams: HorusExternalDspParams? = null
        val s0Handle = object : HorusEffectHandle {
            override val backendType: AudioEffectBackend = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO
            var enabled = false
            var released = false
            override fun setTargetGainMillibels(mb: Int): AudioEffectStatus = AudioEffectStatus.UPDATED
            override fun applyDspParams(params: HorusExternalDspParams): AudioEffectStatus {
                lastParams = params
                return setEnabled(params.hasActiveProcessing)
            }
            override fun setEnabled(enabled: Boolean): AudioEffectStatus {
                this.enabled = enabled
                return if (enabled) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
            }
            override fun hasControl(): Boolean = !released
            override fun release(): AudioEffectStatus {
                released = true
                return AudioEffectStatus.RELEASED
            }
        }
        val factory = object : HorusAudioEffectFactory {
            override fun createForSession(
                sessionId: AudioSessionId,
                onControlLost: (AudioSessionId) -> Unit,
            ): Result<HorusEffectHandle> = Result.failure(UnsupportedOperationException("unused"))
            override fun createVerifiedGlobalSessionZero(
                onControlLost: (AudioSessionId) -> Unit,
            ): Result<HorusEffectHandle> = Result.success(s0Handle)
        }

        val engine = HorusVolumeBoostEngine(factory)
        val routeKey = DeviceRouteKey("Xiaomi", "23117RA68G", 36, "Phone Speaker")
        engine.setPolicyTier(BoostPolicyTier.EXTENDED)
        engine.updateDspParams {
            it.copy(
                bassStrength = 700,
                nightModeEnabled = true,
                preampDb = 3.0f,
                eqBypass = false,
            )
        }
        engine.setUserGlobalStackEnabled(
            enabled = true,
            currentRouteKey = routeKey,
            reason = "User Sound Studio / Night Mode enabled",
        )
        engine.awaitIdleForTest()

        assertTrue(engine.state.value.globalMixEnabled)
        assertTrue(s0Handle.enabled)
        assertEquals(700, lastParams?.bassStrength)
        assertEquals(true, lastParams?.nightModeEnabled)
        assertEquals(3.0f, lastParams?.preampDb ?: 0f, 1e-4f)

        engine.updateDspParams { it.copy(muted = true) }
        engine.awaitIdleForTest()
        assertEquals(true, lastParams?.muted)

        engine.shutdown()
    }
}
