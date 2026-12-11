package com.horus.audiocompanion.bluetooth

import com.horus.audiocompanion.media.iptv.HorusMiniJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Wp4EarbudsIdentityAndCapabilitiesTest {
    private fun resolveRepoRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "devices/redmi/redmi_buds_4_lite/capabilities.json").exists()) return dir
            dir = dir.parentFile
        }
        error("Could not locate repository root")
    }

    @Test
    fun macMasker_masksPrefixAndRejectsInvalidMacs() {
        assertEquals("XX:XX:XX:XX:6B:DE", BluetoothMacMasker.mask("54:2F:04:EC:6B:DE"))
        assertEquals("XX:XX:XX:XX:6B:DE", BluetoothMacMasker.mask("54-2f-04-ec-6b-de"))
        assertEquals("NONE", BluetoothMacMasker.mask(null))
        assertEquals("REDACTED_MAC", BluetoothMacMasker.mask("invalid"))
    }

    @Test
    fun batteryFormatter_neverReturnsZeroForNullOrInvalidValues() {
        assertEquals("Not exposed by this device", EarbudsBatteryFormatter.formatPercentOrUnavailable(null, "Not exposed by this device"))
        assertEquals("Not exposed by this device", EarbudsBatteryFormatter.formatPercentOrUnavailable(-1, "Not exposed by this device"))
        assertEquals("Not exposed by this device", EarbudsBatteryFormatter.formatPercentOrUnavailable(101, "Not exposed by this device"))
        assertEquals("85%", EarbudsBatteryFormatter.formatPercentOrUnavailable(85, "Not exposed by this device"))
    }

    @Test
    fun redmiCapabilityRegistry_listsAllWp4FieldsWithSourcesAndEvidence() {
        val root = resolveRepoRoot()
        val capFile = File(root, "devices/redmi/redmi_buds_4_lite/capabilities.json")
        val parsed = HorusMiniJson.parse(capFile.readText()) as Map<*, *>
        val caps = parsed["capabilities"] as Map<*, *>

        val requiredFields = listOf(
            "left_battery",
            "right_battery",
            "case_battery",
            "charging_state",
            "active_codec",
            "firmware_version",
            "mac_address",
            "charge_cycle_count",
        )
        for (field in requiredFields) {
            val entry = caps[field] as? Map<*, *>
            assertNotNull("Missing capability field $field", entry)
            val evidence = entry!!["evidence"] as? Map<*, *>
            assertNotNull("Missing evidence for $field", evidence)
            val evidenceFile = evidence!!["evidence_file"]?.toString().orEmpty()
            assertTrue("Missing evidence_file for $field", evidenceFile.isNotBlank())
            val telemetrySource = evidence["telemetry_source"]?.toString().orEmpty()
            assertTrue("Missing telemetry_source for $field", telemetrySource.isNotBlank())
        }

        val cycles = caps["charge_cycle_count"] as Map<*, *>
        assertEquals("UNSUPPORTED", cycles["state"])
    }

    @Test
    fun sanitizedTrafficFixture_containsNoRawMacAddresses() {
        val root = resolveRepoRoot()
        val fixture = File(root, "tests/fixtures/sanitized_traffic_log.txt")
        assertTrue("Missing sanitized_traffic_log.txt", fixture.exists())
        val content = fixture.readText()
        val rawMacRegex = Regex("""(?i)\b(?!XX:XX)[0-9a-f]{2}(?::[0-9a-f]{2}){5}\b""")
        assertFalse("Found unmasked MAC in sanitized fixture", rawMacRegex.containsMatchIn(content))
    }
}
