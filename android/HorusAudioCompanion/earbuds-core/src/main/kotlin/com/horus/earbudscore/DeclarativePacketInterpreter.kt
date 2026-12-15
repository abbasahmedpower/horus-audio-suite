package com.horus.earbudscore

import java.util.Locale

/** Clean-room interpreter for protocol.json fields: field, byte_offset/offset, mask, sentinels. */
class DeclarativePacketInterpreter private constructor(
    private val fields: List<FieldSpec>,
    private val source: TelemetrySource,
) {
    data class FieldSpec(
        val name: String,
        val offset: Int,
        val mask: Int,
        val sentinels: Set<Int>,
    )

    fun interpret(packet: ByteArray): Map<String, Reading<Int>> = fields.associate { field ->
        val raw = packet.getOrNull(field.offset)?.toInt()?.and(0xFF)
        field.name to when {
            raw == null -> Reading.Unknown("Packet is shorter than offset ${field.offset}")
            (raw and field.mask) in field.sentinels -> Reading.Unavailable("Sentinel 0x${(raw and field.mask).toString(16).uppercase(Locale.US)}", source)
            else -> Reading.Verified(raw and field.mask, source)
        }
    }

    companion object {
        fun fromProtocolJson(json: String, source: TelemetrySource = TelemetrySource.DRIVER_PACK): DeclarativePacketInterpreter {
            val packetBlock = Regex("""\"packets\"\s*:\s*\[(.*)]""", setOf(RegexOption.DOT_MATCHES_ALL)).find(json)?.groupValues?.get(1).orEmpty()
            val objects = Regex("""\{([^{}]*)}""").findAll(packetBlock).map { it.groupValues[1] }.toList()
            val fields = objects.mapNotNull { obj ->
                val name = stringValue(obj, "field") ?: stringValue(obj, "name") ?: return@mapNotNull null
                val offset = intValue(obj, "byte_offset") ?: intValue(obj, "offset") ?: return@mapNotNull null
                val mask = intValue(obj, "mask") ?: 0xFF
                val sentinels = Regex("""\"sentinels\"\s*:\s*\[([^]]*)]""").find(obj)?.groupValues?.get(1)
                    ?.split(',')?.mapNotNull { parseNumber(it.trim()) }?.toSet().orEmpty()
                FieldSpec(name, offset, mask, sentinels)
            }
            require(fields.isNotEmpty()) { "protocol.json contains no valid packet fields" }
            return DeclarativePacketInterpreter(fields, source)
        }

        private fun stringValue(obj: String, key: String): String? =
            Regex("""\"$key\"\s*:\s*\"([^\"]+)\"""").find(obj)?.groupValues?.get(1)

        private fun intValue(obj: String, key: String): Int? =
            Regex("""\"$key\"\s*:\s*([^,}]+)""").find(obj)?.groupValues?.get(1)?.let { parseNumber(it.trim()) }

        private fun parseNumber(value: String): Int? = when {
            value.startsWith("0x", true) -> value.substring(2).toIntOrNull(16)
            else -> value.toIntOrNull()
        }
    }
}
