package com.horus.earbudscore

/**
 * WP-03.01 Clean-Room Vendor Adapter Contracts, Universal SafetyGate, and Bounded Frame Parser.
 */
enum class AdapterVerificationLevel {
    RESEARCH_ONLY,
    PARSER_TESTED,
    READ_ONLY_VERIFIED,
    CONTROL_VERIFIED,
    DEVICE_VERIFIED,
}

data class ProtocolAdapterDescriptor(
    val adapterId: String,
    val vendorName: String,
    val supportedModelIds: Set<String>,
    val supportedFirmwareRange: String? = null,
    val requiredTransports: Set<DeviceTransport>,
    val verificationLevel: AdapterVerificationLevel,
    val readOnlyByDefault: Boolean = true,
)

data class WriteOperationDescriptor(
    val adapterId: String,
    val vendorName: String,
    val modelScope: String,
    val firmwareScope: String,
    val commandId: String,
    val protocolName: String,
    val riskLevel: RiskLevel,
    val reversible: Boolean,
    val requiresUserConsent: Boolean = true,
    val timeoutMs: Long = 3_000L,
    val maxRetries: Int = 1,
)

interface EarbudProtocolAdapter {
    val descriptor: ProtocolAdapterDescriptor
    fun declaredWriteOperations(): List<WriteOperationDescriptor> = emptyList()
    fun canHandle(identity: DeviceIdentity, rawManufacturerId: Int?, serviceUuids: Set<String>): Boolean
    fun parseTelemetry(
        payload: ByteArray,
        observedAtEpochMs: Long,
    ): AdapterTelemetryParseResult
}

data class AdapterTelemetryParseResult(
    val accepted: Boolean,
    val identityUpdate: DeviceIdentity? = null,
    val batteryReadings: List<BatteryReading> = emptyList(),
    val lidOpen: Boolean? = null,
    val errorReason: String? = null,
)

/**
 * Static registry of known adapters — zero dynamic class loading or untrusted plugins.
 */
class ProtocolAdapterRegistry(adapters: List<EarbudProtocolAdapter> = emptyList()) {
    private val registered = linkedMapOf<String, EarbudProtocolAdapter>()

    init {
        adapters.forEach { register(it) }
    }

    fun register(adapter: EarbudProtocolAdapter) {
        registered[adapter.descriptor.adapterId] = adapter
    }

    fun findById(adapterId: String): EarbudProtocolAdapter? = registered[adapterId]

    fun allAdapters(): List<EarbudProtocolAdapter> = registered.values.toList()

    fun matchAdapters(
        identity: DeviceIdentity,
        rawManufacturerId: Int? = null,
        serviceUuids: Set<String> = emptySet(),
    ): List<EarbudProtocolAdapter> =
        registered.values
            .filter { it.canHandle(identity, rawManufacturerId, serviceUuids) }
            .sortedByDescending { it.descriptor.verificationLevel.ordinal }
}

/**
 * WP-03.01 Universal SafetyGate:
 * - Default mode is READ_ONLY.
 * - Permanently hard-blocks firmware flashing / DFU / bootloader writes / unknown-device writes.
 * - Requires registered adapter + CONTROL_VERIFIED or DEVICE_VERIFIED + declared WriteOperationDescriptor.
 */
class UniversalSafetyGate(
    private val adapterRegistry: ProtocolAdapterRegistry,
) {
    fun evaluateWrite(
        device: ConnectedAudioDevice,
        adapterId: String,
        commandId: String,
        userConsented: Boolean,
    ): SafetyDecision {
        if (device.identity.confidence == DeviceIdentityConfidence.UNKNOWN_DEVICE ||
            device.identity.confidence == DeviceIdentityConfidence.GENERIC_AUDIO_DEVICE
        ) {
            return SafetyDecision(false, "BLOCKED: Unknown/generic devices are strictly READ_ONLY")
        }
        val adapter = adapterRegistry.findById(adapterId)
            ?: return SafetyDecision(false, "BLOCKED: Adapter '$adapterId' is not registered")

        if (adapter.descriptor.verificationLevel.ordinal < AdapterVerificationLevel.CONTROL_VERIFIED.ordinal) {
            return SafetyDecision(
                false,
                "BLOCKED: Adapter '${adapter.descriptor.adapterId}' is ${adapter.descriptor.verificationLevel.name} (READ_ONLY)",
            )
        }
        val op = adapter.declaredWriteOperations().firstOrNull { it.commandId == commandId }
            ?: return SafetyDecision(false, "BLOCKED: Undeclared command '$commandId' rejected")

        if (op.riskLevel == RiskLevel.FIRMWARE_FLASH) {
            return SafetyDecision(false, "BLOCKED: Firmware flashing / DFU is permanently hard-blocked")
        }
        if (op.requiresUserConsent && !userConsented) {
            return SafetyDecision(false, "BLOCKED: Explicit user consent required for '$commandId'")
        }
        return SafetyDecision(true, "ALLOWED: Verified write '$commandId' on '${adapter.descriptor.adapterId}'")
    }
}

sealed class FrameParseOutcome {
    data class CompleteFrame(val payload: ByteArray) : FrameParseOutcome()
    data object NeedMoreData : FrameParseOutcome()
    data class Rejected(val reason: String) : FrameParseOutcome()
}

/**
 * Bounded RFCOMM / byte-stream frame parser (WP-03 Section 10.3):
 * Handles partial reads, oversized packets, invalid headers, checksum validation, and resynchronization.
 * Frame layout: [header0, header1, lengthLo, payload..., xorChecksum]
 */
class BoundedFrameParser(
    private val header0: Byte,
    private val header1: Byte,
    private val maxPayloadLength: Int = 256,
) {
    private val buffer = ArrayList<Byte>(maxPayloadLength + 8)

    fun feed(chunk: ByteArray): List<FrameParseOutcome> {
        val results = mutableListOf<FrameParseOutcome>()
        for (b in chunk) {
            buffer.add(b)
            if (buffer.size > maxPayloadLength + 16) {
                buffer.clear()
                results += FrameParseOutcome.Rejected("BUFFER_OVERFLOW_RESET")
            }
        }

        while (buffer.size >= 4) {
            // Resynchronize to header
            if (buffer[0] != header0 || buffer[1] != header1) {
                buffer.removeAt(0)
                continue
            }
            val payloadLen = buffer[2].toInt() and 0xFF
            if (payloadLen == 0 || payloadLen > maxPayloadLength) {
                buffer.removeAt(0)
                results += FrameParseOutcome.Rejected("INVALID_PAYLOAD_LENGTH($payloadLen)")
                continue
            }
            val totalFrameLen = 3 + payloadLen + 1 // 2 header + 1 len + payload + 1 xor checksum
            if (buffer.size < totalFrameLen) {
                results += FrameParseOutcome.NeedMoreData
                break
            }
            val payload = ByteArray(payloadLen) { idx -> buffer[3 + idx] }
            val receivedChecksum = buffer[3 + payloadLen]
            var computed = (header0.toInt() xor header1.toInt() xor payloadLen)
            for (p in payload) computed = computed xor p.toInt()
            if ((computed and 0xFF) != (receivedChecksum.toInt() and 0xFF)) {
                buffer.removeAt(0)
                results += FrameParseOutcome.Rejected("CHECKSUM_MISMATCH")
                continue
            }
            repeat(totalFrameLen) { buffer.removeAt(0) }
            results += FrameParseOutcome.CompleteFrame(payload)
        }
        return results
    }

    fun reset() = buffer.clear()
}
