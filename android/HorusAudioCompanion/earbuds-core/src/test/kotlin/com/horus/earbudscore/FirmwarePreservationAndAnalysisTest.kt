package com.horus.earbudscore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import kotlin.random.Random

/**
 * R11 Wave 4 (`WP09` + `WP10`) deterministic offline unit tests using synthetic fixtures only.
 */
class FirmwarePreservationAndAnalysisTest {

    private fun sampleManifest(
        id: String = "art-orig-01",
        sha256: String = "a".repeat(64),
        level: BackupClassification = BackupClassification.F2,
        completeness: FirmwareCompleteness = FirmwareCompleteness.PACKAGE_ONLY,
        restoration: FirmwareRestorationStatus = FirmwareRestorationStatus.ARTIFACT_ACQUIRED,
        sigStatus: FirmwareSignatureCompatibilityStatus = FirmwareSignatureCompatibilityStatus.SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE,
        parentId: String? = null,
        trustedKeyRef: String? = null,
    ) = FirmwareArtifactManifest(
        artifactId = id,
        deviceId = "dev-m2231e1",
        manufacturer = "Xiaomi",
        productFamily = "Redmi Buds",
        exactModel = "M2231E1",
        hardwareRevision = "REV_A",
        chipset = "UNKNOWN",
        firmwareVersion = "1.0.0-synthetic",
        acquisitionLevel = level,
        acquisitionSource = FirmwareAcquisitionSource.SYNTHETIC_TEST_FIXTURE,
        sourceReference = "unit_test_synthetic_fixture",
        originalFilename = "synthetic_fixture.bin",
        fileSizeBytes = 1024L,
        sha256 = sha256,
        signatureStatus = sigStatus,
        encryptionStatus = "UNKNOWN",
        compressionStatus = "NONE",
        regionCoverage = "PAYLOAD_ONLY",
        completeness = completeness,
        restorationStatus = restoration,
        compatibilityStatus = FirmwareSignatureCompatibilityStatus.PACKAGE_INTEGRITY_VERIFIED,
        acquisitionTimestampIso = "2026-12-23T00:00:00Z",
        evidenceReferences = listOf("SYNTHETIC_TEST_FIXTURE"),
        limitations = listOf("Synthetic test fixture only; not a real vendor firmware dump"),
        parentArtifactId = parentId,
        trustedKeyReference = trustedKeyRef,
    )

    @Test
    fun preservationRegistry_verifiesStreamingSha256_enforcesImmutability_andBlocksF1F2Overclaims() {
        val payload = ByteArray(70_000) { (it % 251).toByte() }
        val hash = FirmwarePreservationRegistry.computeStreamingSha256(ByteArrayInputStream(payload))
        assertEquals(70_000L, hash.totalBytes)
        assertFalse(hash.isEmpty)
        assertTrue(FirmwarePreservationRegistry.verifyStreamIntegrity(ByteArrayInputStream(payload), hash.sha256Hex))
        assertFalse(FirmwarePreservationRegistry.verifyStreamIntegrity(ByteArrayInputStream(payload), "0".repeat(64)))
        assertFalse(FirmwarePreservationRegistry.verifyStreamIntegrity(ByteArrayInputStream(ByteArray(0)), hash.sha256Hex))

        val registry = FirmwarePreservationRegistry()
        val orig = sampleManifest(id = "orig-1", sha256 = hash.sha256Hex)
        assertTrue(registry.registerOriginal(orig) is ManifestValidationResult.Accepted)

        // Cannot overwrite immutable original
        assertTrue(registry.registerOriginal(orig) is ManifestValidationResult.Rejected)
        assertTrue(registry.registerDerived(orig.copy(parentArtifactId = "orig-1")) is ManifestValidationResult.Rejected)

        // Derived artifact referencing valid original succeeds
        val derived = sampleManifest(id = "derived-1", sha256 = hash.sha256Hex, parentId = "orig-1")
        assertTrue(registry.registerDerived(derived) is ManifestValidationResult.Accepted)

        // F1/F2 OTA package CANNOT claim COMPLETE or DEVICE_RESTORATION_VERIFIED
        val invalidComplete = sampleManifest(
            id = "bad-complete",
            sha256 = hash.sha256Hex,
            level = BackupClassification.F1,
            completeness = FirmwareCompleteness.COMPLETE,
        )
        assertTrue(registry.registerOriginal(invalidComplete) is ManifestValidationResult.Rejected)

        val invalidRestored = sampleManifest(
            id = "bad-restored",
            sha256 = hash.sha256Hex,
            level = BackupClassification.F2,
            restoration = FirmwareRestorationStatus.DEVICE_RESTORATION_VERIFIED,
        )
        assertTrue(registry.registerOriginal(invalidRestored) is ManifestValidationResult.Rejected)

        // CRYPTOGRAPHICALLY_VERIFIED without trustedKeyReference is rejected
        val invalidCrypto = sampleManifest(
            id = "bad-crypto",
            sha256 = hash.sha256Hex,
            sigStatus = FirmwareSignatureCompatibilityStatus.CRYPTOGRAPHICALLY_VERIFIED,
            trustedKeyRef = null,
        )
        assertTrue(registry.registerOriginal(invalidCrypto) is ManifestValidationResult.Rejected)
    }

