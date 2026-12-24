package com.horus.earbudscore

/**
 * Verified Bluetooth SIG Assigned Numbers & Public Specification Identifiers (WP-03.02).
 * Strictly separates Service UUIDs, Characteristic UUIDs, Company IDs, and Classic SDP classes.
 */
object BluetoothAssignedNumbers {
    // BLE Service UUIDs (16-bit & 128-bit)
    const val FAST_PAIR_SERVICE_UUID_16 = 0xFE2C
    const val FAST_PAIR_SERVICE_UUID = "0000fe2c-0000-1000-8000-00805f9b34fb"
    const val BATTERY_SERVICE_UUID = "0000180f-0000-1000-8000-00805f9b34fb"
    const val DEVICE_INFO_SERVICE_UUID = "0000180a-0000-1000-8000-00805f9b34fb"

    // BLE Characteristic UUIDs
    const val BATTERY_LEVEL_CHAR_UUID = "00002a19-0000-1000-8000-00805f9b34fb"
    const val PNP_ID_GATT_CHAR_UUID = "00002a50-0000-1000-8000-00805f9b34fb"

    // Bluetooth Classic SDP Service Class (distinct from GATT 0x2A50!)
    const val CLASSIC_SDP_PNP_INFO_SERVICE_CLASS = 0x1200

    // Bluetooth SIG Company Identifiers (strictly NOT service UUIDs)
    const val COMPANY_ID_APPLE = 0x004C
    const val COMPANY_ID_BOSE = 0x009E
    const val COMPANY_ID_GOOGLE = 0x00E0
    const val COMPANY_ID_XIAOMI = 0x038F
}

data class GattPnpId(
    val vendorIdSource: Int,
    val vendorId: Int,
    val productId: Int,
    val productVersion: Int,
)

object StandardGattPnpParser {
    /**
     * Parses Bluetooth SIG GATT PnP ID characteristic (0x2A50): 7 bytes little-endian.
     * [vendorIdSource(1), vendorId(2), productId(2), productVersion(2)]
     */
    fun parse(bytes: ByteArray?): GattPnpId? {
        if (bytes == null || bytes.size != 7) return null
        val src = bytes[0].toInt() and 0xFF
        if (src != 1 && src != 2) return null // 1 = Bluetooth SIG, 2 = USB-IF
        val vid = (bytes[1].toInt() and 0xFF) or ((bytes[2].toInt() and 0xFF) shl 8)
        val pid = (bytes[3].toInt() and 0xFF) or ((bytes[4].toInt() and 0xFF) shl 8)
        val ver = (bytes[5].toInt() and 0xFF) or ((bytes[6].toInt() and 0xFF) shl 8)
        return GattPnpId(src, vid, pid, ver)
    }
}

object StandardGattBatteryParser {
    /**
     * Parses Bluetooth SIG Battery Level characteristic (0x2A19): 1 byte 0..100.
     * Does NOT assume left/right/case unless the caller supplies verified component mapping.
     */
    fun parse(
        bytes: ByteArray?,
        component: BatteryComponent = BatteryComponent.UNKNOWN_COMPONENT,
        observedAtEpochMs: Long,
    ): BatteryReading {
        if (bytes == null || bytes.isEmpty()) {
            return BatteryReading(component, null, null, TelemetrySource.GATT_STANDARD, observedAtEpochMs, freshness = BatteryFreshness.UNAVAILABLE, statusNote = "EMPTY_GATT_PAYLOAD")
        }
        val pct = bytes[0].toInt() and 0xFF
        if (pct !in 0..100) {
            return BatteryReading(component, null, null, TelemetrySource.GATT_STANDARD, observedAtEpochMs, freshness = BatteryFreshness.UNAVAILABLE, statusNote = "OUT_OF_RANGE($pct)")
        }
        return BatteryReading(
            component = component,
            percent = pct,
            isCharging = null,
            source = TelemetrySource.GATT_STANDARD,
            observedAtEpochMs = observedAtEpochMs,
            confidence = 0.85f,
            freshness = BatteryFreshness.LIVE,
        )
    }
}

/**
 * Clean-room Google Fast Pair (0xFE2C) parser in earbuds-core (WP-03.02).
 * Handles 3-byte discoverable Model ID and non-discoverable Battery Notification LTV (types 0x3 / 0x4).
 * 0x7F (127) and >100 map strictly to null (UNAVAILABLE).
 */
