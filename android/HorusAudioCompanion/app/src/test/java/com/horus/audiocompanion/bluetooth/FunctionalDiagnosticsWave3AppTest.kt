package com.horus.audiocompanion.bluetooth

import com.horus.audiocompanion.data.AuthoritativeBatterySnapshot
import com.horus.audiocompanion.ui.components.Wave3CaseAndDiagnosticBridge
import com.horus.earbudscore.CaseLidState
import com.horus.earbudscore.CaseRuntimeState
import com.horus.earbudscore.EvidenceLevel
import com.horus.earbudscore.Level01DiagnosticBridge
import com.horus.earbudscore.ObservationDomain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * R11 Wave 3 (WP06) Layer B App Integration, EN/AR String Parity & Static Safety Tests.
 */
class FunctionalDiagnosticsWave3AppTest {

    private fun androidProjectRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile && File(dir, "earbuds-core").isDirectory) return dir
            dir = dir.parentFile
        }
        error("Could not locate HorusAudioCompanion root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun wave3Bridge_encodesRedmiCaseUnavailable_andFeedsLevel0IntoHypothesisEngineSafely() {
        val now = 1_700_000_000_000L
        val redmiSnap = AuthoritativeBatterySnapshot(
            deviceAddress = "AA:BB:CC:DD:EE:01",
            deviceName = "Redmi Buds 4 Lite",
            modelNumber = "M2231E1",
            fastPairModelIdHex = "08c750",
            connectionState = HorusConnectionState.CONNECTED,
            leftPercent = 90,
            leftCharging = false,
            rightPercent = 85,
            rightCharging = false,
            casePercent = null,
            lidEvent = LidEventState.UNKNOWN,
            batteryTelemetrySource = TelemetrySource.FAST_PAIR_ADVERTISEMENT,
            lastUpdatedEpochMs = now - 3_000L,
        )
        val codec = ActiveBluetoothCodecSnapshot(
            activeCodecName = "SBC",
            sampleRateHz = 44_100,
            bitsPerSample = 16,
            channelMode = "STEREO",
            selectableCodecs = listOf("SBC"),
            source = TelemetrySource.AUDIO_MANAGER_HEADSET,
            activeAudioRouteName = null, // triggers AUDIO_ROUTE symptom
            limitationNote = "SBC only",
        )
        val caseSnap = Wave3CaseAndDiagnosticBridge.buildCaseSnapshot(redmiSnap, now)
        assertNull(caseSnap.caseBatteryPercent)
        assertEquals(CaseRuntimeState.UNAVAILABLE, caseSnap.caseBatteryState)
        assertEquals(CaseLidState.UNKNOWN, caseSnap.lidObservation.state)
        assertEquals(EvidenceLevel.E4_VALIDATED, caseSnap.evidenceLevel)

        val level0 = Wave3CaseAndDiagnosticBridge.buildLevel0Snapshot(redmiSnap, codec, caseSnap, now)
        val hypotheses = Level01DiagnosticBridge.evaluateHypotheses(level0)
        assertTrue(hypotheses.isNotEmpty())
        hypotheses.forEach { h ->
            assertFalse(h.observationDomain == ObservationDomain.PHYSICALLY_VERIFIED_HARDWARE_FAULT)
        }
    }

    @Test
    fun wave3StaticSafety_zeroGattWrites_twoModuleGraph_andExactEnArKeyParity() {
        val root = androidProjectRoot()

        // 1) Zero GATT writes in app/src/main/java
        val offending = File(root, "app/src/main/java").walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { f ->
                val t = f.readText(Charsets.UTF_8)
                t.contains("writeCharacteristic(") || t.contains("writeDescriptor(")
            }
            .map { it.name }
            .toList()
        assertTrue("Zero GATT writes allowed: $offending", offending.isEmpty())

        // 2) Unchanged 2-module Gradle graph
        val settings = File(root, "settings.gradle.kts").readText(Charsets.UTF_8)
        assertTrue(settings.contains(":app"))
        assertTrue(settings.contains(":earbuds-core"))
        assertFalse(settings.contains(":diagnostics-lab"))

        // 3) Exact EN/AR string key parity for all wave3_* keys
        val enText = File(root, "app/src/main/res/values/strings.xml").readText(Charsets.UTF_8)
        val arText = File(root, "app/src/main/res/values-ar/strings.xml").readText(Charsets.UTF_8)
        val keyRegex = Regex("""name="(wave3_[^"]+)"""")
        val enKeys = keyRegex.findAll(enText).map { it.groupValues[1] }.toSet()
        val arKeys = keyRegex.findAll(arText).map { it.groupValues[1] }.toSet()
        assertEquals("Expected 15 wave3_* keys", 15, enKeys.size)
        assertEquals("Exact EN/AR parity required for wave3_* keys", enKeys, arKeys)
    }
}