    @Test
    fun streamingAnalyzer_detectsContainersEntropySignatureTruth_andHandlesEmptyTruncatedStreams() {
        // Empty stream handled safely without crash
        val empty = StreamingFirmwareAnalyzer.analyze(ByteArrayInputStream(ByteArray(0)))
        assertTrue(empty.truncatedOrEmpty)
        assertEquals(FirmwareContainerKind.UNKNOWN_CONTAINER, empty.containerKind)
        assertEquals(FirmwareSignatureCompatibilityStatus.NONE_DETECTED, empty.signatureStatus)

        // Zero-filled chunk vs high-entropy pseudo-random chunk + signature marker without trusted key
        val zeroChunk = ByteArray(65_536) { 0x00 }
        zeroChunk[0] = 0x50; zeroChunk[1] = 0x4B; zeroChunk[2] = 0x03; zeroChunk[3] = 0x04 // ZIP magic
        zeroChunk[100] = 'S'.code.toByte(); zeroChunk[101] = 'I'.code.toByte(); zeroChunk[102] = 'G'.code.toByte(); zeroChunk[103] = 'N'.code.toByte()

        val rng = Random(42)
        val highEntropyChunk = rng.nextBytes(65_536)
        val combined = zeroChunk + highEntropyChunk

        val report = StreamingFirmwareAnalyzer.analyze(ByteArrayInputStream(combined), hasTrustedVerificationKey = false)
        assertEquals(131_072L, report.totalBytes)
        assertEquals(FirmwareContainerKind.ZIP, report.containerKind)
        assertEquals(
            FirmwareSignatureCompatibilityStatus.SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE,
            report.signatureStatus,
        )
        assertEquals(2, report.chunkEntropies.size)
        assertFalse("Zero-filled chunk must have low entropy", report.chunkEntropies[0].likelyCompressedOrEncrypted)
        assertTrue("High-entropy chunk must flag likelyCompressedOrEncrypted", report.chunkEntropies[1].likelyCompressedOrEncrypted)
        assertTrue(report.chunkEntropies[1].shannonEntropyBits > 7.5)
    }

    @Test
    fun streamingComparator_handlesMultiChunkDiffsLengthMismatchAndBoundedRangeCap() {
        val left = ByteArray(140_000) { 0x11 }
        val right = ByteArray(140_010) { 0x11 }
        // Inject 2 distinct diff regions across 64 KB chunk boundaries
        right[10] = 0x22
        right[11] = 0x22
        right[70_000] = 0x33

        val cmp = StreamingFirmwareAnalyzer.compare(ByteArrayInputStream(left), ByteArrayInputStream(right), maxDiffRanges = 10)
        assertFalse(cmp.identical)
        assertTrue(cmp.lengthMismatch)
        assertEquals(13L, cmp.totalDifferingBytes) // 2 + 1 + 10 trailing bytes
        assertEquals(3, cmp.diffRanges.size)
        assertEquals(10L, cmp.diffRanges[0].startOffset)
        assertEquals(12L, cmp.diffRanges[0].endOffsetExclusive)
        assertEquals(70_000L, cmp.diffRanges[1].startOffset)
        assertEquals(140_000L, cmp.diffRanges[2].startOffset)
        assertFalse(cmp.diffRangesCapped)

        // Verify bounded diff range cap protects RAM on alternating bytes
        val altLeft = ByteArray(1024) { 0x00 }
        val altRight = ByteArray(1024) { if (it % 2 == 0) 0xFF.toByte() else 0x00 }
        val capped = StreamingFirmwareAnalyzer.compare(ByteArrayInputStream(altLeft), ByteArrayInputStream(altRight), maxDiffRanges = 5)
        assertEquals(5, capped.diffRanges.size)
        assertTrue(capped.diffRangesCapped)
    }
}
