package com.horus.audiocompanion.audio.boost

import com.horus.audiocompanion.audio.dsp.ExposureWarningLevel
import com.horus.audiocompanion.audio.dsp.HorusSoftClipMaximizer
import com.horus.audiocompanion.audio.dsp.HorusSplAndExposureGuard
import com.horus.audiocompanion.audio.dsp.SplEstimate
import com.horus.audiocompanion.audio.inspector.OutputDeviceClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * HORUS UNLEASHED — Verification Suite for 3 Power Tiers, 6000 mB HAL Probing,
 * Unleashed Equalizer + BassBoost Stack Lifecycle, Non-Blocking Override, and Soft-Clip Maximizer.
 */
class HorusUnleashedOverdriveTest {

    @Test
    fun threePowerTiers_stagePlans_cleanExtremeAndUnleashedOverdrive() {
        // 1. CLEAN_STUDIO: capped at 500 -> 2000 mB, strictly 1 effect
        val clean = HorusMultiStageDspMapper.computeOverdriveStagePlan(
            boostIndex = 800,
            powerTier = HorusBoostPowerTier.CLEAN_STUDIO,
            enabled = true,
        )
        assertEquals(2000, clean.loudnessEnhancerMb)
        assertEquals(0, clean.eqAllBandGainMb)
        assertFalse(clean.eqEnabled)
        assertFalse(clean.bassEnabled)
        assertEquals(1, clean.activeEffectCount)

        // 2. EXTREME_DIRECT: probes up to 6000 mB at index 1000, strictly 1 effect
        val extreme = HorusMultiStageDspMapper.computeOverdriveStagePlan(
            boostIndex = 1000,
            powerTier = HorusBoostPowerTier.EXTREME_DIRECT,
            enabled = true,
        )
        assertEquals(6000, extreme.loudnessEnhancerMb)
        assertEquals(0, extreme.eqAllBandGainMb)
        assertFalse(extreme.eqEnabled)
        assertEquals(1, extreme.activeEffectCount)

        // 3. UNLEASHED_OVERDRIVE: 6000 mB LE + 1500 mB all-band EQ + optional BassBoost
        val unleashedNoBass = HorusMultiStageDspMapper.computeOverdriveStagePlan(
            boostIndex = 1000,
            powerTier = HorusBoostPowerTier.UNLEASHED_OVERDRIVE,
            enabled = true,
            eqMaxBandMb = 1500,
            bassOverdriveEnabled = false,
        )
        assertEquals(6000, unleashedNoBass.loudnessEnhancerMb)
        assertEquals(1500, unleashedNoBass.eqAllBandGainMb)
        assertTrue(unleashedNoBass.leEnabled)
        assertTrue(unleashedNoBass.eqEnabled)
        assertFalse(unleashedNoBass.bassEnabled)
        assertEquals(2, unleashedNoBass.activeEffectCount)

        val unleashedWithBass = HorusMultiStageDspMapper.computeOverdriveStagePlan(
            boostIndex = 1000,
            powerTier = HorusBoostPowerTier.UNLEASHED_OVERDRIVE,
            enabled = true,
            eqMaxBandMb = 1500,
            bassOverdriveEnabled = true,
            bassStrength = 900,
        )
        assertEquals(3, unleashedWithBass.activeEffectCount)
        assertEquals(900.toShort(), unleashedWithBass.bassStrength)
        assertTrue(unleashedWithBass.bassEnabled)
    }

