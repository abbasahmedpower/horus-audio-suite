package com.horus.audiocompanion.bluetooth

enum class FastPairParseStatus {
    SUCCESS,
    TRUNCATED_PACKET,
    NO_BATTERY_TLV,
    UNKNOWN_VALUE,
    INVALID_LENGTH,
}

data class BatterySlot(
    val rawByte: Int,
    val levelPercent: Int?, // null when 0x7F (unavailable/unknown)
    val charging: Boolean,
) {
    val isAvailable: Boolean get() = levelPercent != null
}

data class FastPairPayload(
    val rawHex: String,
    val mode: String,
    val status: FastPairParseStatus,
    val errorReason: String? = null,
    val modelIdHex: String? = null,
    val showBatteryUi: Boolean? = null,
    val lidEvent: LidEventState = LidEventState.UNKNOWN,
    val left: BatterySlot? = null,
    val right: BatterySlot? = null,
    val caseSlot: BatterySlot? = null,
)

object FastPairDecoder {
    const val FAST_PAIR_SERVICE_UUID = "0000fe2c-0000-1000-8000-00805f9b34fb"

    fun decodeBatteryByte(byteVal: Int): BatterySlot {
        val unsigned = byteVal and 0xFF
        val charging = (unsigned and 0x80) != 0
        val rawLevel = unsigned and 0x7F
        // Reject invalid >100 values (except 0x7F = 127 which means unknown/unavailable)
        val level = if (rawLevel == 0x7F || rawLevel > 100) null else rawLevel
        return BatterySlot(rawByte = unsigned, levelPercent = level, charging = charging)
    }

    fun decode(data: ByteArray): FastPairPayload {
        val hex = data.joinToString(" ") { "%02x".format(it) }
        if (data.size < 3) {
            return FastPairPayload(
                rawHex = hex,
                mode = if (data.isEmpty()) "Empty" else "Malformed",
                status = FastPairParseStatus.INVALID_LENGTH,
                errorReason = "Payload length ${data.size} < 3 bytes",
            )
        }
        if (data.size == 3) {
            val modelId = data.joinToString("") { "%02x".format(it) }
            return FastPairPayload(rawHex = hex, mode = "Discoverable", status = FastPairParseStatus.NO_BATTERY_TLV, modelIdHex = modelId)
        }

        var left: BatterySlot? = null
        var right: BatterySlot? = null
        var caseSlot: BatterySlot? = null
        var foundBatteryTlv = false
        var showBatteryUi: Boolean? = null

        var idx = 1
        while (idx < data.size) {
            val header = data[idx].toInt() and 0xFF
            val length = (header shr 4) and 0x0F
            val ftype = header and 0x0F
            idx += 1
            if (length == 0) continue
            if (idx + length > data.size) {
                return FastPairPayload(
                    rawHex = hex,
                    mode = "Not-Discoverable (LTV)",
                    status = FastPairParseStatus.TRUNCATED_PACKET,
                    errorReason = "LTV field type 0x${ftype.toString(16)} length $length exceeds payload bounds",
                )
            }
            val slice = data.copyOfRange(idx, idx + length)
            idx += length

            if (ftype == 0x3 || ftype == 0x4) {
                if (slice.size > 3) {
                    return FastPairPayload(
                        rawHex = hex,
                        mode = "Not-Discoverable (LTV)",
                        status = FastPairParseStatus.INVALID_LENGTH,
                        errorReason = "Battery LTV length ${slice.size} > 3 bytes",
                    )
                }
                foundBatteryTlv = true
                showBatteryUi = ftype == 0x3
                if (slice.isNotEmpty()) left = decodeBatteryByte(slice[0].toInt())
                if (slice.size >= 2) right = decodeBatteryByte(slice[1].toInt())
                if (slice.size >= 3) caseSlot = decodeBatteryByte(slice[2].toInt())
            }
        }

        val anyKnown = listOfNotNull(left, right, caseSlot).any { it.isAvailable }
        val status = when {
            !foundBatteryTlv -> FastPairParseStatus.NO_BATTERY_TLV
            !anyKnown -> FastPairParseStatus.UNKNOWN_VALUE
            else -> FastPairParseStatus.SUCCESS
        }
        val lidEvent = when {
            status != FastPairParseStatus.SUCCESS || showBatteryUi == null -> LidEventState.UNKNOWN
            showBatteryUi -> LidEventState.OPEN_VERIFIED
            else -> LidEventState.CLOSED_OR_SILENT
        }
        return FastPairPayload(
            rawHex = hex,
            mode = "Not-Discoverable (LTV)",
            status = status,
            showBatteryUi = showBatteryUi,
            lidEvent = lidEvent,
            left = left,
            right = right,
            caseSlot = caseSlot,
        )
    }
}
