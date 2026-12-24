package com.horus.earbudscore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R11 Wave 2 Layer A Pure-JVM Unit Tests:
 * - WP03: Discovery pipeline stage guards, truthful adapter descriptors, UnifiedDeviceIdentityEngine fallback
 * - WP04: Hardware component registry provenance guard & DeviceCompatibilityProfile
 * - WP05: Diagnostic hypothesis engine physical-verification invariant & staged reasoning
 * - WP13: Universal operation safety controller full lifecycle, single-use tokens, default blocks, F0..F4, redaction
 */
class Wave2ContractsTest {

    @Test
    fun discoveryPipeline_cannotSkipStages_enforcesChecks_andHandlesTerminalStageSafely() {
        val pipeline = DiscoveryPipeline()
        assertEquals(DiscoveryStage.UNKNOWN_DEVICE, pipeline.currentStage)

        // Skipping forward must fail
        val skipped = pipeline.enter(DiscoveryStage.PASSIVE_OBSERVATION)
        assertFalse(skipped.passed)
        assertEquals(DiscoveryStage.UNKNOWN_DEVICE, pipeline.currentStage)

        // Failing named entry check must block transition
        val failedCheck = pipeline.enterWithChecks(
            next = DiscoveryStage.DEVICE_IDENTIFICATION,
            entryChecks = mapOf("has_raw_advertisement" to false),
        )
        assertFalse(failedCheck.passed)
        assertTrue(failedCheck.reasons.any { it.contains("has_raw_advertisement") })

        // Sequential progression across all 11 stages succeeds when checks pass
        DiscoveryStage.entries.drop(1).forEach { stage ->
            val res = pipeline.enterWithChecks(stage, entryChecks = mapOf("stage_ready" to true))
            assertTrue("Expected $stage transition to succeed", res.passed)
            assertEquals(stage, pipeline.currentStage)
        }

        // Calling enter past terminal REGISTRY_PUBLICATION must fail safely (no IndexOutOfBoundsException)
        val pastEnd = pipeline.enter(DiscoveryStage.REGISTRY_PUBLICATION)
        assertFalse(pastEnd.passed)
        assertTrue(pastEnd.reasons.first().contains("terminal stage"))
    }

    @Test
    fun adapterProfilesAndSafeMatching_preserveAmbiguity_andKeepUntestedFamiliesE0Unknown() {
        val profiles = Wave2AdapterProfiles.profiles()
        val redmi = profiles.first { it.descriptor.adapterId == "horus.redmi-buds-4-lite.research.v1" }
        assertEquals(EvidenceLevel.E4_VALIDATED, redmi.evidenceLevel)
        assertEquals(CapabilityState.OBSERVED, redmi.capabilityStates["classic_spp_0x1101"])
        assertEquals(CapabilityState.NOT_TESTED, redmi.capabilityStates["classic_spp_0x1101_protocol"])
        assertEquals(CapabilityState.UNSUPPORTED, redmi.capabilityStates["gatt_battery_service_0x180f"])
        assertEquals(CapabilityState.BLOCKED_BY_SECURITY, redmi.capabilityStates["firmware_flashing"])
        assertTrue(redmi.isInternalHorusContract)

        // All 6 untested vendor families must be strictly E0_UNKNOWN / NOT_TESTED / RESEARCH_ONLY
        val untestedIds = listOf(
            "horus.apple.airpods.untested.v1",
            "horus.samsung.galaxy-buds.untested.v1",
            "horus.huawei.freebuds.untested.v1",
            "horus.oneplus.buds.untested.v1",
            "horus.sony.audio.untested.v1",
            "horus.jbl.audio.untested.v1",
        )
        untestedIds.forEach { id ->
            val stub = profiles.firstOrNull { it.descriptor.adapterId == id }
            assertNotNull("Expected untested descriptor stub $id", stub)
            assertEquals(EvidenceLevel.E0_UNKNOWN, stub!!.evidenceLevel)
            assertEquals(AdapterVerificationLevel.RESEARCH_ONLY, stub.descriptor.verificationLevel)
            assertEquals(CapabilityState.NOT_TESTED, stub.capabilityStates["vendor_protocol_telemetry"])
            assertTrue(stub.descriptor.readOnlyByDefault)
        }

        val registry = ProtocolAdapterRegistry().wave2Registry()
        val conflictIdentity = DeviceIdentity(null, null, null, null, "conflict")
        val matches = registry.matchAdaptersSafely(conflictIdentity, IdentityMatchOutcome.CONFLICTING_IDENTITY_EVIDENCE)
        assertEquals(listOf("horus.generic.bt.audio.v1"), matches.map { it.descriptor.adapterId })

        // End-to-end via UnifiedDeviceIdentityEngine: conflicting signals must NEVER pick a vendor adapter
        val miniCatalog = CanonicalCatalogDocument(
            schemaVersion = 1,
            catalogVersion = "test",
            models = listOf(
                CanonicalModelRecord(
                    definition = EarbudModelDefinition(
                        catalogModelId = "XIAOMI_M2231E1",
                        manufacturer = "Xiaomi",
                        productFamily = "Redmi Buds",
                        marketingModelName = "Xiaomi Redmi Buds 4 Lite",
                        formFactor = DeviceFormFactor.STEM_TWS,
                        chargingCaseType = ChargingCaseType.CASE_BATTERY_NOT_EXPOSED,
                        hardwareRevisionScope = "M2231E1",
                        fastPairModelIds = setOf("08c750"),
                        companyIds = setOf(0x038F),
                    ),
                    legacyModelId = "M2231E1",
                    exactBtNames = listOf("Redmi Buds 4 Lite"),
                    identityEvidenceLevel = EvidenceLevel.E4_VALIDATED,
                ),
            ),
        )
        val conflictDecision = registry.matchAdaptersForSignals(
            signals = DeviceIdentitySignals(advertisedName = "Redmi Buds 4 Lite", classicBondedName = "Galaxy Buds2"),
            catalog = miniCatalog,
        )
        assertEquals(IdentityMatchOutcome.CONFLICTING_IDENTITY_EVIDENCE, conflictDecision.identityMatch.outcome)
        assertTrue(conflictDecision.fellBackToGenericReadOnly)
        assertEquals(listOf("horus.generic.bt.audio.v1"), conflictDecision.selectedAdapters.map { it.descriptor.adapterId })

        val ambiguousDecision = registry.matchAdaptersForSignals(
            signals = DeviceIdentitySignals(advertisedName = "Redmi Buds 4 Pro", manufacturerIds = setOf(0x038F)),
            catalog = miniCatalog,
        )
        assertEquals(IdentityMatchOutcome.RELATED_MODEL_UNVERIFIED, ambiguousDecision.identityMatch.outcome)
        assertTrue(ambiguousDecision.fellBackToGenericReadOnly)
        assertEquals(listOf("horus.generic.bt.audio.v1"), ambiguousDecision.selectedAdapters.map { it.descriptor.adapterId })
    }

