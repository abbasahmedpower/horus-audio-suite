package com.horus.audiocompanion.data

import com.horus.audiocompanion.ai.HorusAudioEnhancementMode
import com.horus.audiocompanion.audio.dsp.HorusBassMode
import com.horus.audiocompanion.audio.dsp.HorusGenesisMasteringConfig
import com.horus.audiocompanion.audio.dsp.HorusHapticIntensity
import com.horus.audiocompanion.audio.dsp.HorusMasteringEngineMode
import com.horus.audiocompanion.audio.dsp.HorusMasteringRouteProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class HorusPersistenceIntegrityTest {

    @Test
    fun resolveSavedBoostIndex_preservesExact0To1000PrecisionAndMigratesLegacyPercent() {
        // Exact precision preserved (96 stays 96, 345 stays 345 — no 10x truncation)
        assertEquals(96, HorusPersistenceCodec.resolveSavedBoostIndex(savedIndex = 96, legacyPercent = 9))
        assertEquals(345, HorusPersistenceCodec.resolveSavedBoostIndex(savedIndex = 345, legacyPercent = 34))
        assertEquals(0, HorusPersistenceCodec.resolveSavedBoostIndex(savedIndex = 0, legacyPercent = 50))

        // Migration from legacy 0..100 percent when savedIndex is null (old DataStore schema)
        assertEquals(340, HorusPersistenceCodec.resolveSavedBoostIndex(savedIndex = null, legacyPercent = 34))
        assertEquals(1000, HorusPersistenceCodec.resolveSavedBoostIndex(savedIndex = null, legacyPercent = 100))
        assertEquals(0, HorusPersistenceCodec.resolveSavedBoostIndex(savedIndex = null, legacyPercent = null))

        // Out-of-range clamping
        assertEquals(0, HorusPersistenceCodec.resolveSavedBoostIndex(savedIndex = -50, legacyPercent = 10))
        assertEquals(1000, HorusPersistenceCodec.resolveSavedBoostIndex(savedIndex = 5000, legacyPercent = 10))
        assertEquals(1000, HorusPersistenceCodec.resolveSavedBoostIndex(savedIndex = null, legacyPercent = 999))
    }

    @Test
    fun genesisConfigCodec_roundTripsAllUserFieldsAcrossProcessDeath() {
        val original = HorusGenesisMasteringConfig(
            routeProfile = HorusMasteringRouteProfile.SUBWOOFER_PA_DJ,
            engineMode = HorusMasteringEngineMode.CLEAN_STUDIO,
            djPunch = 0.42f,
            loudnessDensity = 0.88f,
            bassManagementEnabled = false,
            dynamicEqEnabled = false,
            aiVocalPresenceEnabled = false,
            autoMaxSystemVolume = true,
            unleashedOverride = false,
            bassMode = HorusBassMode.CLEAN_WARM,
            smartBassLimiterEnabled = false,
            hapticIntensity = HorusHapticIntensity.CLUB,
        )
        val encoded = HorusPersistenceCodec.encodeGenesisConfig(original)
        val decoded = HorusPersistenceCodec.decodeGenesisConfig(encoded)

        assertEquals(original.routeProfile, decoded.routeProfile)
        assertEquals(original.engineMode, decoded.engineMode)
        assertEquals(original.djPunch, decoded.djPunch, 0.001f)
        assertEquals(original.loudnessDensity, decoded.loudnessDensity, 0.001f)
        assertFalse(decoded.bassManagementEnabled)
        assertFalse(decoded.dynamicEqEnabled)
        assertFalse(decoded.aiVocalPresenceEnabled)
        assertTrue(decoded.autoMaxSystemVolume)
        assertFalse(decoded.unleashedOverride)
        assertEquals(original.bassMode, decoded.bassMode)
        assertFalse(decoded.smartBassLimiterEnabled)
        assertEquals(original.hapticIntensity, decoded.hapticIntensity)
    }

    @Test
    fun genesisConfigCodec_handlesCorruptedNullAndNonFiniteValuesSafely() {
        val defaultCfg = HorusGenesisMasteringConfig()
        assertEquals(defaultCfg, HorusPersistenceCodec.decodeGenesisConfig(null))
        assertEquals(defaultCfg, HorusPersistenceCodec.decodeGenesisConfig(""))
        assertEquals(defaultCfg, HorusPersistenceCodec.decodeGenesisConfig("not-a-valid-payload|garbage"))

        val malformed = "route=UNKNOWN_ROUTE|engine=BOGUS|punch=NaN|density=Infinity|bassMode=NOPE|haptic=INVALID"
        val recovered = HorusPersistenceCodec.decodeGenesisConfig(malformed)
        assertEquals(defaultCfg.routeProfile, recovered.routeProfile)
        assertEquals(defaultCfg.engineMode, recovered.engineMode)
        assertEquals(defaultCfg.djPunch, recovered.djPunch, 0.001f)
        assertEquals(defaultCfg.loudnessDensity, recovered.loudnessDensity, 0.001f)
        assertEquals(defaultCfg.bassMode, recovered.bassMode)
        assertEquals(defaultCfg.hapticIntensity, recovered.hapticIntensity)
    }

    @Test
    fun enhancementModeCodec_roundTripsAndFallsBackOnUnknown() {
        assertEquals(
            HorusAudioEnhancementMode.VOICE_CLARITY,
            HorusPersistenceCodec.decodeEnhancementMode(HorusAudioEnhancementMode.VOICE_CLARITY.name),
        )
        assertEquals(
            HorusAudioEnhancementMode.STANDARD_DSP,
            HorusPersistenceCodec.decodeEnhancementMode("CORRUPTED_MODE"),
        )
        assertEquals(
            HorusAudioEnhancementMode.STANDARD_DSP,
            HorusPersistenceCodec.decodeEnhancementMode(null),
        )
    }

    @Test
    fun genesisConfigCodec_isLocaleIndependentUnderArabicLocale() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale("ar", "EG"))
            val original = HorusGenesisMasteringConfig(
                djPunch = 0.42f,
                loudnessDensity = 0.88f,
            )
            val encoded = HorusPersistenceCodec.encodeGenesisConfig(original)
            assertFalse("Encoded float must not use comma decimal separator: $encoded", encoded.contains(","))
            val decoded = HorusPersistenceCodec.decodeGenesisConfig(encoded)
            assertEquals(0.42f, decoded.djPunch, 0.001f)
            assertEquals(0.88f, decoded.loudnessDensity, 0.001f)
        } finally {
            Locale.setDefault(previous)
        }
    }
}
