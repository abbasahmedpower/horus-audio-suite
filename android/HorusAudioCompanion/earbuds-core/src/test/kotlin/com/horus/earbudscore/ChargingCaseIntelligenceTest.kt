package com.horus.earbudscore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R11 Wave 3 (WP06) Layer A Unit Tests — Universal Charging Case Intelligence.
 */
class ChargingCaseIntelligenceTest {

    @Test
    fun chargingCaseEngine_supportsAllSevenRuntimeStates_andDeterministicStaleTtl() {
        val engine = ChargingCaseIntelligenceEngine(staleTtlMs = 60_000L)
        val t0 = 1_700_000_000_000L

        // 1) UNKNOWN
        val unknown = engine.evaluate(ChargingCaseObservationInput(), nowEpochMs = t0)
        assertEquals(CaseRuntimeState.UNKNOWN, unknown.runtimeState)
        assertEquals(CaseRuntimeState.UNKNOWN, unknown.caseBatteryState)
        assertNull(unknown.caseBatteryPercent)

        // 2) DETECTED
        val detected = engine.evaluate(
            ChargingCaseObservationInput(isCaseDetected = true, observedAtEpochMs = t0),
            nowEpochMs = t0 + 1_000L,
        )
        assertEquals(CaseRuntimeState.DETECTED, detected.runtimeState)

        // 3) CONNECTED (independent BLE case interface)
        val connected = engine.evaluate(
            ChargingCaseObservationInput(
                hasIndependentBleInterface = true,
                isCaseDetected = true,
                isCaseConnected = true,
                observedAtEpochMs = t0,
            ),
            nowEpochMs = t0 + 2_000L,
        )
        assertEquals(CaseRuntimeState.CONNECTED, connected.runtimeState)

        // 4) OBSERVED (fresh valid case telemetry)
        val observed = engine.evaluate(
            ChargingCaseObservationInput(
                rawCaseBatteryPercent = 72,
                lidState = CaseLidState.OPEN,
                telemetrySource = TelemetrySource.FAST_PAIR_ADVERTISEMENT,
                evidenceLevel = EvidenceLevel.E1_OBSERVED,
                observedAtEpochMs = t0,
            ),
            nowEpochMs = t0 + 5_000L,
        )
        assertEquals(CaseRuntimeState.OBSERVED, observed.runtimeState)
        assertEquals(CaseRuntimeState.OBSERVED, observed.caseBatteryState)
        assertEquals(72, observed.caseBatteryPercent)
        assertEquals(CaseLidState.OPEN, observed.lidObservation.state)

        // 5) STALE (TTL expired)
        val stale = engine.evaluate(
            ChargingCaseObservationInput(
                rawCaseBatteryPercent = 72,
                lidState = CaseLidState.OPEN,
                observedAtEpochMs = t0,
            ),
            nowEpochMs = t0 + 61_000L,
        )
        assertEquals(CaseRuntimeState.STALE, stale.runtimeState)
        assertEquals(CaseRuntimeState.STALE, stale.caseBatteryState)

        // 6) UNAVAILABLE (sentinel -1 or 0x7F or CASE_BATTERY_NOT_EXPOSED)
        val unavailable = engine.evaluate(
            ChargingCaseObservationInput(
                caseType = ChargingCaseType.CASE_BATTERY_NOT_EXPOSED,
                rawCaseBatteryPercent = -1,
                observedAtEpochMs = t0,
            ),
            nowEpochMs = t0 + 1_000L,
        )
        assertEquals(CaseRuntimeState.UNAVAILABLE, unavailable.runtimeState)
        assertEquals(CaseRuntimeState.UNAVAILABLE, unavailable.caseBatteryState)
        assertNull("Sentinel -1 must normalize to null, never 0%", unavailable.caseBatteryPercent)

        val sentinel7F = engine.evaluate(
            ChargingCaseObservationInput(rawCaseBatteryPercent = 0x7F, observedAtEpochMs = t0),
            nowEpochMs = t0 + 1_000L,
        )
        assertNull(sentinel7F.caseBatteryPercent)
        assertEquals(CaseRuntimeState.UNAVAILABLE, sentinel7F.caseBatteryState)

        // 7) VERIFIED (only with E5_VERIFIED + fresh telemetry)
        val verified = engine.evaluate(
            ChargingCaseObservationInput(
                rawCaseBatteryPercent = 88,
                lidState = CaseLidState.CLOSED,
                evidenceLevel = EvidenceLevel.E5_VERIFIED,
                observedAtEpochMs = t0,
            ),
            nowEpochMs = t0 + 1_000L,
        )
        assertEquals(CaseRuntimeState.VERIFIED, verified.runtimeState)
        assertEquals(CaseRuntimeState.VERIFIED, verified.caseBatteryState)
        assertEquals(88, verified.caseBatteryPercent)
    }

    @Test
    fun presenceAndChargingAreDistinct_transitionsAreTracked_andRedmiM2231E1IsTruthful() {
        val engine = ChargingCaseIntelligenceEngine()
        val t0 = 1_700_000_000_000L

        // Seated IN_CASE + CHARGING
        val s1 = engine.evaluate(
            ChargingCaseObservationInput(
                leftPresence = EarbudSeatingPresence.IN_CASE,
                leftCharging = EarbudChargingState.CHARGING,
                observedAtEpochMs = t0,
            ),
            nowEpochMs = t0,
        )
        assertEquals(EarbudSeatingPresence.IN_CASE, s1.leftPresence)
        assertEquals(EarbudChargingState.CHARGING, s1.leftCharging)

        // Still seated IN_CASE, but NOT_CHARGING -> distinct states + transition recorded
        val s2 = engine.evaluate(
            ChargingCaseObservationInput(
                leftPresence = EarbudSeatingPresence.IN_CASE,
                leftCharging = EarbudChargingState.NOT_CHARGING,
                observedAtEpochMs = t0 + 10_000L,
            ),
            nowEpochMs = t0 + 10_000L,
        )
        assertEquals(EarbudSeatingPresence.IN_CASE, s2.leftPresence)
        assertEquals(EarbudChargingState.NOT_CHARGING, s2.leftCharging)
        assertEquals(1, s2.transitions.size)
        assertEquals(BatteryComponent.LEFT_EARBUD, s2.transitions.first().component)
        assertTrue(s2.transitions.first().note.contains("Seated in case"))

        // Redmi Buds 4 Lite (M2231E1) ground-truth fixture
        val redmiEngine = ChargingCaseIntelligenceEngine()
        val redmi = redmiEngine.evaluate(
            ChargingCaseIntelligenceEngine.redmiBuds4LiteObservedInput(t0),
            nowEpochMs = t0 + 2_000L,
        )
        assertNull("Redmi M2231E1 case battery must be null", redmi.caseBatteryPercent)
        assertEquals(CaseRuntimeState.UNAVAILABLE, redmi.caseBatteryState)
        assertEquals(CaseLidState.UNKNOWN, redmi.lidObservation.state)
        assertEquals(EvidenceLevel.E4_VALIDATED, redmi.evidenceLevel)
        assertFalse(redmi.hasIndependentBleInterface)
        assertFalse("Redmi case battery must never claim VERIFIED", redmi.caseBatteryState == CaseRuntimeState.VERIFIED)
    }
}
