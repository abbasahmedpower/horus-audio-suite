package com.horus.audiocompanion.bluetooth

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
        val level = if (rawLevel == 0x7F) null else rawLevel.coerceIn(0, 100)
        return BatterySlot(rawByte = unsigned, levelPercent = level, charging = charging)
    }

    fun decode(data: ByteArray): FastPairPayload {
        val hex = data.joinToString(" ") { "%02x".format(it) }
        if (data.isEmpty()) return FastPairPayload(rawHex = hex, mode = "Empty")
        if (data.size == 3) return FastPairPayload(rawHex = hex, mode = "Discoverable")

        var left: BatterySlot? = null
        var right: BatterySlot? = null
        var caseSlot: BatterySlot? = null

        var idx = 1
        while (idx < data.size) {
            val header = data[idx].toInt() and 0xFF
            val length = (header shr 4) and 0x0F
            val ftype = header and 0x0F
            idx += 1
            if (length == 0) continue
            val end = (idx + length).coerceAtMost(data.size)
            val slice = data.copyOfRange(idx, end)
            idx = end

            if (ftype == 0x3 || ftype == 0x4) {
                if (slice.isNotEmpty()) left = decodeBatteryByte(slice[0].toInt())
                if (slice.size >= 2) right = decodeBatteryByte(slice[1].toInt())
                if (slice.size >= 3) caseSlot = decodeBatteryByte(slice[2].toInt())
            }
        }
        return FastPairPayload(rawHex = hex, mode = "Not-Discoverable (LTV)", left = left, right = right, caseSlot = caseSlot)
    }
}