object StandardFastPairParser {
    fun parse(payload: ByteArray?, observedAtEpochMs: Long): AdapterTelemetryParseResult {
        if (payload == null || payload.size < 3) {
            return AdapterTelemetryParseResult(accepted = false, errorReason = "FAST_PAIR_SHORT_PAYLOAD")
        }
        if (payload.size == 3) {
            val modelHex = payload.joinToString("") { "%02x".format(it) }
            val id = DeviceIdentity(
                manufacturer = null,
                productFamily = null,
                exactModelName = null,
                catalogModelId = modelHex,
                advertisedName = null,
                confidence = DeviceIdentityConfidence.PROBABLE_MODEL,
                evidence = listOf(
                    DeviceIdentityEvidence(
                        source = TelemetrySource.FAST_PAIR_ADVERTISEMENT,
                        signalType = "FAST_PAIR_MODEL_ID_24BIT",
                        rawValueRedacted = "0x$modelHex",
                        observedAtEpochMs = observedAtEpochMs,
                        confidenceContribution = DeviceIdentityConfidence.PROBABLE_MODEL,
                    ),
                ),
            )
            return AdapterTelemetryParseResult(accepted = true, identityUpdate = id)
        }

        val readingsByComp = linkedMapOf<BatteryComponent, BatteryReading>()
        var lidOpen: Boolean? = null
        var idx = 1
        while (idx < payload.size) {
            val header = payload[idx].toInt() and 0xFF
            val len = (header shr 4) and 0x0F
            val type = header and 0x0F
            idx++
            if (len == 0) continue
            if (idx + len > payload.size) {
                return AdapterTelemetryParseResult(accepted = false, errorReason = "FAST_PAIR_TRUNCATED_LTV")
            }
            if (type == 0x3 || type == 0x4) {
                if (len > 3) {
                    return AdapterTelemetryParseResult(accepted = false, errorReason = "FAST_PAIR_INVALID_BATTERY_LEN($len)")
                }
                lidOpen = (type == 0x3)
                val components = listOf(
                    BatteryComponent.LEFT_EARBUD,
                    BatteryComponent.RIGHT_EARBUD,
                    BatteryComponent.CHARGING_CASE,
                )
                for (i in 0 until len) {
                    val raw = payload[idx + i].toInt() and 0xFF
                    val charging = (raw and 0x80) != 0
                    val lvl = raw and 0x7F
                    val pct = if (lvl == 0x7F || lvl > 100) null else lvl
                    readingsByComp[components[i]] = BatteryReading(
                        component = components[i],
                        percent = pct,
                        isCharging = if (pct != null) charging else null,
                        source = TelemetrySource.FAST_PAIR_ADVERTISEMENT,
                        observedAtEpochMs = observedAtEpochMs,
                        confidence = if (pct != null) 0.90f else null,
                        freshness = if (pct != null) BatteryFreshness.LIVE else BatteryFreshness.UNAVAILABLE,
                        statusNote = if (pct == null) "FAST_PAIR_SENTINEL_UNAVAILABLE" else null,
                    )
                }
            }
            idx += len
        }
        val readings = readingsByComp.values.toList()
        return AdapterTelemetryParseResult(
            accepted = readings.isNotEmpty(),
            batteryReadings = readings,
            lidOpen = lidOpen,
            errorReason = if (readings.isEmpty()) "NO_FAST_PAIR_BATTERY_TLV" else null,
        )
    }
}

/**
 * Generic Bluetooth Audio Read-Only Adapter (WP-03.02).
 * Handles unknown/generic devices safely with standard GATT Battery Service and zero vendor writes.
 */
class GenericBluetoothAudioAdapter : EarbudProtocolAdapter {
    override val descriptor = ProtocolAdapterDescriptor(
        adapterId = "horus.generic.bt.audio.v1",
        vendorName = "Generic",
        supportedModelIds = emptySet(),
        requiredTransports = setOf(DeviceTransport.BLE_GATT, DeviceTransport.BLUETOOTH_CLASSIC_A2DP),
        verificationLevel = AdapterVerificationLevel.READ_ONLY_VERIFIED,
        readOnlyByDefault = true,
    )

    override fun canHandle(identity: DeviceIdentity, rawManufacturerId: Int?, serviceUuids: Set<String>): Boolean = true

    override fun parseTelemetry(payload: ByteArray, observedAtEpochMs: Long): AdapterTelemetryParseResult {
        val reading = StandardGattBatteryParser.parse(payload, BatteryComponent.UNKNOWN_COMPONENT, observedAtEpochMs)
        return AdapterTelemetryParseResult(
            accepted = reading.isNumericAvailable,
            batteryReadings = listOf(reading),
            errorReason = reading.statusNote,
        )
    }
}

/**
 * Clean-room Apple Continuity Proximity Pairing (0x004C, type 0x07) Read-Only Core Adapter (WP-03.04).
 * - Reverse-engineered advertisement observation only; NOT an official Apple API.
 * - Unknown battery nibbles (0x0F or >10) ALWAYS map to null (UNAVAILABLE).
 * - Zero speculative AACP/L2CAP ANC writes, zero Find My claims, zero firmware updates.
 */
class AppleContinuityCoreAdapter : EarbudProtocolAdapter {
    override val descriptor = ProtocolAdapterDescriptor(
        adapterId = "horus.apple.continuity.readonly.v1",
        vendorName = "Apple / Beats",
        supportedModelIds = KNOWN_MODELS.keys.map { "%04X".format(it) }.toSet(),
        requiredTransports = setOf(DeviceTransport.BLE_ADVERTISEMENT),
        verificationLevel = AdapterVerificationLevel.PARSER_TESTED,
        readOnlyByDefault = true,
    )

