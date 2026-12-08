package com.horus.audiocompanion.bluetooth

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class FirmwareAnalyzerTest {

    private class FakeReadOnlyBlePort(
        private val values: Map<UUID, ByteArray>,
    ) : ReadOnlyBlePort {
        override suspend fun readCharacteristic(
            serviceUuid: UUID,
            characteristicUuid: UUID,
        ): Result<ByteArray> {
            val payload = values[characteristicUuid]
                ?: return Result.failure(NoSuchElementException("Missing $characteristicUuid"))
            return Result.success(payload)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun safetyGateRejectsWriteOrFlashPolicies() {
        FirmwareAnalyzer(
            blePort = FakeReadOnlyBlePort(emptyMap()),
            safetyGate = SafetyGatePolicy(allowGattWrites = true, allowFirmwareFlashing = false),
        )
    }

    @Test
    fun decodes0x7FSentinelAsUnavailableNeverZero() {
        val analyzer = FirmwareAnalyzer(FakeReadOnlyBlePort(emptyMap()))
        assertEquals(BatteryReading.Unavailable, analyzer.decodeBatteryByte(0x7F))
        assertEquals(BatteryReading.Unavailable, analyzer.decodeBatteryByte(0xFF))
        assertEquals(BatteryReading.Percentage(percent = 70, charging = false), analyzer.decodeBatteryByte(70))
        assertEquals(BatteryReading.Percentage(percent = 80, charging = true), analyzer.decodeBatteryByte(0x80 or 80))
    }

    @Test
    fun detectsStuckHoldChatterLowBatteryAndHighEntropyOfflineBinary() = runBlocking {
        val ble = FakeReadOnlyBlePort(
            mapOf(
                FirmwareAnalyzer.CHAR_MANUFACTURER to "Xiaomi".toByteArray(),
                FirmwareAnalyzer.CHAR_FIRMWARE_REV to "1.2.3-ro".toByteArray(),
                FirmwareAnalyzer.CHAR_BATTERY_LEVEL to byteArrayOf(0x08),
            ),
        )
        val analyzer = FirmwareAnalyzer(ble)

        val events = listOf(
            ObservableTouchEvent(1_000L, "AVRCP_PLAY_PAUSE", true),
            ObservableTouchEvent(3_000L, "AVRCP_PLAY_PAUSE", false), // 2000 ms hold
            ObservableTouchEvent(4_000L, "HID_CONSUMER", true),
            ObservableTouchEvent(4_010L, "HID_CONSUMER", false),
            ObservableTouchEvent(4_020L, "HID_CONSUMER", true),
            ObservableTouchEvent(4_030L, "HID_CONSUMER", false),
            ObservableTouchEvent(4_040L, "HID_CONSUMER", true),
            ObservableTouchEvent(4_050L, "HID_CONSUMER", false),
            ObservableTouchEvent(4_060L, "HID_CONSUMER", true),
        )

        // Uniform 256-byte distribution => exact Shannon entropy 8.0 bits/byte.
        val highEntropyFirmware = ByteArray(512) { (it and 0xFF).toByte() }
        val report = analyzer.inspectDeviceAndBinary(events, highEntropyFirmware)

        assertEquals("Xiaomi", report.manufacturerName)
        assertEquals("1.2.3-ro", report.firmwareRevision)
        assertEquals(BatteryReading.Percentage(percent = 8, charging = false), report.battery)
        assertNotNull(report.binaryTriage)
        assertTrue(report.binaryTriage!!.likelyEncryptedOrCompressed)

        val codes = report.signals.map { it.code }.toSet()
        assertTrue("LOW_BATTERY" in codes)
        assertTrue("OBSERVED_PROLONGED_TOUCH_HOLD" in codes)
        assertTrue("OBSERVED_TOUCH_CHATTER_BURST" in codes)
        assertTrue("FW_HIGH_ENTROPY" in codes)
        assertTrue(report.signals.all { it.tag == EpistemicTag.OBSERVED_FACT })
        assertEquals(HealthSeverity.WARNING, report.overallSeverity)
    }
}
