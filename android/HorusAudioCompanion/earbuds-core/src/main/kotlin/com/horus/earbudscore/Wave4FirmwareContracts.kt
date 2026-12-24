package com.horus.earbudscore

import java.io.InputStream
import java.security.MessageDigest
import kotlin.math.ln

/**
 * R11 Wave 4 (`WP09`–`WP11`) Pure-JVM Streaming Offline Firmware Preservation,
 * Chunked Binary Analysis & Isolated Reconstruction Research Contracts.
 *
 * Strictly offline & read-only:
 * - Zero firmware flashing, DFU, bootloader writes, erase, downgrade, or GATT writes.
 * - Bounded 64 KB streaming buffers (never `readBytes()` on whole images).
 * - Reuses Wave 2 [BackupClassification] (`F0..F4`) and [UniversalOperationSafetyController].
 */

// ============================================================================
// WP09 — Firmware Artifact Preservation & Immutable Manifest System
// ============================================================================

enum class FirmwareAcquisitionSource {
    OFFICIAL_PACKAGE,
    COMPANION_APP_ARTIFACT,
    OTA_CAPTURE,
    DOCUMENTED_READBACK,
    DEBUG_INTERFACE,
    PUBLIC_RESEARCH,
    SYNTHETIC_TEST_FIXTURE,
}

enum class FirmwareCompleteness {
    COMPLETE,
    PARTIAL,
    METADATA_ONLY,
    PACKAGE_ONLY,
    UNKNOWN,
}

enum class FirmwareRestorationStatus {
    ARTIFACT_ACQUIRED,
    ARTIFACT_INTEGRITY_VERIFIED,
    DEVICE_READBACK_COMPLETE,
    RESTORATION_FORMAT_ESTABLISHED,
    RESTORATION_METHOD_VALIDATED,
    DEVICE_RESTORATION_VERIFIED,
}

enum class FirmwareSignatureCompatibilityStatus {
    NONE_DETECTED,
    SIGNATURE_BLOCK_DETECTED,
    SIGNATURE_FORMAT_RECOGNIZED,
    SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE,
    CRYPTOGRAPHICALLY_VERIFIED,
    PACKAGE_INTEGRITY_VERIFIED,
    HARDWARE_COMPATIBILITY_ESTABLISHED,
}

data class FirmwareArtifactManifest(
    val artifactId: String,
    val deviceId: String,
    val manufacturer: String,
    val productFamily: String,
    val exactModel: String,
    val hardwareRevision: String,
    val chipset: String,
    val firmwareVersion: String,
    val acquisitionLevel: BackupClassification,
    val acquisitionSource: FirmwareAcquisitionSource,
    val sourceReference: String,
    val originalFilename: String,
    val fileSizeBytes: Long,
    val sha256: String,
    val signatureStatus: FirmwareSignatureCompatibilityStatus,
    val encryptionStatus: String,
    val compressionStatus: String,
    val regionCoverage: String,
    val completeness: FirmwareCompleteness,
    val restorationStatus: FirmwareRestorationStatus,
    val compatibilityStatus: FirmwareSignatureCompatibilityStatus,
    val acquisitionTimestampIso: String,
    val evidenceReferences: List<String>,
    val limitations: List<String>,
    val parentArtifactId: String? = null,
    val trustedKeyReference: String? = null,
)

data class StreamingHashResult(
    val totalBytes: Long,
    val sha256Hex: String,
    val isEmpty: Boolean,
)

sealed class ManifestValidationResult {
    data class Accepted(val manifest: FirmwareArtifactManifest) : ManifestValidationResult()
    data class Rejected(val reasons: List<String>) : ManifestValidationResult()
}

/**
 * Immutable original-vs-derived firmware artifact registry with bounded 64 KB streaming SHA-256.
 */
class FirmwarePreservationRegistry {
    private val originals = linkedMapOf<String, FirmwareArtifactManifest>()
    private val derived = linkedMapOf<String, FirmwareArtifactManifest>()

