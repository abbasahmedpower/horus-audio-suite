package com.horus.audiocompanion.bluetooth

import com.horus.audiocompanion.media.iptv.HorusMiniJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Strangler Fig Phase 1 characterization tests.
 * These tests describe existing behavior before earbuds-core is introduced.
 */
class EarbudsPhase1CharacterizationTest {
    @Test
    fun monitorMacMasking_preservesOnlyLastTwoOctets() {
        assertEquals("XX:XX:XX:XX:6B:DE", BluetoothMacMasker.mask("54:2F:04:EC:6B:DE"))
        assertEquals("XX:XX:XX:XX:6B:DE", BluetoothMacMasker.mask("54-2f-04-ec-6b-de"))
        assertEquals("NONE", BluetoothMacMasker.mask(null))
        assertEquals("REDACTED_MAC", BluetoothMacMasker.mask("not-a-mac"))
    }

    @Test
    fun fastPairBattery_0x7fIsUnavailableAndNeverZero() {
        val decoded = FastPairDecoder.decodeBatteryByte(0x7F)
        assertFalse(decoded.isAvailable)
        assertNull(decoded.levelPercent)
        assertEquals(FastPairParseStatus.UNKNOWN_VALUE, FastPairDecoder.decode(byteArrayOf(0x00, 0x33, 0x7F, 0x7F, 0x7F)).status)
    }

    @Test
    fun identityResolution_unknownDeviceUsesGenericFallback() {
        val identity = EarbudsIdentityResolver(emptyList()).resolve("Uncatalogued Headset")
        assertEquals(IdentificationStage.UNKNOWN_FALLBACK, identity.stage)
        assertEquals(EarbudsArtworkKind.GENERIC_FALLBACK, identity.artworkKind)
        assertEquals("Uncatalogued Headset", identity.displayName)
        assertFalse(identity.isCatalogMatch)
        assertNull(identity.modelId)
        assertEquals(EarbudsImageSource.OFFLINE_FALLBACK, EarbudsImageResolver.resolveOffline(identity).source)
    }

    @Test
    fun redmiCapabilities_keepCaseBatteryConditionalAndFirmwareReadOnly() {
        val root = locateRepositoryRoot()
        val parsed = HorusMiniJson.parse(File(root, "devices/redmi/redmi_buds_4_lite/capabilities.json").readText()) as Map<*, *>
        val caps = parsed["capabilities"] as Map<*, *>
        assertEquals("EXPERIMENTAL", (caps["case_battery"] as Map<*, *>)["state"])
        assertEquals("UNSUPPORTED", (caps["firmware_version"] as Map<*, *>)["state"])
        assertEquals("UNSUPPORTED", (caps["vendor_ota_update"] as Map<*, *>)["state"])
    }

    private fun locateRepositoryRoot(): File {
        var current: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (current != null) {
            if (File(current, "devices/redmi/redmi_buds_4_lite/capabilities.json").exists()) return current
            current = current.parentFile
        }
        error("Repository root not found")
    }
}