    @Test
    fun componentRegistry_enforcesProvenanceAndConfirmedMethodForPartNumbers() {
        // VISUALLY_INFERRED with partNumber MUST be rejected even WITH provenance
        val visualWithProv = runCatching {
            HardwareComponent(
                componentId = "pmic-1",
                category = "PMIC",
                identificationMethod = ComponentIdentificationMethod.VISUALLY_INFERRED,
                partNumber = "PMIC-123",
                provenance = ComponentProvenance("teardown-photo-1"),
            )
        }.exceptionOrNull()
        assertTrue(visualWithProv is IllegalArgumentException)

        // UNKNOWN with manufacturer MUST be rejected
        val unknownWithMfg = runCatching {
            HardwareComponent(
                componentId = "soc-1",
                category = "SOC",
                identificationMethod = ComponentIdentificationMethod.UNKNOWN,
                manufacturer = "SomeVendor",
                provenance = ComponentProvenance("guess"),
            )
        }.exceptionOrNull()
        assertTrue(unknownWithMfg is IllegalArgumentException)

        // IDENTIFIED_BY_MARKING without provenance MUST be rejected
        val markingNoProv = runCatching {
            HardwareComponent(
                componentId = "soc-2",
                category = "SOC",
                identificationMethod = ComponentIdentificationMethod.IDENTIFIED_BY_MARKING,
                partNumber = "BES2600",
                provenance = null,
            )
        }.exceptionOrNull()
        assertTrue(markingNoProv is IllegalArgumentException)

        // Unconfirmed component WITHOUT partNumber/manufacturer is allowed truthfully
        val unconfirmed = HardwareComponent(
            componentId = "case-hall",
            category = "HALL_SENSOR",
            identificationMethod = ComponentIdentificationMethod.FUNCTION_INFERRED,
            componentCategory = HardwareComponentCategory.HALL_SENSOR,
            location = ComponentLocation.CHARGING_CASE,
        )
        assertEquals(ComponentLocation.CHARGING_CASE, unconfirmed.location)

        // Confirmed component WITH valid method + provenance succeeds
        val confirmed = HardwareComponent(
            componentId = "pmic-ok",
            category = "PMIC",
            identificationMethod = ComponentIdentificationMethod.IDENTIFIED_BY_MARKING,
            partNumber = "BQ25120A",
            manufacturer = "TI",
            provenance = ComponentProvenance("microscope-photo-01", "2026-12-23"),
            componentCategory = HardwareComponentCategory.PMIC,
            location = ComponentLocation.CHARGING_CASE,
        )
        val profile = DeviceCompatibilityProfile(
            modelId = "XIAOMI_M2231E1",
            hardwareRevision = "M2231E1",
            components = listOf(unconfirmed, confirmed),
        )
        assertEquals(2, profile.componentRegistry().byLocation(ComponentLocation.CHARGING_CASE).size)
        assertEquals("BQ25120A", profile.componentRegistry().findById("pmic-ok")?.partNumber)
    }