    companion object {
        const val CHUNK_SIZE_BYTES: Int = 65_536
        private val SHA256_REGEX = Regex("^[0-9a-fA-F]{64}$")

        fun computeStreamingSha256(input: InputStream): StreamingHashResult {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(CHUNK_SIZE_BYTES)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
                total += read
            }
            val hex = digest.digest().joinToString("") { "%02x".format(it) }
            return StreamingHashResult(totalBytes = total, sha256Hex = hex, isEmpty = total == 0L)
        }

        fun verifyStreamIntegrity(input: InputStream, expectedSha256: String): Boolean {
            if (!SHA256_REGEX.matches(expectedSha256.trim())) return false
            val res = computeStreamingSha256(input)
            return !res.isEmpty && res.sha256Hex.equals(expectedSha256.trim(), ignoreCase = true)
        }
    }

    fun registerOriginal(manifest: FirmwareArtifactManifest): ManifestValidationResult {
        val reasons = validateCommonRules(manifest)
        if (manifest.parentArtifactId != null) {
            reasons += "Original artifact must have parentArtifactId == null"
        }
        if (originals.containsKey(manifest.artifactId) || derived.containsKey(manifest.artifactId)) {
            reasons += "Immutable original artifactId '${manifest.artifactId}' already exists and cannot be overwritten"
        }
        if (reasons.isNotEmpty()) return ManifestValidationResult.Rejected(reasons)
        originals[manifest.artifactId] = manifest
        return ManifestValidationResult.Accepted(manifest)
    }

    fun registerDerived(manifest: FirmwareArtifactManifest): ManifestValidationResult {
        val reasons = validateCommonRules(manifest)
        val parentId = manifest.parentArtifactId
        if (parentId.isNullOrBlank()) {
            reasons += "Derived artifact must reference an immutable parentArtifactId"
        } else if (!originals.containsKey(parentId) && !derived.containsKey(parentId)) {
            reasons += "Parent artifact '$parentId' does not exist in registry"
        }
        if (originals.containsKey(manifest.artifactId)) {
            reasons += "Derived artifact cannot overwrite immutable original '${manifest.artifactId}'"
        }
        if (derived.containsKey(manifest.artifactId)) {
            reasons += "Derived artifactId '${manifest.artifactId}' already exists"
        }
        if (reasons.isNotEmpty()) return ManifestValidationResult.Rejected(reasons)
        derived[manifest.artifactId] = manifest
        return ManifestValidationResult.Accepted(manifest)
    }

    fun getOriginal(artifactId: String): FirmwareArtifactManifest? = originals[artifactId]
    fun getDerived(artifactId: String): FirmwareArtifactManifest? = derived[artifactId]

    private fun validateCommonRules(m: FirmwareArtifactManifest): MutableList<String> {
        val reasons = mutableListOf<String>()
        if (m.artifactId.isBlank()) reasons += "artifactId is required"
        if (m.exactModel.isBlank()) reasons += "exactModel is required"
        if (m.fileSizeBytes <= 0L) reasons += "fileSizeBytes must be > 0"
        if (!SHA256_REGEX.matches(m.sha256.trim())) reasons += "sha256 must be a valid 64-char hex digest"

        // Strict F0..F4 vs completeness & restoration separation
        if (m.completeness == FirmwareCompleteness.COMPLETE && !m.acquisitionLevel.isFullRawRecoveryBackup()) {
            reasons += "COMPLETE firmware completeness requires verified F4 acquisitionLevel (got ${m.acquisitionLevel})"
        }
        if (m.acquisitionLevel in setOf(BackupClassification.F0, BackupClassification.F1, BackupClassification.F2)) {
            if (m.restorationStatus == FirmwareRestorationStatus.DEVICE_READBACK_COMPLETE ||
                m.restorationStatus == FirmwareRestorationStatus.DEVICE_RESTORATION_VERIFIED
            ) {
                reasons += "${m.acquisitionLevel} OTA/metadata artifact cannot claim ${m.restorationStatus}"
            }
        }
        if (m.signatureStatus == FirmwareSignatureCompatibilityStatus.CRYPTOGRAPHICALLY_VERIFIED &&
            m.trustedKeyReference.isNullOrBlank()
        ) {
            reasons += "CRYPTOGRAPHICALLY_VERIFIED requires explicit trustedKeyReference proof"
        }
        return reasons
    }
}

