package com.horus.audiocompanion

import com.horus.audiocompanion.bluetooth.BatteryFreshnessStatus
import com.horus.audiocompanion.bluetooth.BleDeviceTelemetry
import com.horus.audiocompanion.bluetooth.BleScannerPolicy
import com.horus.audiocompanion.bluetooth.FastPairDecoder
import com.horus.audiocompanion.bluetooth.FastPairParseStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleScannerManagerTest {

    private fun dummyTelemetry(address: String, lastAdvMs: Long): BleDeviceTelemetry = BleDeviceTelemetry(
        address = address,
        name = "Buds-$address",
        bleRssiDbm = -60,
        smoothedRssiDbm = -60f,
        rssiFresh = true,
        lastAdvertisementElapsedMs = lastAdvMs,
        lastRssiUpdateElapsedMs = lastAdvMs,
        lastBatteryUpdateElapsedMs = lastAdvMs,
        batteryStatus = BatteryFreshnessStatus.FRESH,
        batterySource = "Fast Pair 0xFE2C",
        batteryConfidence = "Observed",
        fastPair = null,
    )

    @Test
    fun throttleGuardEnforcesFiveScansPerThirtySecondsQuota() {
        val starts = ArrayDeque<Long>()
        // 4 starts within 30s allowed, 5th (size >= 4) throttled
        for (t in listOf(1_000L, 5_000L, 10_000L, 15_000L)) {
            assertFalse(BleScannerPolicy.shouldThrottleScan(starts, t))
            starts.addLast(t)
        }
        assertTrue(BleScannerPolicy.shouldThrottleScan(starts, 20_000L))

        // After 30s window passes from first start (1_000L -> 32_000L), oldest expires and scan is allowed
        assertFalse(BleScannerPolicy.shouldThrottleScan(starts, 32_000L))
    }

    @Test
    fun lruEvictionDropsOldestAdvertisementWhenAtCapacity() {
        val map = LinkedHashMap<String, BleDeviceTelemetry>()
        for (i in 1..50) {
            val addr = "AA:BB:CC:DD:EE:%02X".format(i)
            map[addr] = dummyTelemetry(addr, lastAdvMs = i * 1000L)
        }
        val evicted = BleScannerPolicy.evictOldestIfFull(map, "FF:FF:FF:FF:FF:01", maxTrackedDevices = 50)
        assertEquals("AA:BB:CC:DD:EE:01", evicted)
        assertEquals(49, map.size)

        // Existing address does not evict
        assertNull(BleScannerPolicy.evictOldestIfFull(map, "AA:BB:CC:DD:EE:02", maxTrackedDevices = 50))
    }

    @Test
    fun emaRssiSmoothingAndBatteryFreshnessDecay() {
        val first = BleScannerPolicy.computeEmaRssi(null, -70)
        assertEquals(-70f, first, 1e-4f)
        val second = BleScannerPolicy.computeEmaRssi(first, -50, alpha = 0.3f)
        assertEquals(-64f, second, 1e-4f)

        assertEquals(
            BatteryFreshnessStatus.UNAVAILABLE,
            BleScannerPolicy.computeBatteryFreshness(null, 100_000L, 180_000L),
        )
        assertEquals(
            BatteryFreshnessStatus.FRESH,
            BleScannerPolicy.computeBatteryFreshness(50_000L, 100_000L, 180_000L),
        )
        assertEquals(
            BatteryFreshnessStatus.STALE,
            BleScannerPolicy.computeBatteryFreshness(50_000L, 250_000L, 180_000L),
        )

        // Case-only battery packet (L=0x7F unavailable, R=0x7F unavailable, Case=65%) must parse as SUCCESS
        val caseOnly = FastPairDecoder.decode(byteArrayOf(0x00, 0x33, 0x7F, 0x7F, 0x41))
        assertEquals(FastPairParseStatus.SUCCESS, caseOnly.status)
        assertNull(caseOnly.left?.levelPercent)
        assertNull(caseOnly.right?.levelPercent)
        assertEquals(65, caseOnly.caseSlot?.levelPercent)
    }
}
