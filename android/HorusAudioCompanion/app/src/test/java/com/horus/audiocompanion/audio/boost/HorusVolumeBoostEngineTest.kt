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
        assertEquals(3.0f, HorusBoostPolicy.intensityToTargetGainDb(RequestedBoostIntensity(50), BoostPolicyTier.DEFAULT_SAFE).db, 1e-5f)
        assertEquals(6.0f, HorusBoostPolicy.intensityToTargetGainDb(RequestedBoostIntensity(100), BoostPolicyTier.DEFAULT_SAFE).db, 1e-5f)
        assertEquals(8.0f, HorusBoostPolicy.intensityToTargetGainDb(RequestedBoostIntensity(50), BoostPolicyTier.EXTENDED).db, 1e-5f)
        assertEquals(20.0f, HorusBoostPolicy.intensityToTargetGainDb(RequestedBoostIntensity(100), BoostPolicyTier.EXTENDED).db, 1e-5f)
        assertEquals(8.0f, HorusBoostPolicy.intensityToTargetGainDb(RequestedBoostIntensity(50), BoostPolicyTier.LAB).db, 1e-5f)
        assertEquals(64.0f, HorusBoostPolicy.intensityToTargetGainDb(RequestedBoostIntensity(100), BoostPolicyTier.LAB).db, 1e-5f)
        assertEquals(6400, HorusBoostPolicy.dbToMillibels(64.0f).millibels)

        assertNull(HorusBoostPolicy.validateGainDb(9.0f, BoostPolicyTier.DEFAULT_SAFE))
        assertNull(HorusBoostPolicy.validateGainDb(65.0f, BoostPolicyTier.LAB))
        assertNull(HorusBoostPolicy.validateGainDb(-1.0f, BoostPolicyTier.LAB))
        assertNull(HorusBoostPolicy.validateGainDb(Float.NaN, BoostPolicyTier.LAB))

        // Warning tiers 20 / 36 / 48
        assertNull(HorusBoostPolicy.requiredWarningTier(20.0f))
        assertEquals(20, HorusBoostPolicy.requiredWarningTier(20.1f))
        assertEquals(36, HorusBoostPolicy.requiredWarningTier(36.1f))
        assertEquals(48, HorusBoostPolicy.requiredWarningTier(48.1f))

        // Warning gate: 20.0 allowed without confirmation; 20.1 blocked until userConfirmedHighGain
        val at20 = HorusBoostPolicy.applyBoost(audioSessionId = 42, enabled = true, gainDb = 20.0f, userConfirmedHighGain = false)
        assertTrue(at20.enabled)
        assertFalse(at20.highBoostWarningShown)
        assertEquals(2000, at20.targetGainMb)

        val above20Unconfirmed = HorusBoostPolicy.applyBoost(audioSessionId = 42, enabled = true, gainDb = 20.1f, userConfirmedHighGain = false)
        assertFalse(above20Unconfirmed.enabled)
        assertTrue(above20Unconfirmed.highBoostWarningShown)
        assertEquals(0, above20Unconfirmed.targetGainMb)

        val above20Confirmed = HorusBoostPolicy.applyBoost(audioSessionId = 42, enabled = true, gainDb = 64.0f, userConfirmedHighGain = true)
        assertTrue(above20Confirmed.enabled)
        assertFalse(above20Confirmed.highBoostWarningShown)
        assertEquals(6400, above20Confirmed.targetGainMb)

        // Session <= 0 must be rejected in applyBoost
        val invalidSession = HorusBoostPolicy.applyBoost(audioSessionId = 0, enabled = true, gainDb = 10.0f, userConfirmedHighGain = true)
        assertFalse(invalidSession.enabled)

        // +64 dB full-scale sine (0 dBFS) through SoftwarePcmProcessor must stay <= -1.0 dBTP (0.89125)
        val dsp = com.horus.audiocompanion.audio.SoftwarePcmProcessor(sampleRate = 48000, limiterCeilingDb = -1.0f)
        dsp.updateFilters(FloatArray(10) { 0f }, preampDb = 0f, digitalGainDb = 64.0f)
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
        engine.setIntensity(50) // +3.0 dB = 300 mB
        engine.onThirdPartySessionOpened("com.spotify.music", 101)
        engine.onThirdPartySessionOpened("com.spotify.music", 101) // duplicate must be idempotent
        engine.awaitIdleForTest()
        assertEquals(1, creations.get())
        assertTrue(handle.enabled)
        assertEquals(300, handle.lastGainMb)

        // Rapid slider drags: 0 re-creations!
        for (pct in listOf(10, 25, 60, 85, 100)) {
            engine.setIntensity(pct)
        }
        engine.awaitIdleForTest()
        assertEquals("Slider drag must NEVER recreate AudioEffect", 1, creations.get())
        assertEquals(600, handle.lastGainMb)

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
}