// ============================================================================
// WP10 — Streaming Offline Firmware Analysis & Chunked Comparison
// ============================================================================

enum class FirmwareContainerKind {
    ZIP,
    GZIP,
    ELF,
    RAW_TLV_DOCUMENTED,
    UNKNOWN_CONTAINER,
}

data class ChunkEntropySample(
    val chunkIndex: Int,
    val offsetBytes: Long,
    val lengthBytes: Int,
    val shannonEntropyBits: Double,
    val likelyCompressedOrEncrypted: Boolean,
)

data class StreamingFirmwareAnalysisReport(
    val totalBytes: Long,
    val sha256: String,
    val containerKind: FirmwareContainerKind,
    val signatureStatus: FirmwareSignatureCompatibilityStatus,
    val chunkEntropies: List<ChunkEntropySample>,
    val truncatedOrEmpty: Boolean,
    val warnings: List<String>,
)

data class StreamDiffRange(
    val startOffset: Long,
    val endOffsetExclusive: Long,
    val differingByteCount: Long,
)

data class StreamingComparisonReport(
    val leftBytes: Long,
    val rightBytes: Long,
    val leftSha256: String,
    val rightSha256: String,
    val identical: Boolean,
    val lengthMismatch: Boolean,
    val totalDifferingBytes: Long,
    val diffRanges: List<StreamDiffRange>,
    val diffRangesCapped: Boolean,
)

/**
 * Bounded-memory (64 KB chunk) streaming offline firmware analyzer & binary comparator.
 */
object StreamingFirmwareAnalyzer {
    const val CHUNK_SIZE_BYTES: Int = 65_536
    const val HIGH_ENTROPY_THRESHOLD_BITS: Double = 7.2
    const val MAX_DIFF_RANGES_DEFAULT: Int = 256

    fun computeChunkShannonEntropy(buffer: ByteArray, length: Int): Double {
        val n = length.coerceIn(0, buffer.size)
        if (n == 0) return 0.0
        val counts = IntArray(256)
        for (i in 0 until n) {
            counts[buffer[i].toInt() and 0xFF]++
        }
        val invN = 1.0 / n.toDouble()
        val invLn2 = 1.0 / ln(2.0)
        var entropy = 0.0
        for (c in counts) {
            if (c > 0) {
                val p = c * invN
                entropy -= p * (ln(p) * invLn2)
            }
        }
        return entropy.coerceIn(0.0, 8.0)
    }

