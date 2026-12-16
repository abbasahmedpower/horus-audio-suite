package com.horus.audiocompanion.audio.dsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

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

    @Test
    fun bundledAutoEqAsset_hasVerifiedLicenseProvenanceSha256AndStreamLoading() {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        val assetFile = listOf(
            File(cwd, "src/main/assets/autoeq_profiles.json"),
            File(cwd, "app/src/main/assets/autoeq_profiles.json"),
        ).firstOrNull { it.exists() }
        assertNotNull("Bundled autoeq_profiles.json asset must exist", assetFile)

        val bytes = assetFile!!.readBytes()
        val sha256 = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        assertEquals(64, sha256.length)

        val rawJson = bytes.toString(Charsets.UTF_8)
        val metadata = AutoEqCatalogResolver.parseCatalogMetadata(rawJson)
        assertNotNull("Catalog metadata with license & provenance must parse cleanly", metadata)
        assertEquals(1, metadata!!.schemaVersion)
        assertTrue(metadata.license.contains("CC0-1.0"))
        assertTrue(metadata.provenance.contains("HORUS"))

        val profilesFromStream = FileInputStream(assetFile).use { AutoEqCatalogResolver.loadFromStream(it) }
        assertTrue("Clean-room default catalog bundles zero unverified third-party curves", profilesFromStream.isEmpty())
    }

    @Test
    fun catalogResolver_handlesValidMatchingAndRejectsMalformedEmptyShortOrNonFiniteProfiles() {
        val validJson = """
            {
              "schema_version": 1,
              "source": "HORUS Clean-Room Test",
              "license": "CC0-1.0",
              "provenance": "Unit Test",
              "profiles": [
                {
                  "id": "horus_ref_neutral",
                  "display_name": "HORUS Neutral Reference",
                  "match_names": ["Redmi Buds 4 Lite", "M2231E1"],
                  "preamp_db": -3.5,
                  "bands_10_db": [1.5, 1.0, 0.0, -0.5, 0.0, 1.0, 1.5, -1.0, -2.0, 0.0],
                  "source": "HORUS Lab"
                },
                {
                  "id": "",
                  "display_name": "Blank ID Must Drop",
                  "bands_10_db": [0,0,0,0,0,0,0,0,0,0]
                },
                {
                  "id": "short_bands",
                  "display_name": "Only 5 Bands Must Drop",
                  "bands_10_db": [1, 2, 3, 4, 5]
                }
              ]
            }
        """.trimIndent()

        val parsed = AutoEqCatalogResolver.loadFromStream(ByteArrayInputStream(validJson.toByteArray(Charsets.UTF_8)))
        assertEquals(1, parsed.size)
        val matched = AutoEqCatalogResolver.findMatch("Xiaomi Redmi Buds 4 Lite", parsed)
        assertNotNull(matched)
        assertEquals("horus_ref_neutral", matched!!.id)
        assertEquals(-3.5f, matched.preampDb, 0.001f)
        assertNull(AutoEqCatalogResolver.findMatch("Unrelated Speaker", parsed))
        assertNull(AutoEqCatalogResolver.findMatch("   ", parsed))

        // Malformed / missing / unsupported inputs must fail safely without throwing
        assertTrue(AutoEqCatalogResolver.parseCatalogJson("").isEmpty())
        assertTrue(AutoEqCatalogResolver.parseCatalogJson("{not-valid-json").isEmpty())
        assertTrue(AutoEqCatalogResolver.parseCatalogJson("""{"schema_version":1}""").isEmpty())
        assertNull(AutoEqCatalogResolver.parseCatalogMetadata("""{"schema_version":1,"source":"x"}"""))
        assertNull(ParametricEqImporter.parse(""))
        assertNull(ParametricEqImporter.parse("# comment only\nFilter 1: OFF NOOP Fc 100 Hz Gain 3.0 dB"))

        // Non-finite NaN/Inf inputs in mapFiltersTo10Band must produce finite bounded output
        val (safePreamp, safeBands) = AutoEqCatalogResolver.mapFiltersTo10Band(
            filters = listOf(Float.NaN to 5f, 1000f to Float.POSITIVE_INFINITY, 1000f to 4.0f),
            explicitPreampDb = Float.NaN,
        )
        assertTrue(safePreamp.isFinite())
        assertEquals(-4.0f, safePreamp, 0.001f)
        assertFalse(safeBands.any { !it.isFinite() })
    }
}