    @Test
    fun setPowerTier_releasesPreviousHandleCleanlyWhenExitingUnleashedOverdrive() {
        var releaseCount = 0
        var createCount = 0
        val factory = object : HorusAudioEffectFactory {
            override fun createForSession(
                sessionId: AudioSessionId,
                onControlLost: (AudioSessionId) -> Unit,
            ): Result<HorusEffectHandle> = createVerifiedGlobalSessionZero(onControlLost)

            override fun createVerifiedGlobalSessionZero(
                onControlLost: (AudioSessionId) -> Unit,
            ): Result<HorusEffectHandle> {
                createCount++
                val tierAtCreate = AndroidLoudnessEnhancerFactory.activePowerTier
                return Result.success(
                    object : HorusEffectHandle {
                        override val backendType = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO
                        override fun setTargetGainMillibels(mb: Int) = AudioEffectStatus.UPDATED
                        override fun setEnabled(enabled: Boolean) = if (enabled) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
                        override fun applyDspParams(params: HorusExternalDspParams) =
                            if (params.boostEnabled) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
                        override fun hasControl() = true
                        override fun readBackTargetGainMillibels() = if (tierAtCreate == HorusBoostPowerTier.CLEAN_STUDIO) 2000 else 6000
                        override fun activeEffectCount() = if (tierAtCreate == HorusBoostPowerTier.UNLEASHED_OVERDRIVE) 2 else 1
                        override fun appliedEqAllBandGainMb() = if (tierAtCreate == HorusBoostPowerTier.UNLEASHED_OVERDRIVE) 1500 else 0
                        override fun release(): AudioEffectStatus {
                            releaseCount++
                            return AudioEffectStatus.RELEASED
                        }
                    },
                )
            }
        }

        val engine = HorusVolumeBoostEngine(effectFactory = factory)
        try {
            val route = DeviceRouteKey("xiaomi", "23117RA68G", 36, "Phone Speaker")
            engine.setUserGlobalStackEnabled(true, route, "unleashed-test")
            engine.setPowerTier(HorusBoostPowerTier.UNLEASHED_OVERDRIVE, bassOverdriveEnabled = false)
            engine.setBoostIndex(true, 1000, ExtremeBoostOptIn(true))

            val deadline1 = System.currentTimeMillis() + 2000L
            while (System.currentTimeMillis() < deadline1 && engine.state.value.activeEffectCount != 2) {
                Thread.sleep(10L)
            }
            assertEquals(2, engine.state.value.activeEffectCount)
            assertEquals(1500, engine.state.value.eqAllBandGainMb)
            assertEquals(6000, engine.state.value.readBackGainMb)

            // Switch back to CLEAN_STUDIO -> previous Unleashed handle MUST be released atomically
            val priorReleases = releaseCount
            engine.setPowerTier(HorusBoostPowerTier.CLEAN_STUDIO, bassOverdriveEnabled = false)
            val deadline2 = System.currentTimeMillis() + 2000L
            while (System.currentTimeMillis() < deadline2 && (releaseCount <= priorReleases || engine.state.value.activeEffectCount != 1)) {
                Thread.sleep(10L)
            }
            assertTrue("Exiting Unleashed must release old multi-effect handle", releaseCount > priorReleases)
            assertEquals(1, engine.state.value.activeEffectCount)
            assertEquals(0, engine.state.value.eqAllBandGainMb)
        } finally {
            AndroidLoudnessEnhancerFactory.activePowerTier = HorusBoostPowerTier.CLEAN_STUDIO
            AndroidLoudnessEnhancerFactory.unleashedBassOverdriveEnabled = false
            engine.releaseAll()
        }
    }

    @Test
    fun unleashedOverride_keepsWarningsNonBlockingAndNeverAutoAttenuates() {
        // Default safe path still blocks & attenuates at 100% dose
        val defaultWarn = HorusSplAndExposureGuard.evaluateWarning(
            splEstimate = SplEstimate.Calibrated(102.0f, true),
            effectiveClass = OutputDeviceClass.PERSONAL,
            boostIndex = 1000,
            mediaVolumePercent = 100,
            unleashedOverride = false,
        )
        assertEquals(ExposureWarningLevel.BLOCKING_ACKNOWLEDGMENT_REQUIRED, defaultWarn.level)
        val defaultDose = HorusSplAndExposureGuard.accumulateDose(90.0, 10.0, 80.0f, OutputDeviceClass.PERSONAL)
        assertTrue(defaultDose.shouldAttenuatePersonalOutput)

        // Unleashed Override: purely visual advisory warning + NEVER auto-attenuates
        val unleashedWarn = HorusSplAndExposureGuard.evaluateWarning(
            splEstimate = SplEstimate.Calibrated(102.0f, true),
            effectiveClass = OutputDeviceClass.PERSONAL,
            boostIndex = 1000,
            mediaVolumePercent = 100,
            unleashedOverride = true,
        )
        assertEquals(ExposureWarningLevel.PASSIVE_INDICATOR_AND_DOSE_TRACKING, unleashedWarn.level)
        assertTrue(unleashedWarn.messageEn.contains("UNLEASHED"))
        assertTrue(unleashedWarn.messageAr.isNotBlank())

        val unleashedDose = HorusSplAndExposureGuard.accumulateDose(
            priorCumulativeDosePercent = 120.0,
            exposureHours = 10.0,
            levelDbA = 85.0f,
            effectiveClass = OutputDeviceClass.PERSONAL,
            autoAttenuateOnDoseLimit = false,
            unleashedOverride = true,
        )
        assertFalse("Unleashed override must NEVER auto-attenuate output", unleashedDose.shouldAttenuatePersonalOutput)
    }

    @Test
    fun softClipMaximizer_increasesDensityCleanlyWithZeroWraparoundOrNan() {
        val sr = 48_000
        val buf = FloatArray(1024) { i ->
            when (i) {
                0 -> Float.NaN
                1 -> Float.POSITIVE_INFINITY
                else -> (0.05 * sin(2.0 * PI * 440.0 * i / sr)).toFloat()
            }
        }
        val sanitized = HorusSoftClipMaximizer.processStereoInterleavedInPlace(buf, buf.size, driveDb = 24.0f)
        assertEquals(2, sanitized)
        assertTrue("All samples must be finite", buf.all { it.isFinite() })
        assertTrue("All samples must remain strictly within (-1, 1)", buf.all { abs(it) < 1.0f })
        assertTrue("Quiet input must be boosted to high density (> 0.6 peak)", buf.maxOf { abs(it) } > 0.6f)
    }
}