    override fun canHandle(identity: DeviceIdentity, rawManufacturerId: Int?, serviceUuids: Set<String>): Boolean =
        rawManufacturerId == BluetoothAssignedNumbers.COMPANY_ID_APPLE

    override fun parseTelemetry(payload: ByteArray, observedAtEpochMs: Long): AdapterTelemetryParseResult {
        if (payload.size < 2) {
            return AdapterTelemetryParseResult(accepted = false, errorReason = "CONTINUITY_SHORT_PAYLOAD")
        }
        val msgType = payload[0].toInt() and 0xFF
        if (msgType != 0x07) {
            return AdapterTelemetryParseResult(accepted = false, errorReason = "NOT_PROXIMITY_PAIRING(0x${msgType.toString(16)})")
        }
        if (payload.size < 9) {
            return AdapterTelemetryParseResult(accepted = false, errorReason = "CONTINUITY_SHORT_PAYLOAD")
        }

        val modelId = ((payload[4].toInt() and 0xFF) shl 8) or (payload[3].toInt() and 0xFF)
        val modelHex = "%04X".format(modelId)
        val knownName = KNOWN_MODELS[modelId]
        val confidence = if (knownName != null) {
            DeviceIdentityConfidence.PROBABLE_MODEL
        } else {
            DeviceIdentityConfidence.MANUFACTURER_VERIFIED_MODEL_UNKNOWN
        }

        val statusFlags = payload[5].toInt() and 0xFF
        val primaryIsLeft = (statusFlags and 0x20) != 0
        val podsByte = payload[6].toInt() and 0xFF
        val primaryNibble = (podsByte shr 4) and 0x0F
        val secondaryNibble = podsByte and 0x0F
        val caseChargeByte = payload[7].toInt() and 0xFF
        val caseNibble = caseChargeByte and 0x0F
        val chargeFlags = (caseChargeByte shr 4) and 0x0F

        val leftNibble = if (primaryIsLeft) primaryNibble else secondaryNibble
        val rightNibble = if (primaryIsLeft) secondaryNibble else primaryNibble
        val leftChg = if (primaryIsLeft) (chargeFlags and 0x01) != 0 else (chargeFlags and 0x02) != 0
        val rightChg = if (primaryIsLeft) (chargeFlags and 0x02) != 0 else (chargeFlags and 0x01) != 0
        val caseChg = (chargeFlags and 0x04) != 0
        val lidOpen = ((payload[8].toInt() and 0xFF) and 0x08) == 0

        val readings = listOf(
            nibbleReading(BatteryComponent.LEFT_EARBUD, leftNibble, leftChg, observedAtEpochMs),
            nibbleReading(BatteryComponent.RIGHT_EARBUD, rightNibble, rightChg, observedAtEpochMs),
            nibbleReading(BatteryComponent.CHARGING_CASE, caseNibble, caseChg, observedAtEpochMs),
        )
        val identity = DeviceIdentity(
            manufacturer = "Apple",
            productFamily = if (modelId in BEATS_MODELS) "Beats" else "AirPods",
            exactModelName = knownName,
            catalogModelId = "APPLE_$modelHex",
            advertisedName = knownName,
            confidence = confidence,
            evidence = listOf(
                DeviceIdentityEvidence(
                    source = TelemetrySource.DRIVER_PACK,
                    signalType = "APPLE_CONTINUITY_0x07",
                    rawValueRedacted = "0x$modelHex",
                    observedAtEpochMs = observedAtEpochMs,
                    confidenceContribution = confidence,
                ),
            ),
        )
        return AdapterTelemetryParseResult(
            accepted = true,
            identityUpdate = identity,
            batteryReadings = readings,
            lidOpen = lidOpen,
        )
    }

    private fun nibbleReading(
        component: BatteryComponent,
        nibble: Int,
        charging: Boolean,
        observedAtEpochMs: Long,
    ): BatteryReading {
        val pct = if (nibble in 0..10) nibble * 10 else null
        return BatteryReading(
            component = component,
            percent = pct,
            isCharging = if (pct != null) charging else null,
            source = TelemetrySource.DRIVER_PACK,
            observedAtEpochMs = observedAtEpochMs,
            confidence = if (pct != null) 0.75f else null,
            freshness = if (pct != null) BatteryFreshness.LIVE else BatteryFreshness.UNAVAILABLE,
            statusNote = if (pct == null) "CONTINUITY_NIBBLE_UNKNOWN(0x${nibble.toString(16)})" else null,
        )
    }

    companion object {
        private val BEATS_MODELS = setOf(0x2010, 0x200B, 0x2011, 0x2016, 0x2012, 0x2017)
        private val KNOWN_MODELS = mapOf(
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
    }
}
