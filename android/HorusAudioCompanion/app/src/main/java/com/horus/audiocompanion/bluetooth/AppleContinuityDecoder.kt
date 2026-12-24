package com.horus.audiocompanion.bluetooth

import com.horus.earbudscore.AppleContinuityCoreAdapter
import com.horus.earbudscore.BatteryComponent
import com.horus.earbudscore.BluetoothAssignedNumbers

enum class AppleContinuityStatus {
    SUCCESS,
    NOT_PROXIMITY_PAIRING,
    MALFORMED_SHORT,
}

data class AppleContinuityPayload(
    val status: AppleContinuityStatus,
    val modelIdHex: String? = null,
    val modelName: String? = null,
    val left: BatterySlot? = null,
    val right: BatterySlot? = null,
    val caseSlot: BatterySlot? = null,
    val lidOpen: Boolean? = null,
    val lidEvent: LidEventState = LidEventState.UNKNOWN,
)

/**
 * Android app adapter delegating Apple Continuity (0x004C, type 0x07) byte parsing
 * to [:earbuds-core] [AppleContinuityCoreAdapter] (single source of truth).
 * Unknown 0x0F nibbles / out-of-range values ALWAYS map to `levelPercent = null, charging = null`.
 */
object AppleContinuityDecoder {
    const val APPLE_MANUFACTURER_ID = BluetoothAssignedNumbers.COMPANY_ID_APPLE
    private val coreAdapter = AppleContinuityCoreAdapter()

    fun decode(manufacturerData: ByteArray?): AppleContinuityPayload {
        if (manufacturerData == null) {
            return AppleContinuityPayload(AppleContinuityStatus.MALFORMED_SHORT)
        }
        val core = coreAdapter.parseTelemetry(manufacturerData, observedAtEpochMs = 0L)
        if (!core.accepted) {
            val err = core.errorReason.orEmpty()
            val status = if (err.startsWith("NOT_PROXIMITY_PAIRING")) {
                AppleContinuityStatus.NOT_PROXIMITY_PAIRING
            } else {
                AppleContinuityStatus.MALFORMED_SHORT
            }
            return AppleContinuityPayload(status)
        }

        val id = core.identityUpdate
        val modelHex = id?.catalogModelId?.removePrefix("APPLE_")
        val modelName = id?.exactModelName ?: modelHex?.let { "Apple / Beats Audio (0x$it)" }
        val byComp = core.batteryReadings.associateBy { it.component }
        val left = byComp[BatteryComponent.LEFT_EARBUD]?.let {
            BatterySlot(rawByte = it.percent?.div(10) ?: 0x0F, levelPercent = it.percent, charging = it.isCharging)
        }
        val right = byComp[BatteryComponent.RIGHT_EARBUD]?.let {
            BatterySlot(rawByte = it.percent?.div(10) ?: 0x0F, levelPercent = it.percent, charging = it.isCharging)
        }
        val caseSlot = byComp[BatteryComponent.CHARGING_CASE]?.let {
            BatterySlot(rawByte = it.percent?.div(10) ?: 0x0F, levelPercent = it.percent, charging = it.isCharging)
        }
        val lidOpen = core.lidOpen
        return AppleContinuityPayload(
            status = AppleContinuityStatus.SUCCESS,
            modelIdHex = modelHex,
            modelName = modelName,
            left = left,
            right = right,
            caseSlot = caseSlot,
            lidOpen = lidOpen,
            lidEvent = when (lidOpen) {
                true -> LidEventState.OPEN_VERIFIED
                false -> LidEventState.CLOSED_OR_SILENT
                null -> LidEventState.UNKNOWN
            },
        )
    }
}