    @Test
    fun diagnosticEngine_forbidsSoftwareOnlyPhysicalFaultClaims_andPreservesAlternatives() {
        // Software-only without technician -> rejected
        val noTech = runCatching {
            FaultHypothesis(
                suspectedComponent = "SPEAKER_DRIVER",
                observedSymptoms = listOf("no audio"),
                supportingEvidence = listOf("Android route silent"),
                conflictingEvidence = emptyList(),
                confidenceScore = 0.5f,
                alternativeExplanations = listOf("volume muted"),
                nextDiagnosticStep = "check volume",
                requiredEquipment = emptyList(),
                riskClass = RiskLevel.READ_ONLY,
                requiresHumanTechnician = false,
                observationDomain = ObservationDomain.PHYSICALLY_VERIFIED_HARDWARE_FAULT,
            )
        }.exceptionOrNull()
        assertTrue(noTech is IllegalArgumentException)

        // Even WITH requiresHumanTechnician=true, missing physicalBenchEvidenceRef -> rejected!
        val noBenchRef = runCatching {
            FaultHypothesis(
                suspectedComponent = "SPEAKER_DRIVER",
                observedSymptoms = listOf("no audio"),
                supportingEvidence = listOf("software check"),
                conflictingEvidence = emptyList(),
                confidenceScore = 0.8f,
                alternativeExplanations = listOf("route issue"),
                nextDiagnosticStep = "measure driver impedance",
                requiredEquipment = listOf("multimeter"),
                riskClass = RiskLevel.READ_ONLY,
                requiresHumanTechnician = true,
                observationDomain = ObservationDomain.PHYSICALLY_VERIFIED_HARDWARE_FAULT,
                physicalBenchEvidenceRef = null,
            )
        }.exceptionOrNull()
        assertTrue(noBenchRef is IllegalArgumentException)

        // Software observations evaluated by engine NEVER output PHYSICALLY_VERIFIED_HARDWARE_FAULT
        val engine = DiagnosticHypothesisEngine()
        val hypotheses = engine.evaluateObservations(
            listOf(
                DiagnosticObservation(ObservationDomain.SOFTWARE_OBSERVABLE_SYMPTOM, "BLUETOOTH_PERMISSIONS", "Granted", passed = true),
                DiagnosticObservation(ObservationDomain.SOFTWARE_OBSERVABLE_SYMPTOM, "AUDIO_ROUTE", "No active BT route", passed = false),
                DiagnosticObservation(ObservationDomain.SOFTWARE_OBSERVABLE_SYMPTOM, "BLUETOOTH_CODEC", "Codec not exposed", passed = false),
            ),
        )
        assertEquals(2, hypotheses.size)
        hypotheses.forEach { h ->
            assertFalse(h.observationDomain == ObservationDomain.PHYSICALLY_VERIFIED_HARDWARE_FAULT)
            assertTrue("Alternative explanations must be preserved", h.alternativeExplanations.isNotEmpty())
        }
    }

