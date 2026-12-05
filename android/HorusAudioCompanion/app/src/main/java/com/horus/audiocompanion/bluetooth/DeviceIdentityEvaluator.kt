package com.horus.audiocompanion.bluetooth

enum class IdentityConfidence {
    CONFIRMED_REDMI_BUDS_4_LITE,
    PROBABLE_REDMI_BUDS_4_LITE,
    UNKNOWN_XIAOMI_DEVICE,
    UNKNOWN_BLUETOOTH_DEVICE,
    CONFLICTING_IDENTITY,
}

enum class HorusConnectionState {
    DISCONNECTED,
    SCANNING,
    DISCOVERED,
    IDENTIFIED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    CONNECTION_LOST,
    UNSUPPORTED,
    PERMISSION_REQUIRED,
    BLUETOOTH_DISABLED,
    UNKNOWN_ERROR,
}

enum class MonitoringStatus {
    MONITORING_ENABLED,
    MONITORING_TEMPORARILY_ACTIVE,
    WAITING_FOR_ADVERTISEMENT,
    LAST_OBSERVATION_RECEIVED,
    MONITORING_PAUSED,
    PERMISSION_REQUIRED,
    MONITORING_UNAVAILABLE,
    MONITORING_STOPPED,
}

data class IdentityAssessment(
    val confidence: IdentityConfidence,
    val displayTitle: String,
    val modelNumber: String?,
    val reasons: List<String>,
)

/**
 * Evidence-based device identity classifier.
 * Never classifies a device as Redmi Buds 4 Lite solely from Fast Pair 0xFE2C service UUID.
 */
object DeviceIdentityEvaluator {
    const val XIAOMI_MANUFACTURER_ID = 0x038F

    fun assess(
        deviceName: String?,
        hasFastPairServiceUuid: Boolean,
        fastPairModelIdHex: String?,
        manufacturerIds: Set<Int>,
        classicBondedName: String? = null,
    ): IdentityAssessment {
        val reasons = mutableListOf<String>()
        val nameLower = (deviceName ?: "").trim().lowercase()
        val bondedLower = (classicBondedName ?: "").trim().lowercase()
        val combinedName = "$nameLower $bondedLower".trim()

        val hasRedmiName = combinedName.contains("redmi buds 4 lite") || combinedName.contains("m2231e1")
        val hasOtherBrandName = combinedName.isNotEmpty() && (
            combinedName.contains("airpods") ||
                combinedName.contains("galaxy buds") ||
                combinedName.contains("pixel buds") ||
                combinedName.contains("sony") ||
                combinedName.contains("jbl") ||
                combinedName.contains("soundcore")
            )
        val hasXiaomiMfg = XIAOMI_MANUFACTURER_ID in manufacturerIds
        val normalizedModelId = fastPairModelIdHex?.trim()?.lowercase()
        val hasValidModelIdFormat = normalizedModelId != null && normalizedModelId.matches(Regex("^[0-9a-f]{6}$"))

        if (hasFastPairServiceUuid) reasons.add("Fast Pair 0xFE2C service data present")
        if (hasValidModelIdFormat) reasons.add("Fast Pair Model ID: $normalizedModelId")
        if (hasXiaomiMfg) reasons.add("Xiaomi Manufacturer ID (0x038F)")
        if (hasRedmiName) reasons.add("Device name matches Redmi Buds 4 Lite / M2231E1")

        if (hasRedmiName && hasOtherBrandName) {
            reasons.add("Conflicting brand strings in advertisement/bonded name")
            return IdentityAssessment(
                confidence = IdentityConfidence.CONFLICTING_IDENTITY,
                displayTitle = deviceName ?: "Conflicting Device",
                modelNumber = null,
                reasons = reasons,
            )
        }

        if (hasRedmiName && (hasXiaomiMfg || hasFastPairServiceUuid)) {
            return IdentityAssessment(
                confidence = IdentityConfidence.CONFIRMED_REDMI_BUDS_4_LITE,
                displayTitle = "Redmi Buds 4 Lite",
                modelNumber = "M2231E1",
                reasons = reasons,
            )
        }

        if (hasRedmiName) {
            return IdentityAssessment(
                confidence = IdentityConfidence.PROBABLE_REDMI_BUDS_4_LITE,
                displayTitle = "Redmi Buds 4 Lite",
                modelNumber = "M2231E1",
                reasons = reasons,
            )
        }

        if (hasXiaomiMfg || combinedName.contains("redmi") || combinedName.contains("xiaomi") || combinedName.contains("mi ")) {
            return IdentityAssessment(
                confidence = IdentityConfidence.UNKNOWN_XIAOMI_DEVICE,
                displayTitle = deviceName?.takeIf { it.isNotBlank() } ?: "Unknown Xiaomi Audio Device",
                modelNumber = null,
                reasons = reasons.ifEmpty { listOf("Xiaomi brand/manufacturer signature without M2231E1 match") },
            )
        }

        return IdentityAssessment(
            confidence = IdentityConfidence.UNKNOWN_BLUETOOTH_DEVICE,
            displayTitle = deviceName?.takeIf { it.isNotBlank() } ?: "Unknown Bluetooth Device",
            modelNumber = null,
            reasons = reasons.ifEmpty { listOf("No verified Xiaomi/Redmi identity evidence") },
        )
    }
}
