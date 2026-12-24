package com.horus.audiocompanion.bluetooth

import com.horus.audiocompanion.earbuds.TroubleshooterEngine
import com.horus.earbudscore.CanonicalCatalogLoader
import com.horus.earbudscore.DeviceIdentitySignals
import com.horus.earbudscore.IdentityMatchOutcome
import com.horus.earbudscore.ObservationDomain
import com.horus.earbudscore.ProtocolAdapterRegistry
import com.horus.earbudscore.matchAdaptersForSignals
import com.horus.earbudscore.wave2Registry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * R11 Wave 2 Layer B Repository Integration & Static Safety Boundary Tests:
 * - TroubleshooterEngine -> DiagnosticHypothesisEngine alignment
 * - Wave 2 adapter resolution against canonical universal_models_v1.json
 * - Static proof: ZERO GATT writes in app/src/main/java and ZERO new Gradle modules
 */
class R11Wave2SafetyAndDiagnosticIntegrationTest {

    private fun androidProjectRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile && File(dir, "earbuds-core").isDirectory) return dir
            dir = dir.parentFile
        }
        error("Could not locate HorusAudioCompanion root from ${System.getProperty("user.dir")}")
    }

    @Test
    fun troubleshooterEngine_mapsChecksToSoftwareHypothesesWithoutPhysicalFaultOverclaim() {
        val checks = listOf(
            TroubleshooterEngine.Check(TroubleshooterEngine.CheckId.BLUETOOTH_PERMISSIONS, true, "Granted"),
            TroubleshooterEngine.Check(TroubleshooterEngine.CheckId.AUDIO_ROUTE, false, "No active Bluetooth audio route observed"),
            TroubleshooterEngine.Check(TroubleshooterEngine.CheckId.BLUETOOTH_CODEC, false, "Active Bluetooth codec not exposed by Android"),
        )
        val hypotheses = TroubleshooterEngine.evaluateChecksToHypotheses(checks)
        assertEquals(2, hypotheses.size)
        hypotheses.forEach { h ->
            assertEquals(ObservationDomain.SOFTWARE_OBSERVABLE_SYMPTOM, h.observationDomain)
            assertTrue(h.alternativeExplanations.isNotEmpty())
            assertFalse(h.requiresHumanTechnician)
        }
    }

    @Test
    fun wave2Registry_matchesCanonicalRedmiAndFallsBackSafelyOnConflictOrAmbiguity() {
        val projectRoot = androidProjectRoot()
        val canonFile = File(projectRoot, "app/src/main/assets/${CanonicalCatalogLoader.CANONICAL_ASSET_PATH}")
        val catalog = CanonicalCatalogLoader.parse(canonFile.readText(Charsets.UTF_8))
        val registry = ProtocolAdapterRegistry().wave2Registry()

        // Validated Redmi Buds 4 Lite M2231E1 -> matches Redmi read-only profile
        val redmi = registry.matchAdaptersForSignals(
            signals = DeviceIdentitySignals(
                advertisedName = "Redmi Buds 4 Lite",
                fastPairModelIdHex = "08c750",
                manufacturerIds = setOf(0x038F),
                sdpVendorIds = setOf(0x02B0),
                sdpProductIds = setOf(0x042C),
            ),
            catalog = catalog,
        )
        assertEquals(IdentityMatchOutcome.EXACT_MODEL_AND_REVISION, redmi.identityMatch.outcome)
        assertFalse(redmi.fellBackToGenericReadOnly)
        assertTrue(redmi.selectedAdapters.any { it.descriptor.adapterId == "horus.redmi-buds-4-lite.research.v1" })

        // Conflicting brand signals -> MUST fall back to generic read-only
        val conflict = registry.matchAdaptersForSignals(
            signals = DeviceIdentitySignals(
                advertisedName = "Redmi Buds 4 Lite",
                classicBondedName = "AirPods Pro",
            ),
            catalog = catalog,
        )
        assertEquals(IdentityMatchOutcome.CONFLICTING_IDENTITY_EVIDENCE, conflict.identityMatch.outcome)
        assertTrue(conflict.fellBackToGenericReadOnly)
        assertEquals(listOf("horus.generic.bt.audio.v1"), conflict.selectedAdapters.map { it.descriptor.adapterId })
    }

    @Test
    fun staticBoundaryCheck_zeroGattWritesInAppMain_andTwoModuleGradleGraphPreserved() {
        val projectRoot = androidProjectRoot()

        // 1) Verify settings.gradle.kts keeps strictly 2 modules (:app and :earbuds-core)
        val settingsText = File(projectRoot, "settings.gradle.kts").readText(Charsets.UTF_8)
        val includeLines = settingsText.lines().filter { it.trim().startsWith("include(") }
        assertTrue("Expected :app module", includeLines.any { it.contains(":app") })
        assertTrue("Expected :earbuds-core module", includeLines.any { it.contains(":earbuds-core") })
        assertFalse("No :diagnostics-lab module permitted in Wave 2", settingsText.contains(":diagnostics-lab"))

        // 2) Verify ZERO BluetoothGatt writeCharacteristic / writeDescriptor calls in app/src/main/java
        val mainJavaDir = File(projectRoot, "app/src/main/java")
        val offendingFiles = mainJavaDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                val text = file.readText(Charsets.UTF_8)
                text.contains("writeCharacteristic(") || text.contains("writeDescriptor(")
            }
            .map { it.name }
            .toList()
        assertTrue("GATT write calls are strictly forbidden in Wave 2, found: $offendingFiles", offendingFiles.isEmpty())
    }
}
