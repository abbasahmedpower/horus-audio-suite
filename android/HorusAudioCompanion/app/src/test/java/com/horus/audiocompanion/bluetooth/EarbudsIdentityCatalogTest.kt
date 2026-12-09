package com.horus.audiocompanion.bluetooth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class EarbudsIdentityCatalogTest {

    private fun loadBundledCatalogFile(): String {
        val candidates = listOf(
            File("src/main/assets/earbuds_catalog.json"),
            File("app/src/main/assets/earbuds_catalog.json"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("earbuds_catalog.json not found from ${File(".").absolutePath}")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun bundledCatalog_validatesSchemaAndContainsXiaomiRedmiBuds4LiteWithAttribution() {
        val parsed = EarbudsCatalogParser.parse(loadBundledCatalogFile())
        assertEquals(1, parsed.schemaVersion)
        assertEquals(0, parsed.rejectedInvalidCount)
        assertTrue("Catalog must contain at least 3 attributed entries", parsed.entries.size >= 3)

        // Honesty Rule H3: every entry must have model_id, vendor_id, https source_url, and last_verified_date
        parsed.entries.forEach { entry ->
            assertTrue(entry.modelId.isNotBlank())
            assertNotNull(entry.vendorIdInt())
            assertTrue(entry.sourceUrl.startsWith("https://"))
            assertTrue(entry.lastVerifiedDate.matches(Regex("""^\d{4}-\d{2}-\d{2}$""")))
        }

        // Verify Xiaomi Redmi Buds 4 Lite (M2231E1) entry + attribution
        val redmi = parsed.entries.firstOrNull { it.modelId == "M2231E1" }
        assertNotNull("Xiaomi Redmi Buds 4 Lite (M2231E1) must exist in catalog", redmi)
        assertEquals("0x038F", redmi!!.vendorId)
        assertEquals("0x02B0", redmi.sdpVendorId)
        assertEquals("https://www.mi.com/global/product/redmi-buds-4-lite/specs", redmi.sourceUrl)
        assertEquals(EarbudsArtworkKind.REDMI_BUDS_4_LITE, redmi.artworkKind())
    }

    @Test
    fun catalogParser_rejectsEntriesMissingSourceUrlOrUsingUnsafeUrl_honestyRuleH3() {
        val badCatalog = """
            {
              "schema_version": 1,
              "catalog_version": "test",
              "entries": [
                {
                  "model_id": "BAD_NO_SOURCE",
                  "vendor_id": "0x038F",
                  "brand": "Xiaomi",
                  "display_name": "Missing Source Buds",
                  "last_verified_date": "2026-12-09"
                },
                {
                  "model_id": "BAD_JS_SOURCE",
                  "vendor_id": "0x038F",
                  "brand": "Xiaomi",
                  "display_name": "Unsafe URL Buds",
                  "source_url": "javascript:alert(1)",
                  "last_verified_date": "2026-12-09"
                },
                {
                  "model_id": "M2231E1",
                  "vendor_id": "0x038F",
                  "brand": "Xiaomi",
                  "display_name": "Xiaomi Redmi Buds 4 Lite",
                  "exact_bt_names": ["Redmi Buds 4 Lite"],
                  "source_url": "https://www.mi.com/global/product/redmi-buds-4-lite/specs",
                  "last_verified_date": "2026-12-09"
                }
              ]
            }
        """.trimIndent()
        val parsed = EarbudsCatalogParser.parse(badCatalog)
        assertEquals(1, parsed.entries.size)
        assertEquals(2, parsed.rejectedInvalidCount)
        assertEquals("M2231E1", parsed.entries.single().modelId)
    }

    @Test
    fun resolver_matchesRedmiAndFastPairModelId_neverGuessesFromPartialNames_honestyRuleH2() {
        val entries = EarbudsCatalogParser.parse(loadBundledCatalogFile()).entries
        val resolver = EarbudsIdentityResolver(entries)

        // Exact Xiaomi Redmi Buds 4 Lite match with Xiaomi vendor ID 0x038F
        val redmi = resolver.resolve(
            bluetoothName = "Redmi Buds 4 Lite",
            fastPairModelIdHex = null,
            manufacturerIds = setOf(0x038F),
        )
        assertTrue(redmi.isCatalogMatch)
        assertEquals("M2231E1", redmi.modelId)
        assertEquals(EarbudsArtworkKind.REDMI_BUDS_4_LITE, redmi.artworkKind)
        assertTrue(redmi.matchedBy.contains("0x038F"))

        // Documented Fast Pair Model ID 0xCD8256 decoded from bytes CD 82 56
        val fpDecoded = FastPairDecoder.decode(byteArrayOf(0xCD.toByte(), 0x82.toByte(), 0x56.toByte()))
        val bose = resolver.resolve(bluetoothName = null, fastPairModelIdHex = fpDecoded.modelIdHex)
        assertTrue(bose.isCatalogMatch)
        assertEquals("Bose Noise Cancelling Headphones 700", bose.displayName)
        assertEquals("0xCD8256", bose.modelId)

        // Honesty Rule H2: Partial name MUST NOT guess Redmi Buds 4 Lite!
        val partialGuessAttempt = resolver.resolve(
            bluetoothName = "Redmi Buds 4 Pro",
            fastPairModelIdHex = null,
            manufacturerIds = setOf(0x038F),
        )
        assertFalse("Must NOT guess model from partial name match", partialGuessAttempt.isCatalogMatch)
        assertEquals("Redmi Buds 4 Pro", partialGuessAttempt.displayName)
        assertEquals(EarbudsArtworkKind.GENERIC_FALLBACK, partialGuessAttempt.artworkKind)
        assertNull(partialGuessAttempt.modelId)
        assertNull(partialGuessAttempt.sourceUrl)

        // Unknown Bluetooth device -> generic fallback + exact raw BT name only
        val unknown = resolver.resolve(bluetoothName = "inkax-T05")
        assertFalse(unknown.isCatalogMatch)
        assertEquals("inkax-T05", unknown.displayName)
        assertEquals(EarbudsArtworkKind.GENERIC_FALLBACK, unknown.artworkKind)
    }

    @Test
    fun batteryFormatter_neverDisplaysZeroPercentWhenUnread_honestyRuleH1() {
        assertEquals("Not available", EarbudsBatteryFormatter.formatPercentOrUnavailable(null, "Not available"))
        assertEquals("غير متاح", EarbudsBatteryFormatter.formatPercentOrUnavailable(null, "غير متاح"))
        assertEquals("Not available", EarbudsBatteryFormatter.formatPercentOrUnavailable(-1, "Not available"))
        assertEquals("Not available", EarbudsBatteryFormatter.formatPercentOrUnavailable(127, "Not available"))

        // Verified 0% (explicitly read 0x00) is distinct from unread null (0x7F)
        assertEquals("0%", EarbudsBatteryFormatter.formatPercentOrUnavailable(0, "Not available"))
        assertEquals("85%", EarbudsBatteryFormatter.formatPercentOrUnavailable(85, "Not available"))

        // End-to-end with FastPair 0x7F case sentinel (00 33 50 E4 7F)
        val fp = FastPairDecoder.decode(byteArrayOf(0x00, 0x33, 0x50, 0xE4.toByte(), 0x7F))
        assertEquals("80%", EarbudsBatteryFormatter.formatPercentOrUnavailable(fp.left?.levelPercent, "Not available"))
        assertEquals("100%", EarbudsBatteryFormatter.formatPercentOrUnavailable(fp.right?.levelPercent, "Not available"))
        assertEquals("Not available", EarbudsBatteryFormatter.formatPercentOrUnavailable(fp.caseSlot?.levelPercent, "Not available"))
        assertEquals("غير متاح", EarbudsBatteryFormatter.formatPercentOrUnavailable(fp.caseSlot?.levelPercent, "غير متاح"))
    }
}
