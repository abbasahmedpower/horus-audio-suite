package com.horus.audiocompanion.audio.boost

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HorusBoostStatusMapperTest {

    @Test
    fun mapper_neverReturnsBareUnsupportedAndExplainsDualPathTruth() {
        // 1. Idle with boost ON & no active session -> WAITING / IDLE, not UNSUPPORTED
        val idleOn = HorusBoostStatusMapper.map(
            boostEnabled = true,
            requestedGainDb = 12.0f,
            horusPcmActive = false,
            effectStatus = AudioEffectStatus.UNSUPPORTED,
            hasActiveThirdPartySession = false,
        )
        assertEquals(BoostPrimaryPath.IDLE, idleOn.primaryPath)
        assertFalse(idleOn.headlineEn.contains("UNSUPPORTED"))
        assertFalse(idleOn.headlineAr.contains("UNSUPPORTED"))

        // 2. Active HORUS PCM playback -> HORUS DSP Active even if OS AudioEffect is unsupported
        val pcmActive = HorusBoostStatusMapper.map(
            boostEnabled = true,
            requestedGainDb = 18.0f,
            horusPcmActive = true,
            effectStatus = AudioEffectStatus.UNSUPPORTED,
            hasActiveThirdPartySession = false,
        )
        assertEquals(BoostPrimaryPath.HORUS_PCM, pcmActive.primaryPath)
        assertEquals(18.0f, pcmActive.effectiveDb, 1e-4f)
        assertTrue(pcmActive.headlineEn.contains("HORUS DSP Active"))

        // 3. Active third-party session refused by OEM -> clear Arabic/English explanation
        val blocked = HorusBoostStatusMapper.map(
            boostEnabled = true,
            requestedGainDb = 10.0f,
            horusPcmActive = false,
            effectStatus = AudioEffectStatus.UNSUPPORTED,
            hasActiveThirdPartySession = true,
        )
        assertEquals(BoostPrimaryPath.BLOCKED, blocked.primaryPath)
        assertEquals("System refused AudioEffect", blocked.headlineEn)
        assertFalse(blocked.headlineEn == "UNSUPPORTED")

        // 4. Boost OFF -> always +0.0 dB effective
        val off = HorusBoostStatusMapper.map(
            boostEnabled = false,
            requestedGainDb = 24.0f,
            horusPcmActive = true,
            effectStatus = AudioEffectStatus.ENABLED,
            hasActiveThirdPartySession = false,
        )
        assertEquals(0.0f, off.effectiveDb, 1e-4f)
    }
}
