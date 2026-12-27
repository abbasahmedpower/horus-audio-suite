package com.horus.audiocompanion.audio.dsp

import com.horus.audiocompanion.data.HorusPersistenceCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HorusPhase5Slice1ContractTest {
    @Test
    fun newDefaultsArePureStudioAndUnchainedIsCold() {
        val config = HorusGenesisMasteringConfig()

        assertEquals(HorusExplicitAudioMode.PURE_STUDIO, config.explicitMode)
        assertEquals(0, config.boostIndex)
        assertFalse(config.unleashedOverride)
        assertFalse(config.unchainedOptIn)
        assertFalse(config.unchainedArmed)
        assertEquals(0.0f, HorusGenesisDpPlanner.buildPlan(config).limiter.postGainDb, 0.0001f)
    }

    @Test
    fun threeModeContractAllowsOnlyExplicitModes() {
        assertEquals(
            listOf(HorusExplicitAudioMode.PURE_STUDIO, HorusExplicitAudioMode.AI_GUARDED, HorusExplicitAudioMode.RAW_DRIVE),
            HorusExplicitAudioMode.entries,
        )
    }

    @Test
    fun optInAndArmedAreIndependentAndArmingRequiresOptIn() {
        val base = HorusGenesisMasteringConfig(explicitMode = HorusExplicitAudioMode.RAW_DRIVE)
        assertFalse(HorusExplicitAudioModePolicy.arm(base).unchainedArmed)

        val optedIn = base.copy(unchainedOptIn = true)
        val armed = HorusExplicitAudioModePolicy.arm(optedIn)
        assertTrue(armed.unchainedOptIn)
        assertTrue(armed.unchainedArmed)

        val routeChanged = HorusExplicitAudioModePolicy.disarmForRouteChange(armed)
        assertTrue(routeChanged.unchainedOptIn)
        assertFalse(routeChanged.unchainedArmed)
    }

    @Test
    fun processDeathRestoresOptInButNeverRestoresArmedState() {
        val armed = HorusGenesisMasteringConfig(
            explicitMode = HorusExplicitAudioMode.AI_GUARDED,
            unchainedOptIn = true,
            unchainedArmed = true,
        )
        val encoded = HorusPersistenceCodec.encodeGenesisConfig(armed)
        assertTrue(encoded.contains("unchainedOptIn=true"))
        assertTrue(encoded.contains("unchainedArmed=true"))

        val restored = HorusPersistenceCodec.decodeGenesisConfig(encoded)
        assertTrue(restored.unchainedOptIn)
        assertFalse(restored.unchainedArmed)
        assertEquals(HorusExplicitAudioMode.AI_GUARDED, restored.explicitMode)
    }

    @Test
    fun malformedModeAndUnchainedValuesFallBackSafely() {
        val restored = HorusPersistenceCodec.decodeGenesisConfig(
            "mode=NOT_A_MODE|unchainedOptIn=not-bool|unchainedArmed=true|unleashed=true",
        )
        assertEquals(HorusExplicitAudioMode.PURE_STUDIO, restored.explicitMode)
        assertFalse(restored.unchainedOptIn)
        assertFalse(restored.unchainedArmed)
        assertFalse(restored.unleashedOverride)
    }
}