    fun analyze(
        input: InputStream,
        hasTrustedVerificationKey: Boolean = false,
        maxEntropySamples: Int = 1024,
    ): StreamingFirmwareAnalysisReport {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(CHUNK_SIZE_BYTES)
        val header = ByteArray(16)
        var headerLen = 0
        var totalBytes = 0L
        var chunkIdx = 0
        var signatureMarkerDetected = false
        val entropies = mutableListOf<ChunkEntropySample>()
        val warnings = mutableListOf<String>()

        while (true) {
            val read = try {
                input.read(buffer)
            } catch (t: Throwable) {
                warnings += "STREAM_READ_ERROR:${t.javaClass.simpleName}"
                break
            }
            if (read <= 0) break

            digest.update(buffer, 0, read)
            if (headerLen < header.size) {
                val toCopy = minOf(read, header.size - headerLen)
                System.arraycopy(buffer, 0, header, headerLen, toCopy)
                headerLen += toCopy
            }
            if (!signatureMarkerDetected && containsSignatureMarker(buffer, read)) {
                signatureMarkerDetected = true
            }
            if (entropies.size < maxEntropySamples) {
                val ent = computeChunkShannonEntropy(buffer, read)
                entropies += ChunkEntropySample(
                    chunkIndex = chunkIdx,
                    offsetBytes = totalBytes,
                    lengthBytes = read,
                    shannonEntropyBits = ent,
                    likelyCompressedOrEncrypted = ent >= HIGH_ENTROPY_THRESHOLD_BITS,
                )
            }
            totalBytes += read
            chunkIdx++
        }

        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        val truncatedOrEmpty = totalBytes < 4L
        if (totalBytes == 0L) warnings += "EMPTY_STREAM"
        else if (totalBytes < 4L) warnings += "TRUNCATED_HEADER_UNDER_4_BYTES"

        val containerKind = detectContainer(header, headerLen)
        val sigStatus = when {
            !signatureMarkerDetected -> FirmwareSignatureCompatibilityStatus.NONE_DETECTED
            hasTrustedVerificationKey -> FirmwareSignatureCompatibilityStatus.SIGNATURE_FORMAT_RECOGNIZED
            else -> FirmwareSignatureCompatibilityStatus.SIGNATURE_PRESENT_VERIFICATION_UNAVAILABLE
        }
        return StreamingFirmwareAnalysisReport(
            totalBytes = totalBytes,
            sha256 = sha,
            containerKind = containerKind,
            signatureStatus = sigStatus,
            chunkEntropies = entropies,
            truncatedOrEmpty = truncatedOrEmpty,
            warnings = warnings,
        )
    }

    fun compare(
        left: InputStream,
        right: InputStream,
        maxDiffRanges: Int = MAX_DIFF_RANGES_DEFAULT,
    ): StreamingComparisonReport {
        val leftDigest = MessageDigest.getInstance("SHA-256")
        val rightDigest = MessageDigest.getInstance("SHA-256")
        val leftBuf = ByteArray(CHUNK_SIZE_BYTES)
        val rightBuf = ByteArray(CHUNK_SIZE_BYTES)
        val cap = maxDiffRanges.coerceAtLeast(1)

        var leftTotal = 0L
        var rightTotal = 0L
        var offset = 0L
        var totalDiffBytes = 0L
        var inDiff = false
        var diffStart = 0L
        var diffCount = 0L
        var capped = false
        val ranges = mutableListOf<StreamDiffRange>()

        fun closeRange(endOffset: Long) {
            if (!inDiff) return
            if (ranges.size < cap) {
                ranges += StreamDiffRange(diffStart, endOffset, diffCount)
            } else {
                capped = true
            }
            inDiff = false
            diffCount = 0L
        }

        while (true) {
            val rLeft = readFullChunk(left, leftBuf)
            val rRight = readFullChunk(right, rightBuf)
            if (rLeft == 0 && rRight == 0) break

            if (rLeft > 0) {
                leftDigest.update(leftBuf, 0, rLeft)
                leftTotal += rLeft
            }
            if (rRight > 0) {
                rightDigest.update(rightBuf, 0, rRight)
                rightTotal += rRight
            }

            val maxChunk = maxOf(rLeft, rRight)
            for (i in 0 until maxChunk) {
                val differs = i >= rLeft || i >= rRight || leftBuf[i] != rightBuf[i]
                val pos = offset + i
                if (differs) {
                    totalDiffBytes++
                    if (!inDiff) {
                        inDiff = true
                        diffStart = pos
                        diffCount = 1L
                    } else {
                        diffCount++
                    }
                } else if (inDiff) {
                    closeRange(pos)
                }
            }
            offset += maxChunk
        }
        closeRange(offset)

        val lSha = leftDigest.digest().joinToString("") { "%02x".format(it) }
        val rSha = rightDigest.digest().joinToString("") { "%02x".format(it) }
        val lengthMismatch = leftTotal != rightTotal
        return StreamingComparisonReport(
            leftBytes = leftTotal,
            rightBytes = rightTotal,
            leftSha256 = lSha,
            rightSha256 = rSha,
            identical = !lengthMismatch && totalDiffBytes == 0L,
            lengthMismatch = lengthMismatch,
            totalDifferingBytes = totalDiffBytes,
            diffRanges = ranges,
            diffRangesCapped = capped,
        )
    }

