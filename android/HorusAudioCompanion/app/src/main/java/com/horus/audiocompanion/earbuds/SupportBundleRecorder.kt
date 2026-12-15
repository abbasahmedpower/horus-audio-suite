package com.horus.audiocompanion.earbuds

import com.horus.audiocompanion.bluetooth.BluetoothMacMasker
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class SupportBundleRecorder {
    data class CaptureInput(
        val macAddress: String? = null,
        val rawBleAdvertisements: List<ByteArray> = emptyList(),
        val activeRoute: String? = null,
        val driverMatchScores: Map<String, Int> = emptyMap(),
    )

    suspend fun capture(input: suspend () -> CaptureInput, durationMs: Long = 30_000L): ByteArray {
        require(durationMs in 1..30_000L) { "Capture duration must be 1..30000 ms" }
        delay(durationMs)
        return zipJson(input())
    }

    fun zipJson(input: CaptureInput): ByteArray {
        val json = buildJson(input)
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("horus_support_bundle.json"))
            zip.write(json.toByteArray(StandardCharsets.UTF_8))
            zip.closeEntry()
        }
        return output.toByteArray()
    }

    private fun buildJson(input: CaptureInput): String {
        val advertisements = input.rawBleAdvertisements.joinToString(",") { bytes ->
            val hex = bytes.joinToString(" ") { "%02X".format(it) }
            "\"$hex\""
        }
        val scores = input.driverMatchScores.entries.joinToString(",") { (id, score) -> "\"${escape(id)}\":${score.coerceIn(0, 100)}" }
        return """{
          "schema":"horus-support-bundle-v1",
          "app":"HORUS Audio Suite",
          "capture_window_ms":30000,
          "device_address_masked":"${escape(BluetoothMacMasker.mask(input.macAddress))}",
          "raw_ble_advertisements_hex":[$advertisements],
          "active_route":"${escape(input.activeRoute ?: "UNKNOWN")}",
          "driver_match_scores":{$scores}
        }""".trimIndent()
    }

    private fun escape(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ")
}
