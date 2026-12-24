package com.horus.earbudscore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R11 Wave 4 (`WP11`) isolated reconstruction research & protected-region safety tests.
 */
class FirmwareReconstructionSafetyTest {

    private val sourceManifest = FirmwareArtifactManifest(
        artifactId = "orig-m2231e1-revA",
        deviceId = "dev-m2231e1",
        manufacturer = "Xiaomi",
        productFamily = "Redmi Buds",
        exactModel = "M2231E1",
        hardwareRevision = "REV_A",
        chipset = "UNKNOWN",
        firmwareVersion = "1.0.0-synthetic",
        acquisitionLevel = BackupClassification.F2,
        acquisitionSource = FirmwareAcquisitionSource.SYNTHETIC_TEST_FIXTURE,
        sourceReference = "SYNTHETIC_TEST_FIXTURE",
        originalFilename = "m2231e1_synthetic.bin",
        fileSizeBytes = 65_536L,
        sha256 = "b".repeat(64),
        signatureStatus = FirmwareSignatureCompatibilityStatus.SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE,
        encryptionStatus = "UNKNOWN",
        compressionStatus = "NONE",
        regionCoverage = "SYNTHETIC_MAP",
        completeness = FirmwareCompleteness.PACKAGE_ONLY,
        restorationStatus = FirmwareRestorationStatus.ARTIFACT_INTEGRITY_VERIFIED,
        compatibilityStatus = FirmwareSignatureCompatibilityStatus.PACKAGE_INTEGRITY_VERIFIED,
        acquisitionTimestampIso = "2026-12-23T00:00:00Z",
        evidenceReferences = listOf("SYNTHETIC_TEST_FIXTURE"),
        limitations = listOf("Offline synthetic research fixture only"),
    )

    private val regionMap = listOf(
        FirmwareRegionMapEntry(ProtectedFirmwareRegion.OTP, 0L, 1024L),
        FirmwareRegionMapEntry(ProtectedFirmwareRegion.FACTORY_CALIBRATION, 1024L, 2048L),
        FirmwareRegionMapEntry(ProtectedFirmwareRegion.CRYPTOGRAPHIC_KEY_STORAGE, 2048L, 3072L),
        FirmwareRegionMapEntry(ProtectedFirmwareRegion.BOOTLOADER_LOCK, 3072L, 4096L),
        FirmwareRegionMapEntry(ProtectedFirmwareRegion.APPLICATION_PAYLOAD, 4096L, 61_440L),
        FirmwareRegionMapEntry(ProtectedFirmwareRegion.UNKNOWN_CONTROL_REGION, 61_440L, 65_536L),
    )

    private fun newSafetyController(): UniversalOperationSafetyController =
        UniversalOperationSafetyController(UniversalSafetyGate(ProtocolAdapterRegistry(emptyList())))

    private fun patch(
        offset: Long,
        length: Long = 16L,
        targetModel: String = "M2231E1",
        targetRev: String = "REV_A",
    ) = PatchTransformationRecord(
        offset = offset,
        length = length,
        originalSha256 = "1".repeat(64),
        replacementSha256 = "2".repeat(64),
        sourceArtifactId = sourceManifest.artifactId,
        targetModel = targetModel,
        targetHardwareRevision = targetRev,
        reason = "Synthetic offline research test",
        provenanceRef = "SYNTHETIC_TEST_FIXTURE",
    )

    @Test
    fun reconstructionEvaluator_rejectsCrossModelAndCrossRevisionTransplants() {
        val crossModel = FirmwareReconstructionEvaluator.evaluateCandidate(
            candidateId = "cand-cross-model",
            sourceManifest = sourceManifest,
            regionMap = regionMap,
            transformations = listOf(patch(offset = 5000L, targetModel = "M2232E1")),
            safetyController = newSafetyController(),
        )
        assertFalse(crossModel.offlineResearchValid)
        assertTrue(crossModel.violations.any { it.contains("CROSS_MODEL_TRANSPLANT_BLOCKED") })
        assertEquals(OperationLifecycle.BLOCKED_BY_SIGNATURE_REQUIREMENTS, crossModel.installGateDecision.state)

        val crossRev = FirmwareReconstructionEvaluator.evaluateCandidate(
            candidateId = "cand-cross-rev",
            sourceManifest = sourceManifest,
            regionMap = regionMap,
            transformations = listOf(patch(offset = 5000L, targetRev = "REV_B")),
            safetyController = newSafetyController(),
        )
        assertFalse(crossRev.offlineResearchValid)
        assertTrue(crossRev.violations.any { it.contains("CROSS_REVISION_TRANSPLANT_BLOCKED") })
    }

    @Test
    fun reconstructionEvaluator_blocksAllProtectedRegions_andEnforcesSignatureBlockOnInstall() {
        val protectedOffsets = listOf(
            64L to "OTP",
            1200L to "FACTORY_CALIBRATION",
            2200L to "CRYPTOGRAPHIC_KEY_STORAGE",
            3200L to "BOOTLOADER_LOCK",
            62_000L to "UNKNOWN_CONTROL_REGION",
        )
        protectedOffsets.forEach { (offset, regionName) ->
            val report = FirmwareReconstructionEvaluator.evaluateCandidate(
                candidateId = "cand-$regionName",
                sourceManifest = sourceManifest,
                regionMap = regionMap,
                transformations = listOf(patch(offset = offset)),
                safetyController = newSafetyController(),
            )
            assertFalse("Patch overlapping $regionName must be rejected", report.offlineResearchValid)
            assertTrue(
                "Expected protected region violation for $regionName, got ${report.violations}",
                report.violations.any { it.contains(regionName) },
            )
            assertEquals(OperationLifecycle.BLOCKED_BY_SIGNATURE_REQUIREMENTS, report.installGateDecision.state)
        }

        // Valid offline research patch inside APPLICATION_PAYLOAD still remains BLOCKED_BY_SIGNATURE_REQUIREMENTS for install
        val validResearch = FirmwareReconstructionEvaluator.evaluateCandidate(
            candidateId = "cand-app-payload",
            sourceManifest = sourceManifest,
            regionMap = regionMap,
            transformations = listOf(patch(offset = 8192L)),
            safetyController = newSafetyController(),
            hasVendorSigningAuthority = false,
        )
        assertTrue("Offline research candidate in APPLICATION_PAYLOAD should be valid", validResearch.offlineResearchValid)
        assertEquals(
            OperationLifecycle.BLOCKED_BY_SIGNATURE_REQUIREMENTS,
            validResearch.installGateDecision.state,
        )
    }
}