    private fun readFullChunk(input: InputStream, buf: ByteArray): Int {
        var filled = 0
        while (filled < buf.size) {
            val r = input.read(buf, filled, buf.size - filled)
            if (r <= 0) break
            filled += r
        }
        return filled
    }

    private fun detectContainer(header: ByteArray, len: Int): FirmwareContainerKind {
        if (len >= 4 &&
            header[0] == 0x50.toByte() && header[1] == 0x4B.toByte() &&
            header[2] == 0x03.toByte() && header[3] == 0x04.toByte()
        ) {
            return FirmwareContainerKind.ZIP
        }
        if (len >= 2 && header[0] == 0x1F.toByte() && header[1] == 0x8B.toByte()) {
            return FirmwareContainerKind.GZIP
        }
        if (len >= 4 &&
            header[0] == 0x7F.toByte() && header[1] == 'E'.code.toByte() &&
            header[2] == 'L'.code.toByte() && header[3] == 'F'.code.toByte()
        ) {
            return FirmwareContainerKind.ELF
        }
        if (len >= 4 &&
            header[0] == 'H'.code.toByte() && header[1] == 'T'.code.toByte() &&
            header[2] == 'L'.code.toByte() && header[3] == 'V'.code.toByte()
        ) {
            return FirmwareContainerKind.RAW_TLV_DOCUMENTED
        }
        return FirmwareContainerKind.UNKNOWN_CONTAINER
    }

    private fun containsSignatureMarker(buf: ByteArray, len: Int): Boolean {
        if (len < 4) return false
        for (i in 0..(len - 4)) {
            if (buf[i] == 'S'.code.toByte() &&
                buf[i + 1] == 'I'.code.toByte() &&
                buf[i + 2] == 'G'.code.toByte() &&
                (buf[i + 3] == 'N'.code.toByte() || buf[i + 3] == '0'.code.toByte())
            ) {
                return true
            }
        }
        return false
    }
}

// ============================================================================
// WP11 — Isolated Reconstruction Research & Protected-Region Guards
// ============================================================================

enum class ProtectedFirmwareRegion(val isProtected: Boolean) {
    FACTORY_CALIBRATION(true),
    OTP(true),
    UNIQUE_DEVICE_IDENTITY(true),
    CRYPTOGRAPHIC_KEY_STORAGE(true),
    BOOTLOADER_LOCK(true),
    UNKNOWN_CONTROL_REGION(true),
    APPLICATION_PAYLOAD(false),
}

data class FirmwareRegionMapEntry(
    val region: ProtectedFirmwareRegion,
    val startOffset: Long,
    val endOffsetExclusive: Long,
)

data class PatchTransformationRecord(
    val offset: Long,
    val length: Long,
    val originalSha256: String,
    val replacementSha256: String,
    val sourceArtifactId: String,
    val targetModel: String,
    val targetHardwareRevision: String,
    val reason: String,
    val provenanceRef: String,
)

data class ReconstructionCandidateReport(
    val candidateId: String,
    val offlineResearchValid: Boolean,
    val targetModel: String,
    val targetHardwareRevision: String,
    val installGateDecision: SafetyControllerDecision,
    val violations: List<String>,
    val transformations: List<PatchTransformationRecord>,
)

/**
 * Strictly offline isolated reconstruction research evaluator.
 * - Rejects cross-model or cross-hardware-revision binary transplants.
 * - Blocks edits overlapping any protected firmware region (`OTP`, `FACTORY_CALIBRATION`, etc.).
 * - Always routes installation evaluation through [UniversalOperationSafetyController],
 *   permanently returning `BLOCKED_BY_SIGNATURE_REQUIREMENTS` without verified signing authority.
 */