    @Test
    fun safetyController_enforcesLifecycle_singleUseTokens_defaultBlocks_andBackupSemantics() {
        val registry = ProtocolAdapterRegistry(listOf(TestControlAdapter()))
        val controller = UniversalOperationSafetyController(UniversalSafetyGate(registry))
        val device = ConnectedAudioDevice(
            "inst-1",
            DeviceIdentity("Test", null, "Model", "M", "M", confidence = DeviceIdentityConfidence.EXACT_MODEL_VERIFIED),
        )
        val validWarning = SafetyWarning(
            requestedOperation = "toggle_test_setting",
            targetRegionOrComponent = "user_pref",
            reason = "test",
            evidence = "unit-test",
            failureModes = listOf("reverts on reconnect"),
            reversibility = "fully reversible",
            backupClassification = BackupClassification.F1,
            recoveryPath = "reset via official app",
            requiredEquipment = listOf("Android phone"),
            humanTechnicianNeeded = false,
        )
        val safeReq = SafetyOperationRequest(
            operationId = "op-1",
            requestedOperation = "toggle_test_setting",
            targetRegionOrComponent = "user_pref",
            reason = "verified test",
            evidence = "test-evidence AA:BB:CC:DD:EE:FF",
            recoveryPath = "reset via official app",
            mode = OperationMode.REVERSIBLE_STATE_CHANGE,
            riskClass = OperationRiskClass.LOW,
            warning = validWarning,
            adapterId = "test",
            commandId = "read",
        )

        // Missing mandatory field rejected
        assertEquals(OperationLifecycle.BLOCKED_BY_SECURITY, controller.request(safeReq.copy(reason = "")).state)

        // Unknown effect / undocumented write blocked by default
        val unknownEffect = safeReq.copy(operationId = "op-unknown", mode = OperationMode.UNKNOWN_EFFECT)
        assertEquals(OperationLifecycle.BLOCKED_BY_SECURITY, controller.request(unknownEffect).state)

        // Firmware flashing / destructive permanently blocked by default
        val flashReq = safeReq.copy(
            operationId = "op-flash",
            requestedOperation = "flash_firmware_ota",
            mode = OperationMode.DESTRUCTIVE_OR_IRREVERSIBLE,
            riskClass = OperationRiskClass.CRITICAL,
        )
        assertEquals(OperationLifecycle.BLOCKED_BY_SIGNATURE_REQUIREMENTS, controller.request(flashReq).state)
        assertEquals(OperationLifecycle.BLOCKED_BY_SIGNATURE_REQUIREMENTS, controller.authorize(flashReq, "tok-flash", device).state)

        // Unverified recovery path rejected
        val unverifiedRecovery = safeReq.copy(operationId = "op-norec", recoveryPath = "unknown")
        assertEquals(OperationLifecycle.BLOCKED_BY_SECURITY, controller.request(unverifiedRecovery).state)

        // Full sequential lifecycle + single-use token enforcement
        assertEquals(OperationLifecycle.AUTHORIZATION_REQUIRED, controller.request(safeReq).state)
        assertEquals(OperationLifecycle.TARGET_VERIFIED, controller.verifyTarget(safeReq, IdentityMatchOutcome.EXACT_MODEL_AND_REVISION).state)
        assertEquals(OperationLifecycle.AUTHORIZATION_REQUIRED, controller.runPreflight(safeReq).state)
        assertEquals(OperationLifecycle.AUTHORIZED, controller.authorize(safeReq, "one-use-token-01", device).state)
        // Reusing the same token for the same or a second operation MUST fail
        assertEquals(OperationLifecycle.BLOCKED_BY_SECURITY, controller.authorize(safeReq.copy(operationId = "op-2"), "one-use-token-01", device).state)
        assertEquals(OperationLifecycle.EXECUTING, controller.beginExecution("op-1").state)
        assertEquals(OperationLifecycle.POSTCHECK, controller.recordPostcheck("op-1", "MAC AA:BB:CC:DD:EE:FF checked").state)
        assertEquals(OperationLifecycle.VERIFIED_SUCCESS, controller.complete("op-1", OperationLifecycle.VERIFIED_SUCCESS, "verified").state)

        // Audit log redacts MAC addresses and hex secrets
        assertTrue(controller.auditLog().isNotEmpty())
        assertTrue(controller.auditLog().none { it.detail.contains("AA:BB:CC:DD:EE:FF") })

        // Backup classification non-interchangeability (F1/F2 != F4)
        assertEquals(5, BackupClassification.entries.size)
        assertFalse(BackupClassification.F1.isFullRawRecoveryBackup())
        assertFalse(BackupClassification.F2.isFullRawRecoveryBackup())
        assertTrue(BackupClassification.F2.isOfficialPackageOnly())
        assertTrue(BackupClassification.F4.isFullRawRecoveryBackup())
        assertTrue(Wave2StaticSafetyPolicy.NO_GATT_WRITES)
        assertTrue(Wave2StaticSafetyPolicy.NO_NEW_GRADLE_MODULES)
    }

    private class TestControlAdapter : EarbudProtocolAdapter {
        override val descriptor = ProtocolAdapterDescriptor(
            adapterId = "test",
            vendorName = "Test",
            supportedModelIds = setOf("M"),
            requiredTransports = emptySet(),
            verificationLevel = AdapterVerificationLevel.CONTROL_VERIFIED,
        )
        override fun canHandle(identity: DeviceIdentity, rawManufacturerId: Int?, serviceUuids: Set<String>) = true
        override fun declaredWriteOperations() = listOf(
            WriteOperationDescriptor("test", "Test", "M", "*", "read", "test", RiskLevel.READ_ONLY, reversible = true),
        )
        override fun parseTelemetry(payload: ByteArray, observedAtEpochMs: Long) = AdapterTelemetryParseResult(false)
    }
}
