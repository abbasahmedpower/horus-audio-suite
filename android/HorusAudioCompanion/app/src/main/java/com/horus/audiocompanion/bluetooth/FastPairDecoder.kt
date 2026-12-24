package com.horus.audiocompanion.bluetooth

import com.horus.earbudscore.BatteryComponent
import com.horus.earbudscore.BluetoothAssignedNumbers
import com.horus.earbudscore.StandardFastPairParser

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
    val charging: Boolean?,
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

/**
 * Android app adapter over [:earbuds-core] [StandardFastPairParser] (single source of truth).
 * Preserves backwards-compatible [FastPairPayload] contracts for existing callers.
 */
object FastPairDecoder {
    const val FAST_PAIR_SERVICE_UUID = BluetoothAssignedNumbers.FAST_PAIR_SERVICE_UUID

    fun decodeBatteryByte(byteVal: Int): BatterySlot {
        val unsigned = byteVal and 0xFF
        val chargingFlag = (unsigned and 0x80) != 0
        val rawLevel = unsigned and 0x7F
        val level = if (rawLevel == 0x7F || rawLevel > 100) null else rawLevel
        return BatterySlot(
            rawByte = unsigned,
            levelPercent = level,
            charging = if (level != null) chargingFlag else null,
        )
    }

    fun decode(data: ByteArray): FastPairPayload {
        val hex = data.joinToString(" ") { "%02x".format(it) }
        val core = StandardFastPairParser.parse(data, observedAtEpochMs = 0L)

        if (!core.accepted) {
            val err = core.errorReason.orEmpty()
            val status = when {
                err == "FAST_PAIR_TRUNCATED_LTV" -> FastPairParseStatus.TRUNCATED_PACKET
                err == "FAST_PAIR_SHORT_PAYLOAD" || err.startsWith("FAST_PAIR_INVALID_BATTERY_LEN") ->
                    FastPairParseStatus.INVALID_LENGTH
                else -> FastPairParseStatus.NO_BATTERY_TLV
            }
            val mode = when {
                data.isEmpty() -> "Empty"
                data.size < 3 -> "Malformed"
                else -> "Not-Discoverable (LTV)"
            }
            return FastPairPayload(
                rawHex = hex,
                mode = mode,
                status = status,
                errorReason = core.errorReason,
            )
        }

        if (data.size == 3 && core.identityUpdate != null) {
            return FastPairPayload(
                rawHex = hex,
                mode = "Discoverable",
                status = FastPairParseStatus.NO_BATTERY_TLV,
                modelIdHex = core.identityUpdate?.catalogModelId,
            )
        }

        val byComp = core.batteryReadings.associateBy { it.component }
        val left = byComp[BatteryComponent.LEFT_EARBUD]?.let {
            BatterySlot(rawByte = it.percent ?: 0x7F, levelPercent = it.percent, charging = it.isCharging)
        }
        val right = byComp[BatteryComponent.RIGHT_EARBUD]?.let {
            BatterySlot(rawByte = it.percent ?: 0x7F, levelPercent = it.percent, charging = it.isCharging)
        }
        val caseSlot = byComp[BatteryComponent.CHARGING_CASE]?.let {
            BatterySlot(rawByte = it.percent ?: 0x7F, levelPercent = it.percent, charging = it.isCharging)
        }
        val anyKnown = listOfNotNull(left, right, caseSlot).any { it.isAvailable }
        val status = if (!anyKnown) FastPairParseStatus.UNKNOWN_VALUE else FastPairParseStatus.SUCCESS
        val showBatteryUi = core.lidOpen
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
