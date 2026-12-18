package com.horus.audiocompanion.bluetooth

import com.horus.audiocompanion.capability.CapabilityAccessMode
import com.horus.audiocompanion.capability.DeviceCapabilityPackParser
import com.horus.audiocompanion.media.iptv.HorusMiniJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Fixture-based tests covering Tasks 1–7:
 * 1. Device pack capability registry JSON (READABLE / WRITABLE / UNSUPPORTED / UNKNOWN + evidence files)
 * 2. 4-stage identification pipeline (Fast Pair ID -> Catalog -> Name/OUI heuristics -> Unknown fallback)
 * 3. Bundled icon priority + licensed/permitted online image validation + offline fallback
 * 4. Real Redmi Buds 4 Lite & Fast Pair spec fixtures (L/R/Case, 0x7F unavailable, LTV 0x3 lid-open vs 0x4 silent)
 * 5. Read-only firmware version lookup + offline manual binary triage (entropy, header magic, printable strings)
 * 6. Per-device saved audio profile codec (EQ, preamp, boost cap, advisory codec preference)
 * 7. Truthful Bluetooth A2DP codec assessment (never claims to force unsupported LDAC/aptX)
 */
class EarbudsIntelligenceAndFixturesTest {

    private fun repoRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val candidates = listOf(cwd, cwd.parentFile, cwd.parentFile?.parentFile, cwd.parentFile?.parentFile?.parentFile)
        return candidates.firstOrNull { it != null && File(it, "tests/fixtures/ble_earbuds_captures.json").exists() }
            ?: error("Could not locate repository root from ${cwd.absolutePath}")
    }

    @Test
    fun fixtures_realAndSpecFastPairCapturesDecodeCaseAndLidEventsTruthfully() {
        val fixtureFile = File(repoRoot(), "tests/fixtures/ble_earbuds_captures.json")
        assertTrue("Fixture file must exist", fixtureFile.exists())
        val root = HorusMiniJson.parse(fixtureFile.readText(Charsets.UTF_8)) as Map<*, *>
        val captures = root["captures"] as List<*>
        assertTrue(captures.size >= 5)

        for (item in captures) {
            val obj = item as Map<*, *>
            val source = obj["telemetry_source"].toString()
            if (source != "FAST_PAIR_ADVERTISEMENT") continue
            val id = obj["id"].toString()
            val hex = obj["raw_hex"].toString()
            val bytes = hex.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.map { it.toInt(16).toByte() }.toByteArray()
            val exp = obj["expected"] as Map<*, *>

            val decoded = FastPairDecoder.decode(bytes)
            assertEquals("Status mismatch for $id", exp["status"], decoded.status.name)
            assertEquals("Left mismatch for $id", (exp["left_percent"] as? Number)?.toInt(), decoded.left?.levelPercent)
            assertEquals("Right mismatch for $id", (exp["right_percent"] as? Number)?.toInt(), decoded.right?.levelPercent)
            assertEquals("Case mismatch for $id", (exp["case_percent"] as? Number)?.toInt(), decoded.caseSlot?.levelPercent)
            assertEquals("showBatteryUi mismatch for $id", exp["show_battery_ui"], decoded.showBatteryUi)
            assertEquals("lidEvent mismatch for $id", exp["lid_event"], decoded.lidEvent.name)
        }
    }

    @Test
    fun identificationPipeline_fourStagesWithConfidenceScoresAndOuiFallback() {
        val catalogFile = File(repoRoot(), "android/HorusAudioCompanion/app/src/main/assets/earbuds_catalog.json")
        val parsed = EarbudsCatalogParser.parse(catalogFile.readText(Charsets.UTF_8))
        assertEquals(0, parsed.rejectedInvalidCount)
        val resolver = EarbudsIdentityResolver(parsed.entries)

        // Stage 1: Fast Pair 24-bit Model ID (0.98)
        val fp = resolver.resolve(bluetoothName = null, fastPairModelIdHex = "08c750")
        assertTrue(fp.isCatalogMatch)
        assertEquals("M2231E1", fp.modelId)
        assertEquals(IdentificationStage.FAST_PAIR_MODEL_ID, fp.stage)
        assertEquals(0.98f, fp.confidenceScore, 0.001f)
        assertEquals(TelemetrySource.FAST_PAIR_ADVERTISEMENT, fp.telemetrySource)
        assertEquals(EarbudsImageSource.BUNDLED_VECTOR, EarbudsImageResolver.resolveOffline(fp).source)

        // Stage 2: Exact Bluetooth name + Xiaomi VID (0.90)
        val exact = resolver.resolve(bluetoothName = "Redmi Buds 4 Lite", manufacturerIds = setOf(0x038F))
        assertTrue(exact.isCatalogMatch)
        assertEquals(IdentificationStage.CATALOG_EXACT_NAME, exact.stage)
        assertEquals(0.90f, exact.confidenceScore, 0.001f)

        // Stage 3: IEEE MAC OUI heuristic fallback (never guesses modelId, generic fallback icon)
        val oui = resolver.resolve(bluetoothName = "Unlisted Earbuds", macAddress = "28:6C:07:AA:BB:CC")
        assertFalse(oui.isCatalogMatch)
        assertNull(oui.modelId)
        assertEquals("Xiaomi", oui.brand)
        assertEquals("Xiaomi", oui.ouiVendor)
        assertEquals(IdentificationStage.NAME_OR_OUI_HEURISTIC, oui.stage)
        assertEquals(0.55f, oui.confidenceScore, 0.001f)
        assertEquals(EarbudsImageSource.OFFLINE_FALLBACK, EarbudsImageResolver.resolveOffline(oui).source)

        // Stage 4: Completely unknown device -> 0.10 confidence, UNKNOWN source
        val unknown = resolver.resolve(bluetoothName = "NoName Audio", macAddress = "02:11:22:33:44:55")
        assertFalse(unknown.isCatalogMatch)
        assertNull(unknown.modelId)
        assertEquals(IdentificationStage.UNKNOWN_FALLBACK, unknown.stage)
        assertEquals(0.10f, unknown.confidenceScore, 0.001f)
        assertEquals(TelemetrySource.UNKNOWN, unknown.telemetrySource)

        // Image policy rejects unpermitted or non-HTTPS URLs
        assertFalse(EarbudsImageResolver.isPermittedOnlineImage("http://example.com/img.png", "CC-BY-4.0"))
        assertFalse(EarbudsImageResolver.isPermittedOnlineImage("https://example.com/img.png", ""))
        assertTrue(EarbudsImageResolver.isPermittedOnlineImage("https://example.com/img.png", "CC-BY-4.0"))
    }

    @Test
    fun capabilityRegistryJson_parsesAccessModesAndFallsBackToUnknownForUnlistedModels() {
        val regFile = File(repoRoot(), "android/HorusAudioCompanion/app/src/main/assets/device_capabilities_registry.json")
        val packs = DeviceCapabilityPackParser.parse(regFile.readText(Charsets.UTF_8))
        val redmiCaps = DeviceCapabilityPackParser.capabilitiesForModel(packs, "M2231E1")

        val byId = redmiCaps.associateBy { it.capabilityId }
        assertEquals(CapabilityAccessMode.READABLE, byId["passive_fast_pair_battery"]?.accessMode)
        assertEquals(TelemetrySource.FAST_PAIR_ADVERTISEMENT, byId["passive_fast_pair_battery"]?.telemetrySource)
        assertEquals(CapabilityAccessMode.UNSUPPORTED, byId["gatt_battery_service_0x180f"]?.accessMode)
        assertEquals(CapabilityAccessMode.UNSUPPORTED, byId["charge_cycle_count"]?.accessMode)
        assertEquals(CapabilityAccessMode.UNKNOWN, byId["native_touch_remapping"]?.accessMode)
        assertEquals(CapabilityAccessMode.UNSUPPORTED, byId["vendor_ota_update"]?.accessMode)

        // Unknown model gets safe all-UNKNOWN + OTA-UNSUPPORTED fallback
        val unknownCaps = DeviceCapabilityPackParser.capabilitiesForModel(packs, "UNKNOWN-999")
        assertTrue(unknownCaps.any { it.capabilityId == "battery_telemetry" && it.accessMode == CapabilityAccessMode.UNKNOWN })
        assertTrue(unknownCaps.any { it.capabilityId == "vendor_ota_update" && it.accessMode == CapabilityAccessMode.UNSUPPORTED })
    }

    @Test
    fun firmwareCheckAndOfflineTriage_readOnlyStringsAndVersionComparison() {
        val analyzer = FirmwareAnalyzer(
            blePort = object : ReadOnlyBlePort {
                override suspend fun readCharacteristic(serviceUuid: UUID, characteristicUuid: UUID): Result<ByteArray> =
                    Result.failure(UnsupportedOperationException("offline"))
            },
        )

        // 1) Unexposed installed firmware version (Redmi Buds 4 Lite GATT DIS absent)
        val unexposed = analyzer.checkForVendorUpdate(
            installedVersion = null,
            installedSource = TelemetrySource.UNKNOWN,
            publishedVersion = "1.2.0",
            vendorSourceUrl = "https://example.com/fw",
        )
        assertEquals(FirmwareUpdateStatus.INSTALLED_VERSION_NOT_EXPOSED, unexposed.status)

        // 2) Update available when GATT DIS exposes older version
        val outdated = analyzer.checkForVendorUpdate(
            installedVersion = "1.7.0",
            installedSource = TelemetrySource.GATT_STANDARD_DIS,
            publishedVersion = "1.8.2",
            vendorSourceUrl = "https://www.bose.com/support",
        )
        assertEquals(FirmwareUpdateStatus.UPDATE_AVAILABLE, outdated.status)

        // 3) Up to date
        val current = analyzer.checkForVendorUpdate(
            installedVersion = "1.8.2",
            installedSource = TelemetrySource.GATT_STANDARD_DIS,
            publishedVersion = "1.8.2",
            vendorSourceUrl = "https://www.bose.com/support",
        )
        assertEquals(FirmwareUpdateStatus.UP_TO_DATE, current.status)

        // 4) Manual offline binary analysis extracts magic, SHA-256, entropy, and printable strings (zero writes)
        val sampleBin = byteArrayOf(0x7F, 0x45, 0x4C, 0x46, 0x00, 0x00) +
            "HORUS_FW_HEADER_V1.0\u0000M2231E1_DSP_TABLE\u0000".toByteArray(Charsets.US_ASCII)
        val triage = analyzer.triageFirmwareImage(sampleBin)
        assertEquals("7F 45 4C 46 00 00 48 4F", triage.headerMagicHex)
        assertEquals(64, triage.sha256Hex.length)
        assertTrue(triage.extractedStrings.any { it.contains("HORUS_FW_HEADER_V1.0") })
        assertTrue(triage.extractedStrings.any { it.contains("M2231E1_DSP_TABLE") })
        assertFalse(triage.likelyEncryptedOrCompressed)
    }

    @Test
    fun perDeviceAudioProfileAndCodecAssessment_roundTripAndHonestNonForcing() {
        val original = PerDeviceAudioProfile(
            deviceKey = "xx:xx:xx:xx:6b:de",
            deviceDisplayName = "Redmi Buds 4 Lite",
            eqPresetName = "VOCAL_CLARITY",
            eqBandsDb = listOf(1.5f, 1.0f, 0.0f, 0.5f, 2.0f, 2.5f, 1.5f, 0.0f, -0.5f, -1.0f),
            preampDb = -2.0f,
            boostCapDb = 18.0f,
            preferredCodec = BluetoothCodecPreference.LDAC,
            updatedEpochMs = 1_796_920_000_000L,
        )
        val encoded = PerDeviceProfileCodec.encodeMap(mapOf("XX:XX:XX:XX:6B:DE" to original))
        val decoded = PerDeviceProfileCodec.decodeMap(encoded)
        val restored = decoded["XX:XX:XX:XX:6B:DE"]
        assertNotNull(restored)
        assertEquals("VOCAL_CLARITY", restored!!.eqPresetName)
        assertEquals(-2.0f, restored.preampDb, 0.01f)
        assertEquals(18.0f, restored.boostCapDb, 0.01f)
        assertEquals(BluetoothCodecPreference.LDAC, restored.preferredCodec)
        assertEquals(10, restored.eqBandsDb.size)

        val extremeProfile = original.copy(boostCapDb = 120.0f).normalized()
        assertEquals(120.0f, extremeProfile.boostCapDb, 0.01f)
        assertEquals(64.0f, PerDeviceAudioProfile(deviceKey = "test", deviceDisplayName = "Test").boostCapDb, 0.01f)

        // Honest codec assessment: requesting LDAC on SBC-only Redmi Buds 4 Lite MUST report UNSUPPORTED_BY_HEADSET_OR_OS
        val assessUnsupported = BluetoothCodecFormatter.assessPreference(
            preferred = BluetoothCodecPreference.LDAC,
            activeCodecName = "SBC",
            selectableCodecs = listOf("SBC"),
        )
        assertEquals(CodecPreferenceOutcome.UNSUPPORTED_BY_HEADSET_OR_OS, assessUnsupported.outcome)
        assertTrue(assessUnsupported.explanation.contains("cannot force", ignoreCase = true))

        // Requesting AAC when active is SBC but OS reports AAC selectable -> tells user to use OS settings
        val assessSelectable = BluetoothCodecFormatter.assessPreference(
            preferred = BluetoothCodecPreference.AAC,
            activeCodecName = "SBC",
            selectableCodecs = listOf("SBC", "AAC"),
        )
        assertEquals(CodecPreferenceOutcome.SELECTABLE_BY_OS_SETTINGS, assessSelectable.outcome)
    }
}
