package com.horus.audiocompanion.bluetooth

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class R11Wp02ReadOnlyBluetoothAuditTest {
    private fun source(path: String): String = File("src/main/$path").readText()

    @Test fun wp02SourcesContainNoGattWriteCalls() {
        val files = listOf(
            "java/com/horus/audiocompanion/bluetooth/AndroidReadOnlyBlePort.kt",
            "java/com/horus/audiocompanion/bluetooth/PassiveBleResearchScanner.kt",
        )
        files.forEach { text ->
            val body = source(text)
            assertFalse(body.contains("writeCharacteristic"))
            assertFalse(body.contains("writeDescriptor"))
        }
    }

    @Test fun intelligenceScreenUsesRealPortNotOfflineUnsupportedStub() {
        val body = source("java/com/horus/audiocompanion/ui/components/EarbudsIntelligenceSections.kt")
        assertTrue(body.contains("AndroidReadOnlyBlePort"))
        assertFalse(body.contains("UnsupportedOperationException(\"Read-only offline inspection\")"))
    }

    @Test fun passiveScannerIsBoundedAndUsesUnfilteredScan() {
        val body = source("java/com/horus/audiocompanion/bluetooth/PassiveBleResearchScanner.kt")
        assertTrue(body.contains("MAX_DURATION_MS = 15_000L"))
        assertTrue(body.contains("startScan(null"))
        assertTrue(body.contains("durationMs.coerceIn"))
    }
}
