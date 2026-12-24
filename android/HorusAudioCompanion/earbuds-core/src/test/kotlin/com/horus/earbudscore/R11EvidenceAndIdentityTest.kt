package com.horus.earbudscore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * R11-WP01 Layer A Pure-JVM Unit Tests:
 * - Non-automatic EvidenceLevel (E0..E5) promotion guards & confidence separation
 * - UnifiedDeviceIdentityEngine covering all 5 IdentityMatchOutcome states
 * - CanonicalCatalogLoader single-source validation on actual repository asset
 */
class R11EvidenceAndIdentityTest {

    private fun loadRepoCanonicalCatalog(): CanonicalCatalogDocument {
        val candidates = listOf(
            File("../app/src/main/assets/${CanonicalCatalogLoader.CANONICAL_ASSET_PATH}"),
            File("app/src/main/assets/${CanonicalCatalogLoader.CANONICAL_ASSET_PATH}"),
            File("android/HorusAudioCompanion/app/src/main/assets/${CanonicalCatalogLoader.CANONICAL_ASSET_PATH}"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Canonical catalog asset not found from ${File(".").absolutePath}")
        return CanonicalCatalogLoader.parse(file.readText(Charsets.UTF_8))
    }

    @Test
    fun evidencePromotionPolicy_separatesConfidenceFromEvidence_andEnforcesAllSixE5Requirements() {
        assertFalse(EvidencePromotionPolicy.canAutoPromoteFromConfidence(1.0f))
        assertFalse(EvidencePromotionPolicy.canAutoPromoteFromConfidence(0.99f))

        val initial = CapabilityEvidenceRecord(
            capabilityKey = "passive_fast_pair_battery",
            capabilityId = DeviceCapabilityId.BATTERY_LEFT,
            deviceModelScope = "XIAOMI_M2231E1",
            state = CapabilityState.UNKNOWN,
            evidenceLevel = EvidenceLevel.E0_UNKNOWN,
            confidenceScore = 0.99f, // High confidence must NOT promote evidence automatically
        )
        assertEquals(EvidenceLevel.E0_UNKNOWN, initial.evidenceLevel)

        // Direct jump E0 -> E5 must be rejected
        val directJump = EvidencePromotionPolicy.promote(
            EvidencePromotionRequest(
                current = initial,
                targetLevel = EvidenceLevel.E5_VERIFIED,
                deviceModel = "XIAOMI_M2231E1",
                revisionOrLimitation = "M2231E1 owner unit",
                protocolOrTransport = "BLE_FAST_PAIR_0xFE2C",
                captureReference = "docs/evidence/boost/bt_dump_baseline.txt#L358",
                reproducibleTestRef = "UniversalCompanionBridgeTest",
                verifiedDateIso = "2026-12-23",
            ),
        )
        assertTrue(directJump is EvidencePromotionDecision.Rejected)
        assertTrue((directJump as EvidencePromotionDecision.Rejected).missingRequirements.contains("prior_E4_VALIDATED_evidence"))

        // E0 -> E4 rejected if model is generic or capture/date missing
        val badE4 = EvidencePromotionPolicy.promote(
            EvidencePromotionRequest(
                current = initial,
                targetLevel = EvidenceLevel.E4_VALIDATED,
                deviceModel = "generic",
                protocolOrTransport = "BLE_FAST_PAIR_0xFE2C",
                captureReference = null,
                verifiedDateIso = "invalid-date",
            ),
        )
        assertTrue(badE4 is EvidencePromotionDecision.Rejected)
        val missingE4 = (badE4 as EvidencePromotionDecision.Rejected).missingRequirements
        assertTrue(missingE4.contains("specific_device_model"))
        assertTrue(missingE4.contains("capture_reference"))
        assertTrue(missingE4.contains("verified_date_iso"))

        // Valid E0 -> E4 promotion
        val validE4 = EvidencePromotionPolicy.promote(
            EvidencePromotionRequest(
                current = initial,
                targetLevel = EvidenceLevel.E4_VALIDATED,
                deviceModel = "XIAOMI_M2231E1",
                protocolOrTransport = "BLE_FAST_PAIR_0xFE2C",
                captureReference = "docs/reports/REDMI_BUDS_4_LITE_EVIDENCE.md",
                verifiedDateIso = "2026-12-10",
            ),
        )
        assertTrue(validE4 is EvidencePromotionDecision.Approved)
        val validatedRecord = (validE4 as EvidencePromotionDecision.Approved).updatedRecord
        assertEquals(EvidenceLevel.E4_VALIDATED, validatedRecord.evidenceLevel)
        assertEquals(CapabilityState.VALIDATED, validatedRecord.state)

        // E4 -> E5 rejected when reproducibleTestRef or revisionOrLimitation is missing
        val incompleteE5 = EvidencePromotionPolicy.promote(
            EvidencePromotionRequest(
                current = validatedRecord,
                targetLevel = EvidenceLevel.E5_VERIFIED,
                deviceModel = "XIAOMI_M2231E1",
                revisionOrLimitation = "",
                protocolOrTransport = "BLE_FAST_PAIR_0xFE2C",
                captureReference = "docs/reports/REDMI_BUDS_4_LITE_EVIDENCE.md",
                reproducibleTestRef = null,
                verifiedDateIso = "2026-12-23",
            ),
        )
        assertTrue(incompleteE5 is EvidencePromotionDecision.Rejected)
        val missingE5 = (incompleteE5 as EvidencePromotionDecision.Rejected).missingRequirements
        assertTrue(missingE5.contains("revision_or_limitation"))
        assertTrue(missingE5.contains("reproducible_test_ref"))

        // Valid E4 -> E5 promotion when ALL 6 requirements are present
        val validE5 = EvidencePromotionPolicy.promote(
            EvidencePromotionRequest(
                current = validatedRecord,
                targetLevel = EvidenceLevel.E5_VERIFIED,
                deviceModel = "XIAOMI_M2231E1",
                revisionOrLimitation = "M2231E1 owner unit; retail revisions may vary",
                protocolOrTransport = "BLE_FAST_PAIR_0xFE2C",
                captureReference = "docs/reports/REDMI_BUDS_4_LITE_EVIDENCE.md",
                reproducibleTestRef = "tests/fixtures/ble_earbuds_captures.json",
                verifiedDateIso = "2026-12-23",
            ),
        )
        assertTrue(validE5 is EvidencePromotionDecision.Approved)
        val verifiedRecord = (validE5 as EvidencePromotionDecision.Approved).updatedRecord
        assertEquals(EvidenceLevel.E5_VERIFIED, verifiedRecord.evidenceLevel)
        assertEquals(CapabilityState.VERIFIED, verifiedRecord.state)
        assertTrue(EvidencePromotionPolicy.validateRecordConsistency(verifiedRecord).isEmpty())

        // Fabricated E5 record without required fields is flagged by consistency audit
        val fabricatedE5 = CapabilityEvidenceRecord(
            capabilityKey = "fake_cap",
            deviceModelScope = "XIAOMI_M2231E1",
            state = CapabilityState.VERIFIED,
            evidenceLevel = EvidenceLevel.E5_VERIFIED,
        )
        assertTrue(EvidencePromotionPolicy.validateRecordConsistency(fabricatedE5).size >= 5)
    }

    @Test
    fun unifiedIdentityEngine_handlesAllFiveMatchOutcomes_andNeverPromotesNameOrVendorAlone() {
        val catalog = loadRepoCanonicalCatalog()

        // 1) EXACT_MODEL_AND_REVISION: validated catalog entry + Fast Pair ID + SDP VID:PID (or revision M2231E1)
        val exactRev = UnifiedDeviceIdentityEngine.match(
            DeviceIdentitySignals(
                advertisedName = "Redmi Buds 4 Lite",
                fastPairModelIdHex = "08c750",
                manufacturerIds = setOf(0x038F),
                sdpVendorIds = setOf(0x02B0),
                sdpProductIds = setOf(0x042C),
            ),
            catalog,
        )
        assertEquals(IdentityMatchOutcome.EXACT_MODEL_AND_REVISION, exactRev.outcome)
        assertEquals("XIAOMI_M2231E1", exactRev.catalogModelId)
        assertEquals(EvidenceLevel.E4_VALIDATED, exactRev.evidenceLevel)
        assertEquals(DeviceIdentityConfidence.EXACT_MODEL_VERIFIED, exactRev.legacyConfidence)

        // 2) EXACT_MODEL_UNKNOWN_REVISION: Fast Pair ID without observed hardware revision/SDP PID
        val exactUnknownRev = UnifiedDeviceIdentityEngine.match(
            DeviceIdentitySignals(
                advertisedName = "Redmi Buds 4 Lite",
                fastPairModelIdHex = "08c750",
            ),
            catalog,
        )
        assertEquals(IdentityMatchOutcome.EXACT_MODEL_UNKNOWN_REVISION, exactUnknownRev.outcome)
        assertEquals("XIAOMI_M2231E1", exactUnknownRev.catalogModelId)
        assertTrue(exactUnknownRev.ambiguityOrConflictNotes.isNotEmpty())

        // Untested research-only entry (cd8256) NEVER promotes to EXACT_MODEL_AND_REVISION
        val bose = UnifiedDeviceIdentityEngine.match(
            DeviceIdentitySignals(
                advertisedName = "Bose NC 700",
                fastPairModelIdHex = "cd8256",
                observedModelNumber = "0xCD8256",
            ),
            catalog,
        )
        assertEquals(IdentityMatchOutcome.RELATED_MODEL_UNVERIFIED, bose.outcome)
        assertEquals(EvidenceLevel.E0_UNKNOWN, bose.evidenceLevel)
        assertEquals(DeviceIdentityConfidence.PROBABLE_MODEL, bose.legacyConfidence)

        // 3) RELATED_MODEL_UNVERIFIED: name alone, manufacturer ID alone, or partial family name
        val nameAlone = UnifiedDeviceIdentityEngine.match(
            DeviceIdentitySignals(advertisedName = "Redmi Buds 4 Lite"),
            catalog,
        )
        assertEquals(IdentityMatchOutcome.RELATED_MODEL_UNVERIFIED, nameAlone.outcome)
        assertNull(nameAlone.modelNumber)

        val partialFamily = UnifiedDeviceIdentityEngine.match(
            DeviceIdentitySignals(
                advertisedName = "Redmi Buds 4 Pro",
                manufacturerIds = setOf(0x038F),
            ),
            catalog,
        )
        assertEquals(IdentityMatchOutcome.RELATED_MODEL_UNVERIFIED, partialFamily.outcome)
        assertNull(partialFamily.catalogModelId)
        assertEquals("Xiaomi", partialFamily.manufacturer)
        assertTrue(partialFamily.candidateModelIds.contains("XIAOMI_M2231E1"))

        val mfgOnly = UnifiedDeviceIdentityEngine.match(
            DeviceIdentitySignals(manufacturerIds = setOf(0x038F)),
            catalog,
        )
        assertEquals(IdentityMatchOutcome.RELATED_MODEL_UNVERIFIED, mfgOnly.outcome)
        assertNull(mfgOnly.catalogModelId)

        // 4) UNKNOWN_DEVICE: Fast Pair UUID alone or unrecognized generic name
        val uuidAlone = UnifiedDeviceIdentityEngine.match(
            DeviceIdentitySignals(hasFastPairServiceUuid = true),
            catalog,
        )
        assertEquals(IdentityMatchOutcome.UNKNOWN_DEVICE, uuidAlone.outcome)
        assertNull(uuidAlone.catalogModelId)
        assertEquals(EvidenceLevel.E0_UNKNOWN, uuidAlone.evidenceLevel)

        val genericUnknown = UnifiedDeviceIdentityEngine.match(
            DeviceIdentitySignals(advertisedName = "inkax-T05"),
            catalog,
        )
        assertEquals(IdentityMatchOutcome.UNKNOWN_DEVICE, genericUnknown.outcome)
        assertEquals("inkax-T05", genericUnknown.displayName)

        // 5) CONFLICTING_IDENTITY_EVIDENCE: contradictory brand names OR conflicting Fast Pair ID + Manufacturer ID
        val conflictingNames = UnifiedDeviceIdentityEngine.match(
            DeviceIdentitySignals(
                advertisedName = "Redmi Buds 4 Lite",
                classicBondedName = "Galaxy Buds2",
            ),
            catalog,
        )
        assertEquals(IdentityMatchOutcome.CONFLICTING_IDENTITY_EVIDENCE, conflictingNames.outcome)
        assertNull(conflictingNames.matchedModel)
        assertTrue(conflictingNames.ambiguityOrConflictNotes.isNotEmpty())

        val conflictingIdAndVendor = UnifiedDeviceIdentityEngine.match(
            DeviceIdentitySignals(
                fastPairModelIdHex = "08c750",
                manufacturerIds = setOf(0x004C), // Apple Company ID contradicting Xiaomi 08c750
            ),
            catalog,
        )
        assertEquals(IdentityMatchOutcome.CONFLICTING_IDENTITY_EVIDENCE, conflictingIdAndVendor.outcome)
        assertNull(conflictingIdAndVendor.matchedModel)
    }

    @Test
    fun canonicalCatalog_encodesRedmiM2231E1StrictlyFromEvidence_andContainsZeroFabricatedE5() {
        val catalog = loadRepoCanonicalCatalog()
        assertEquals(1, catalog.schemaVersion)
        assertTrue("Canonical catalog must have zero validation issues: ${catalog.validationIssues}", catalog.validationIssues.isEmpty())
        assertTrue(catalog.models.size >= 4)

        // Zero fabricated E5_VERIFIED or VERIFIED claims anywhere in the catalog
        catalog.models.forEach { model ->
            assertTrue(
                "Model ${model.definition.catalogModelId} must have zero evidence consistency violations",
                model.capabilityEvidence.consistencyViolations().isEmpty(),
            )
            assertFalse(
                "Model ${model.definition.catalogModelId} must not fabricate E5 identity",
                model.identityEvidenceLevel == EvidenceLevel.E5_VERIFIED,
            )
            model.capabilityEvidence.allRecords().forEach { rec ->
                assertFalse(
                    "Fabricated E5_VERIFIED forbidden on ${model.definition.catalogModelId}/${rec.capabilityKey}",
                    rec.evidenceLevel == EvidenceLevel.E5_VERIFIED,
                )
                assertFalse(
                    "Fabricated VERIFIED forbidden on ${model.definition.catalogModelId}/${rec.capabilityKey}",
                    rec.state == CapabilityState.VERIFIED,
                )
            }
        }

        // Strict verification of Xiaomi Redmi Buds 4 Lite (M2231E1)
        val redmi = catalog.findByCatalogModelId("XIAOMI_M2231E1")
        assertNotNull(redmi)
        assertEquals(EvidenceLevel.E4_VALIDATED, redmi!!.identityEvidenceLevel)
        assertTrue(0x02B0 in redmi.definition.pnpVendorIds)
        assertTrue(0x042C in redmi.sdpProductIds)
        assertTrue("08c750" in redmi.definition.fastPairModelIds)

        val caps = redmi.capabilityEvidence
        assertEquals(CapabilityState.VALIDATED, caps.stateOf("identity_fast_pair_sdp"))
        assertEquals(EvidenceLevel.E4_VALIDATED, caps.evidenceOf("identity_fast_pair_sdp"))
        assertEquals(CapabilityState.VALIDATED, caps.stateOf("active_a2dp_codec_read"))
        assertEquals(EvidenceLevel.E4_VALIDATED, caps.evidenceOf("active_a2dp_codec_read"))
        assertEquals(CapabilityState.UNAVAILABLE, caps.stateOf("case_battery_telemetry"))
        assertEquals(EvidenceLevel.E4_VALIDATED, caps.evidenceOf("case_battery_telemetry"))
        assertEquals(CapabilityState.UNSUPPORTED, caps.stateOf("gatt_battery_service_0x180f"))
        assertEquals(CapabilityState.UNSUPPORTED, caps.stateOf("gatt_device_info_0x180a"))
        assertEquals(CapabilityState.OBSERVED, caps.stateOf("classic_spp_0x1101"))
        assertEquals(CapabilityState.NOT_TESTED, caps.stateOf("classic_spp_0x1101_protocol"))
        assertEquals(CapabilityState.BLOCKED_BY_HARDWARE, caps.stateOf("hardware_anc"))
        assertEquals(CapabilityState.UNKNOWN, caps.stateOf("firmware_readback"))
        assertEquals(CapabilityState.BLOCKED_BY_SECURITY, caps.stateOf("firmware_flashing"))

        // Untested families must remain truthfully E0_UNKNOWN / NOT_TESTED
        listOf("SAMSUNG_GALAXY_BUDS_FAMILY", "HUAWEI_FREEBUDS_FAMILY", "SONY_AUDIO_FAMILY").forEach { familyId ->
            val fam = catalog.findByCatalogModelId(familyId)
            assertNotNull("Expected untested family entry $familyId", fam)
            assertEquals(EvidenceLevel.E0_UNKNOWN, fam!!.identityEvidenceLevel)
            assertEquals(CapabilityState.NOT_TESTED, fam.capabilityEvidence.stateOf("vendor_protocol_telemetry"))
            assertEquals(CapabilityState.BLOCKED_BY_SECURITY, fam.capabilityEvidence.stateOf("firmware_flashing"))
        }
    }
    @Test
    fun evidenceMatrix_preservesContradictions_andFreshnessIsExplicit() {
        val observed = CapabilityEvidenceRecord(
            capabilityKey = "anc", deviceModelScope = "MODEL",
            state = CapabilityState.VERIFIED, evidenceLevel = EvidenceLevel.E5_VERIFIED,
            observedAtIso = "2026-01-01", firmwareRevision = "1", hardwareRevision = "A",
            evidenceProvenance = "capture-a", testProcedure = "procedure-a",
        )
        val contradictory = observed.copy(state = CapabilityState.UNSUPPORTED, evidenceProvenance = "capture-b")
        val matrix = CapabilityEvidenceMatrix(listOf(observed, contradictory))
        assertEquals(2, matrix.historyFor("anc").size)
        assertEquals(CapabilityState.NEEDS_HUMAN, matrix.stateOf("anc"))
        assertEquals(EvidenceFreshness.INVALIDATED_BY_FIRMWARE_CHANGE, matrix.freshnessOf(
            "anc", EvidenceFreshnessPolicy("anc", invalidatesOnFirmwareChange = true),
            "2026-02-01", currentFirmwareRevision = "2", currentHardwareRevision = "A"))
        assertEquals(EvidenceFreshness.STALE, matrix.freshnessOf(
            "anc", EvidenceFreshnessPolicy("anc", maxAgeDays = 10, invalidatesOnFirmwareChange = false),
            "2026-02-01", currentFirmwareRevision = "1", currentHardwareRevision = "A"))
    }

    @Test
    fun evidencePromotion_rejectsE5WhenCurrentObservationIsStaleOrInvalidated() {
        val current = CapabilityEvidenceRecord(
            capabilityKey = "anc",
            deviceModelScope = "MODEL",
            state = CapabilityState.VALIDATED,
            evidenceLevel = EvidenceLevel.E4_VALIDATED,
            revisionOrLimitation = "owner unit",
            protocolOrTransport = "READ_ONLY",
            captureReference = "capture",
            verifiedDateIso = "2026-01-01",
        )
        val decision = EvidencePromotionPolicy.promote(
            EvidencePromotionRequest(
                current = current,
                targetLevel = EvidenceLevel.E5_VERIFIED,
                reproducibleTestRef = "test-ref",
                currentFreshness = EvidenceFreshness.INVALIDATED_BY_FIRMWARE_CHANGE,
            ),
        )
        assertTrue(decision is EvidencePromotionDecision.Rejected)
        assertTrue((decision as EvidencePromotionDecision.Rejected).missingRequirements
            .contains("current_freshness_invalidated_by_firmware_change"))
    }

    @Test
    fun canonicalCatalog_rejectsOutOfRangeCapabilityConfidenceDeclaration() {
        val catalog = CanonicalCatalogLoader.parse(
            """
            {"schema_version":1,"catalog_version":"test","models":[{
              "catalog_model_id":"TEST_MODEL","manufacturer":"Test","marketing_model_name":"Test Buds",
              "capability_evidence":[{"capability_key":"battery","confidence_score":1.5}]
            }]}
            """.trimIndent(),
        )
        assertTrue(catalog.validationIssues.any { it.contains("invalid confidence_score declaration") })
        assertTrue(!catalog.isAuthoritative)
    }

}
