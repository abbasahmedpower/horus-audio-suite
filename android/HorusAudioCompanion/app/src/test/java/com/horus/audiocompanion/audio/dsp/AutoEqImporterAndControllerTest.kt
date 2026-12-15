package com.horus.audiocompanion.audio.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoEqImporterAndControllerTest {

    private val sampleParametricEq = """
        Preamp: -4.5 dB
        Filter 1: ON PK Fc 31 Hz Gain 2.0 dB Q 1.41
        Filter 2: ON PK Fc 62 Hz Gain 1.5 dB Q 1.41
        Filter 3: ON PK Fc 125 Hz Gain -1.0 dB Q 1.41
        Filter 4: ON PK Fc 250 Hz Gain 0.0 dB Q 1.41
        Filter 5: ON PK Fc 500 Hz Gain 0.5 dB Q 1.41
        Filter 6: ON PK Fc 1000 Hz Gain 2.0 dB Q 1.41
        Filter 7: ON PK Fc 2000 Hz Gain 1.0 dB Q 1.41
        Filter 8: ON PK Fc 4000 Hz Gain -2.0 dB Q 1.41
        Filter 9: ON PK Fc 8000 Hz Gain -3.0 dB Q 1.41
        Filter 10: ON PK Fc 16000 Hz Gain 0.0 dB Q 1.41
    """.trimIndent()

    @Test
    fun testParametricEqImporterParsing() {
        val profile = ParametricEqImporter.parse(
            rawText = sampleParametricEq,
            profileName = "Test Buds AutoEQ",
            matchDeviceName = "Test Buds",
        )
        assertNotNull(profile)
        assertEquals("Test Buds AutoEQ", profile!!.displayName)
        assertEquals(-4.5f, profile.preampDb, 0.01f)
        assertEquals(10, profile.bands10Db.size)
        assertEquals(2.0f, profile.bands10Db[0], 0.01f)
        assertEquals(1.5f, profile.bands10Db[1], 0.01f)
        assertEquals(-1.0f, profile.bands10Db[2], 0.01f)
        assertEquals(-3.0f, profile.bands10Db[8], 0.01f)
    }

    @Test
    fun testControllerDisconnectResetsToFlatZeroDb() {
        var appliedPreamp = 99f
        var appliedBands = FloatArray(10) { 99f }
        var resetCount = 0

        val controller = AutoEqConnectionController(
            catalogProfiles = emptyList(),
            onApplyEq = { preamp, bands ->
                appliedPreamp = preamp
                appliedBands = bands
            },
            onResetFlat = {
                resetCount++
                appliedPreamp = 0f
                appliedBands = FloatArray(10) { 0f }
            },
        )

        val profile = ParametricEqImporter.parse(sampleParametricEq, "My Headset", "My Headset")!!
        controller.registerImportedProfile(profile, applyImmediately = true)

        assertEquals(-4.5f, appliedPreamp, 0.01f)
        assertEquals(profile, controller.state.value.activeProfile)

        // Disconnect Bluetooth -> R-10 safety requires instant reset to flat 0 dB
        controller.onHeadsetConnectionChanged(connected = false, deviceName = "My Headset")

        assertEquals(1, resetCount)
        assertEquals(0f, appliedPreamp, 0.01f)
        assertNull(controller.state.value.activeProfile)
        assertNull(controller.state.value.connectedDeviceName)
        assertTrue(controller.state.value.statusMessage?.contains("reset to flat") == true)
    }
}
