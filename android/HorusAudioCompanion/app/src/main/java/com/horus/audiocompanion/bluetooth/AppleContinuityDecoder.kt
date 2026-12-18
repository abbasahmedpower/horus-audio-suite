package com.horus.audiocompanion.bluetooth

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
 * Clean-room Apple Continuity Proximity Pairing (0x004C, message type 0x07) decoder
 * for AirPods & Beats BLE advertisements.
 * Zero GPL code; 0x0F nibbles / out-of-range values ALWAYS map to `null` (Unavailable).
 */
object AppleContinuityDecoder {
    const val APPLE_MANUFACTURER_ID = 0x004C
    private const val PROXIMITY_PAIRING_TYPE = 0x07
    private const val MIN_LENGTH = 9

    private val modelNames = mapOf(
        0x2002 to "Apple AirPods (1st Gen)",
        0x200F to "Apple AirPods (2nd Gen)",
        0x2013 to "Apple AirPods (3rd Gen)",
        0x2019 to "Apple AirPods (4th Gen)",
        0x201B to "Apple AirPods (4th Gen ANC)",
        0x200E to "Apple AirPods Pro",
        0x2014 to "Apple AirPods Pro (2nd Gen)",
        0x2024 to "Apple AirPods Pro (2nd Gen USB-C)",
        0x200A to "Apple AirPods Max",
        0x201F to "Apple AirPods Max (USB-C)",
        0x2010 to "Beats Flex",
        0x200B to "Powerbeats Pro",
        0x2011 to "Beats Studio Buds",
        0x2016 to "Beats Studio Buds+",
        0x2012 to "Beats Fit Pro",
        0x2017 to "Beats Studio Pro",
    )

    fun decode(manufacturerData: ByteArray?): AppleContinuityPayload {
        if (manufacturerData == null || manufacturerData.size < 2) {
            return AppleContinuityPayload(AppleContinuityStatus.MALFORMED_SHORT)
        }
        val msgType = manufacturerData[0].toInt() and 0xFF
        if (msgType != PROXIMITY_PAIRING_TYPE) {
            return AppleContinuityPayload(AppleContinuityStatus.NOT_PROXIMITY_PAIRING)
        }
        if (manufacturerData.size < MIN_LENGTH) {
            return AppleContinuityPayload(AppleContinuityStatus.MALFORMED_SHORT)
        }

        val modelLow = manufacturerData[3].toInt() and 0xFF
        val modelHigh = manufacturerData[4].toInt() and 0xFF
        val modelId = (modelHigh shl 8) or modelLow
        val modelHex = "%04X".format(modelId)
        val modelName = modelNames[modelId] ?: "Apple / Beats Audio (0x$modelHex)"

        val statusFlags = manufacturerData[5].toInt() and 0xFF
        val leftIsPrimary = (statusFlags and 0x20) != 0

        val podsByte = manufacturerData[6].toInt() and 0xFF
        val primaryNibble = (podsByte shr 4) and 0x0F
        val secondaryNibble = podsByte and 0x0F

        val caseAndChargeByte = manufacturerData[7].toInt() and 0xFF
        val caseNibble = caseAndChargeByte and 0x0F
        val chargeFlags = (caseAndChargeByte shr 4) and 0x0F

        val primaryCharging = (chargeFlags and 0x01) != 0
        val secondaryCharging = (chargeFlags and 0x02) != 0
        val caseCharging = (chargeFlags and 0x04) != 0

        val leftNibble = if (leftIsPrimary) primaryNibble else secondaryNibble
        val rightNibble = if (leftIsPrimary) secondaryNibble else primaryNibble
        val leftCharging = if (leftIsPrimary) primaryCharging else secondaryCharging
        val rightCharging = if (leftIsPrimary) secondaryCharging else primaryCharging

        val lidByte = manufacturerData[8].toInt() and 0xFF
        val isLidClosed = (lidByte and 0x08) != 0
        val lidOpen = !isLidClosed

        return AppleContinuityPayload(
            status = AppleContinuityStatus.SUCCESS,
            modelIdHex = modelHex,
            modelName = modelName,
            left = decodeNibble(leftNibble, leftCharging),
            right = decodeNibble(rightNibble, rightCharging),
            caseSlot = decodeNibble(caseNibble, caseCharging),
            lidOpen = lidOpen,
            lidEvent = if (lidOpen) LidEventState.OPEN_VERIFIED else LidEventState.CLOSED_OR_SILENT,
        )
    }

    private fun decodeNibble(nibble: Int, charging: Boolean): BatterySlot {
        val level = if (nibble in 0..10) nibble * 10 else null
        return BatterySlot(rawByte = nibble, levelPercent = level, charging = charging)
    }
}
