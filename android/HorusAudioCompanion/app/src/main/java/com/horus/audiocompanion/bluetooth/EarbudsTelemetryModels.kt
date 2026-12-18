package com.horus.audiocompanion.bluetooth

import com.horus.audiocompanion.media.iptv.HorusMiniJson

/**
 * Authoritative provenance tag required on every displayed earbuds telemetry field.
 * Never invent values: any unread/unexposed field MUST carry [UNKNOWN].
 */
enum class TelemetrySource(val shortCode: String) {
    GATT_STANDARD_BAS("GATT 0x180F"),
    GATT_STANDARD_DIS("GATT 0x180A"),
    VENDOR_PROTOCOL("Vendor Protocol"),
    FAST_PAIR_ADVERTISEMENT("Fast Pair 0xFE2C"),
    AUDIO_MANAGER_HEADSET("Android Audio/BT API"),
    UNKNOWN("UNKNOWN"),
}

enum class LidEventState {
    OPEN_VERIFIED,
    CLOSED_OR_SILENT,
    UNKNOWN,
}

enum class IdentificationStage {
    FAST_PAIR_MODEL_ID,
    CATALOG_EXACT_NAME,
    NAME_OR_OUI_HEURISTIC,
    UNKNOWN_FALLBACK,
}

data class SourcedField<T>(
    val value: T?,
    val source: TelemetrySource,
    val detail: String = "",
) {
    val isExposed: Boolean get() = value != null && source != TelemetrySource.UNKNOWN
}

enum class BluetoothCodecPreference(val displayName: String) {
    SYSTEM_DEFAULT("System Default"),
    SBC("SBC"),
    AAC("AAC"),
    APTX("aptX"),
    APTX_HD("aptX HD"),
    LDAC("LDAC"),
    LC3("LC3"),
}

/**
 * Per-device saved audio profile persisted in DataStore keyed by device MAC or catalog model ID.
 * Note: [preferredCodec] is an advisory preference; HORUS never claims to force OS-unsupported codecs.
 */
data class PerDeviceAudioProfile(
    val deviceKey: String,
    val deviceDisplayName: String,
    val eqPresetName: String = "OPEN_FIT_BALANCED",
    val eqBandsDb: List<Float> = List(10) { 0.0f },
    val preampDb: Float = 0.0f,
    val boostCapDb: Float = 64.0f,
    val preferredCodec: BluetoothCodecPreference = BluetoothCodecPreference.SYSTEM_DEFAULT,
    val updatedEpochMs: Long = 0L,
) {
    fun normalized(): PerDeviceAudioProfile {
        val safeBands = (0 until 10).map { i ->
            val raw = eqBandsDb.getOrNull(i) ?: 0.0f
            if (raw.isFinite()) raw.coerceIn(-12.0f, 12.0f) else 0.0f
        }
        return copy(
            deviceKey = deviceKey.trim().uppercase(),
            preampDb = if (preampDb.isFinite()) preampDb.coerceIn(-12.0f, 12.0f) else 0.0f,
            boostCapDb = if (boostCapDb.isFinite()) boostCapDb.coerceIn(0.0f, 120.0f) else 64.0f,
            eqBandsDb = safeBands,
        )
    }
}

object PerDeviceProfileCodec {
    private const val SCHEMA_VERSION = 1

    fun encodeMap(profiles: Map<String, PerDeviceAudioProfile>): String {
        val entriesJson = profiles.values.sortedBy { it.deviceKey }.joinToString(",") { raw ->
            val p = raw.normalized()
            val bands = p.eqBandsDb.joinToString(",") { "%.2f".format(java.util.Locale.US, it) }
            val safeKey = escapeJson(p.deviceKey)
            val safeName = escapeJson(p.deviceDisplayName)
            val safePreset = escapeJson(p.eqPresetName)
            """{"device_key":"$safeKey","device_name":"$safeName","eq_preset":"$safePreset","eq_bands":[$bands],"preamp_db":${"%.2f".format(java.util.Locale.US, p.preampDb)},"boost_cap_db":${"%.2f".format(java.util.Locale.US, p.boostCapDb)},"preferred_codec":"${p.preferredCodec.name}","updated_ms":${p.updatedEpochMs}}"""
        }
        return """{"schema_version":$SCHEMA_VERSION,"profiles":[$entriesJson]}"""
    }

    fun decodeMap(rawJson: String?): Map<String, PerDeviceAudioProfile> {
        if (rawJson.isNullOrBlank()) return emptyMap()
        val root = HorusMiniJson.parse(rawJson) as? Map<*, *> ?: return emptyMap()
        val list = root["profiles"] as? List<*> ?: return emptyMap()
        val out = LinkedHashMap<String, PerDeviceAudioProfile>()
        for (item in list) {
            val obj = item as? Map<*, *> ?: continue
            val key = obj["device_key"]?.toString()?.trim()?.uppercase().orEmpty()
            if (key.isEmpty()) continue
            val bands = (obj["eq_bands"] as? List<*>)?.mapNotNull { (it as? Number)?.toFloat() }.orEmpty()
            val codec = obj["preferred_codec"]?.toString()
                ?.let { runCatching { BluetoothCodecPreference.valueOf(it) }.getOrNull() }
                ?: BluetoothCodecPreference.SYSTEM_DEFAULT
            val profile = PerDeviceAudioProfile(
                deviceKey = key,
                deviceDisplayName = obj["device_name"]?.toString()?.trim().orEmpty().ifEmpty { key },
                eqPresetName = obj["eq_preset"]?.toString()?.trim().orEmpty().ifEmpty { "OPEN_FIT_BALANCED" },
                eqBandsDb = if (bands.size == 10) bands else List(10) { 0.0f },
                preampDb = (obj["preamp_db"] as? Number)?.toFloat() ?: 0.0f,
                boostCapDb = (obj["boost_cap_db"] as? Number)?.toFloat() ?: 20.0f,
                preferredCodec = codec,
                updatedEpochMs = (obj["updated_ms"] as? Number)?.toLong() ?: 0L,
            ).normalized()
            out[profile.deviceKey] = profile
        }
        return out
    }

    private fun escapeJson(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")
}