object FirmwareReconstructionEvaluator {
    fun evaluateCandidate(
        candidateId: String,
        sourceManifest: FirmwareArtifactManifest,
        regionMap: List<FirmwareRegionMapEntry>,
        transformations: List<PatchTransformationRecord>,
        safetyController: UniversalOperationSafetyController,
        hasVendorSigningAuthority: Boolean = false,
    ): ReconstructionCandidateReport {
        val violations = mutableListOf<String>()
        if (transformations.isEmpty()) {
            violations += "At least one PatchTransformationRecord is required"
        }
        transformations.forEachIndexed { idx, patch ->
            if (patch.sourceArtifactId != sourceManifest.artifactId) {
                violations += "Patch[$idx] sourceArtifactId '${patch.sourceArtifactId}' does not match '${sourceManifest.artifactId}'"
            }
            if (!patch.targetModel.equals(sourceManifest.exactModel, ignoreCase = true)) {
                violations += "CROSS_MODEL_TRANSPLANT_BLOCKED: patch target '${patch.targetModel}' != source '${sourceManifest.exactModel}'"
            }
            if (!patch.targetHardwareRevision.equals(sourceManifest.hardwareRevision, ignoreCase = true)) {
                violations += "CROSS_REVISION_TRANSPLANT_BLOCKED: patch rev '${patch.targetHardwareRevision}' != source '${sourceManifest.hardwareRevision}'"
            }
            if (patch.offset < 0L || patch.length <= 0L) {
                violations += "Patch[$idx] invalid offset/length (${patch.offset}, ${patch.length})"
            } else {
                val patchEnd = patch.offset + patch.length
                val overlapping = regionMap.filter { entry ->
                    patch.offset < entry.endOffsetExclusive && patchEnd > entry.startOffset
                }
                if (overlapping.isEmpty()) {
                    violations += "PROTECTED_REGION_BLOCKED: Patch[$idx] targets unmapped/UNKNOWN_CONTROL_REGION"
                } else {
                    overlapping.filter { it.region.isProtected }.forEach { entry ->
                        violations += "PROTECTED_REGION_BLOCKED: Patch[$idx] overlaps ${entry.region.name} [${entry.startOffset}..${entry.endOffsetExclusive})"
                    }
                }
            }
        }

        // Installation gate is ALWAYS routed through UniversalOperationSafetyController
        val installDecision = if (!hasVendorSigningAuthority) {
            safetyController.request(
                SafetyOperationRequest(
                    operationId = "wp11_install_$candidateId",
                    requestedOperation = "firmware_install_candidate",
                    targetRegionOrComponent = "${sourceManifest.exactModel}:${sourceManifest.hardwareRevision}",
                    reason = "Offline reconstruction candidate installation gate check",
                    evidence = sourceManifest.evidenceReferences.firstOrNull() ?: "offline_research_only",
                    recoveryPath = "unverified",
                    mode = OperationMode.DESTRUCTIVE_OR_IRREVERSIBLE,
                    riskClass = OperationRiskClass.CRITICAL,
                    backupClassification = sourceManifest.acquisitionLevel,
                ),
            )
        } else {
            SafetyControllerDecision(
                state = OperationLifecycle.BLOCKED_BY_SIGNATURE_REQUIREMENTS,
                reason = "Modified firmware installation remains blocked until independent recovery and device-acceptance proof exist",
            )
        }

        return ReconstructionCandidateReport(
            candidateId = candidateId,
            offlineResearchValid = violations.isEmpty(),
            targetModel = sourceManifest.exactModel,
            targetHardwareRevision = sourceManifest.hardwareRevision,
            installGateDecision = installDecision,
            violations = violations,
            transformations = transformations,
        )
    }
}
