package com.horus.audiocompanion.audio.dsp

import com.horus.audiocompanion.ui.components.HorusHapticStatusResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Slice1DspAndUiTruthTest {

    @Test
    fun genesisDpPlanner_neverAppliesPositivePostLimiterGainAcrossAllProfilesAndIndices() {
        val indices = listOf(0, 100, 200, 500, 750, 1000)
        for (profile in HorusMasteringRouteProfile.entries) {
            for (idx in indices) {
                val plan = HorusGenesisDpPlanner.buildPlan(
                    HorusGenesisMasteringConfig(
                        routeProfile = profile,
                        boostIndex = idx,
                        loudnessDensity = 1.0f,
                        djPunch = 1.0f,
                    ),
                    vocalProb = 0.9f,
                )
                assertEquals(
                    "Post-limiter gain must be 0.0 dB to prevent digital clipping (profile=$profile, idx=$idx)",
                    0.0f,
                    plan.limiter.postGainDb,
                    0.0001f,
                )
                assertTrue(
                    "Limiter threshold must stay below 0 dBFS",
                    plan.limiter.thresholdDbfs <= -0.2f,
                )
            }
        }
    }

    @Test
    fun hapticStatusResolver_reportsTruthfulStatusFromPermissionAndHardware() {
        assertEquals(
            HorusHapticRuntimeStatus.DISABLED,
            HorusHapticStatusResolver.resolve(
                intensity = HorusHapticIntensity.OFF,
                permissionGranted = true,
                hasVibratorHardware = true,
            ),
        )
        assertEquals(
            HorusHapticRuntimeStatus.UNAVAILABLE_PERMISSION_NOT_DECLARED,
            HorusHapticStatusResolver.resolve(
                intensity = HorusHapticIntensity.CLUB,
                permissionGranted = false,
                hasVibratorHardware = true,
            ),
        )
        assertEquals(
            HorusHapticRuntimeStatus.UNAVAILABLE_NO_VIBRATOR,
            HorusHapticStatusResolver.resolve(
                intensity = HorusHapticIntensity.CLUB,
                permissionGranted = true,
                hasVibratorHardware = false,
            ),
        )
        assertEquals(
            HorusHapticRuntimeStatus.ACTIVE,
            HorusHapticStatusResolver.resolve(
                intensity = HorusHapticIntensity.SOFT,
                permissionGranted = true,
                hasVibratorHardware = true,
            ),
        )
    }

    @Test
    fun boostTelemetrySeparation_neverConflatesCumulativeDriveWithRequestedOrAppliedGain() {
        val separated = HorusBoostTelemetrySeparator.separate(
            boostEnabled = true,
            requestedCurveGainDb = 12.0f,
            horusPcmActive = false,
            horusPcmAppliedDb = 0.0f,
            sessionReadBackGainMb = 4500, // cumulative drive stored in legacy mB slot under GENESIS_DP
            fallbackEffectiveDb = 12.0f,
            isGenesisDpActive = true,
            genesisCumulativeDriveDb = 45.0f,
            genesisInGainReadbackDb = 8.0f,
        )
        assertEquals(12.0f, separated.requestedGainDb, 0.01f)
        // Must report actual Stage-1 input gain (8.0 dB), NOT saturated 30.0 dB from 4500 mB cumulative drive
        assertEquals(8.0f, separated.appliedGainDb, 0.01f)
        assertEquals(45.0f, separated.preLimiterCumulativeDriveDb ?: -1f, 0.01f)

        val disabled = HorusBoostTelemetrySeparator.separate(
            boostEnabled = false,
            requestedCurveGainDb = 20.0f,
            horusPcmActive = false,
            horusPcmAppliedDb = 12.0f,
            sessionReadBackGainMb = 1850,
            fallbackEffectiveDb = 18.0f,
            isGenesisDpActive = true,
            genesisCumulativeDriveDb = 79.9f,
            genesisInGainReadbackDb = 20.0f,
        )
        assertEquals(0.0f, disabled.requestedGainDb, 0.01f)
        assertEquals(0.0f, disabled.appliedGainDb, 0.01f)
        assertNull(disabled.preLimiterCumulativeDriveDb)
    }

    @Test
    fun genesisDpPlanner_sanitizesNonFiniteInputsWithoutNaNPropagation() {
        val plan = HorusGenesisDpPlanner.buildPlan(
            HorusGenesisMasteringConfig(
                boostIndex = 500,
                loudnessDensity = Float.NaN,
                djPunch = Float.POSITIVE_INFINITY,
                preampDb = Float.NEGATIVE_INFINITY,
            ),
            vocalProb = Float.NaN,
        )
        assertTrue(plan.inputGainDb.isFinite())
        assertTrue(plan.totalCumulativeDriveDb.isFinite())
        assertTrue(plan.preEqBandsDb.all { it.isFinite() })
        assertTrue(plan.postEqBandsDb.all { it.isFinite() })
        assertTrue(plan.mbcBands.all { it.preGainDb.isFinite() && it.postGainDb.isFinite() && it.thresholdDb.isFinite() })
        assertEquals(0.0f, plan.limiter.postGainDb, 0.0001f)
    }
}
