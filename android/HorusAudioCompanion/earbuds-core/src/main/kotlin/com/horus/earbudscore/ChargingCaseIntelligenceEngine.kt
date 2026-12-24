package com.horus.earbudscore

/**
 * R11 Wave 3 (WP06) — Universal Charging Case Intelligence Engine.
 *
 * Reuses [ChargingCaseType], [BatteryComponent], [TelemetrySource], and [EvidenceLevel].
 * Enforces strict truthfulness invariants:
 * - Never assumes a charging case exposes an independent BLE interface.
 * - Sentinel values (-1, 0x7F/127, or out-of-range) normalize strictly to null (never 0%).
 * - Never infers or fabricates case battery from left/right earbud battery readings.
 * - Keeps physical earbud seating presence distinct from active charging state.
 * - Transitions deterministically to [CaseRuntimeState.STALE] when TTL expires.
 */
enum class CaseRuntimeState {
    DETECTED,
    CONNECTED,
    OBSERVED,
    UNAVAILABLE,
    UNKNOWN,
    STALE,
    VERIFIED,
}

enum class CaseLidState {
    OPEN,
    CLOSED,
    UNKNOWN,
}

enum class EarbudSeatingPresence {
    IN_CASE,
    OUT_OF_CASE,
    UNKNOWN,
}

enum class EarbudChargingState {
    CHARGING,
    NOT_CHARGING,
    UNKNOWN,
}

data class CaseLidObservation(
    val state: CaseLidState,
    val observedAtEpochMs: Long? = null,
    val source: TelemetrySource = TelemetrySource.UNKNOWN,
    val evidenceLevel: EvidenceLevel = EvidenceLevel.E0_UNKNOWN,
)

data class CaseChargingTransition(
    val timestampEpochMs: Long,
    val component: BatteryComponent,
    val previousState: EarbudChargingState,
    val newState: EarbudChargingState,
    val note: String = "",
)

data class ChargingCaseObservationInput(
    val modelId: String? = null,
    val caseType: ChargingCaseType = ChargingCaseType.RELAYED_THROUGH_EARBUDS,
    val hasIndependentBleInterface: Boolean = false,
    val isCaseDetected: Boolean = false,
    val isCaseConnected: Boolean = false,
    val rawCaseBatteryPercent: Int? = null,
    val caseChargingState: EarbudChargingState = EarbudChargingState.UNKNOWN,
    val lidState: CaseLidState = CaseLidState.UNKNOWN,
    val leftPresence: EarbudSeatingPresence = EarbudSeatingPresence.UNKNOWN,
    val leftCharging: EarbudChargingState = EarbudChargingState.UNKNOWN,
    val rightPresence: EarbudSeatingPresence = EarbudSeatingPresence.UNKNOWN,
    val rightCharging: EarbudChargingState = EarbudChargingState.UNKNOWN,
    val contactSeatingNotes: List<String> = emptyList(),
    val caseFirmwareVersion: String? = null,
    val telemetrySource: TelemetrySource = TelemetrySource.UNKNOWN,
    val evidenceLevel: EvidenceLevel = EvidenceLevel.E0_UNKNOWN,
    val observedAtEpochMs: Long? = null,
)

data class ChargingCaseTelemetrySnapshot(
    val modelId: String?,
    val caseType: ChargingCaseType,
    val hasIndependentBleInterface: Boolean,
    val runtimeState: CaseRuntimeState,
    val caseBatteryPercent: Int?,
    val caseBatteryState: CaseRuntimeState,
    val caseChargingState: EarbudChargingState,
    val lidObservation: CaseLidObservation,
    val leftPresence: EarbudSeatingPresence,
    val leftCharging: EarbudChargingState,
    val rightPresence: EarbudSeatingPresence,
    val rightCharging: EarbudChargingState,
    val contactSeatingNotes: List<String>,
    val caseFirmwareVersion: String?,
    val telemetrySource: TelemetrySource,
    val evidenceLevel: EvidenceLevel,
    val observedAtEpochMs: Long?,
    val transitions: List<CaseChargingTransition> = emptyList(),
) {
    init {
        caseBatteryPercent?.let { require(it in 0..100) { "caseBatteryPercent must be 0..100 or null, got $it" } }
    }
}

class ChargingCaseIntelligenceEngine(
    val staleTtlMs: Long = 120_000L,
) {
    private val lastChargingByComponent = mutableMapOf<BatteryComponent, EarbudChargingState>()
    private val transitionHistory = mutableListOf<CaseChargingTransition>()

    fun evaluate(
        input: ChargingCaseObservationInput,
        nowEpochMs: Long,
    ): ChargingCaseTelemetrySnapshot {
        val sanitizedCasePercent = sanitizeBatteryPercent(input.rawCaseBatteryPercent, input.caseType)
        val isExplicitlyUnavailable = input.caseType == ChargingCaseType.CASE_BATTERY_NOT_EXPOSED ||
            input.rawCaseBatteryPercent == -1 ||
            input.rawCaseBatteryPercent == 0x7F
        val isStale = input.observedAtEpochMs != null &&
            nowEpochMs > input.observedAtEpochMs &&
            (nowEpochMs - input.observedAtEpochMs) > staleTtlMs

        val caseBatteryState = when {
            isExplicitlyUnavailable -> CaseRuntimeState.UNAVAILABLE
            sanitizedCasePercent == null -> CaseRuntimeState.UNKNOWN
            isStale -> CaseRuntimeState.STALE
            input.evidenceLevel == EvidenceLevel.E5_VERIFIED -> CaseRuntimeState.VERIFIED
            else -> CaseRuntimeState.OBSERVED
        }

        val hasAnyTelemetry = sanitizedCasePercent != null ||
            input.lidState != CaseLidState.UNKNOWN ||
            input.caseChargingState != EarbudChargingState.UNKNOWN ||
            input.leftCharging != EarbudChargingState.UNKNOWN ||
            input.rightCharging != EarbudChargingState.UNKNOWN ||
            !input.caseFirmwareVersion.isNullOrBlank()

        val overallRuntimeState = when {
            isStale -> CaseRuntimeState.STALE
            input.evidenceLevel == EvidenceLevel.E5_VERIFIED && hasAnyTelemetry -> CaseRuntimeState.VERIFIED
            input.isCaseConnected && input.hasIndependentBleInterface -> CaseRuntimeState.CONNECTED
            hasAnyTelemetry -> CaseRuntimeState.OBSERVED
            input.isCaseDetected -> CaseRuntimeState.DETECTED
            isExplicitlyUnavailable -> CaseRuntimeState.UNAVAILABLE
            else -> CaseRuntimeState.UNKNOWN
        }

        val transitionTs = input.observedAtEpochMs ?: nowEpochMs
        recordTransitionIfChanged(transitionTs, BatteryComponent.LEFT_EARBUD, input.leftCharging, input.leftPresence)
        recordTransitionIfChanged(transitionTs, BatteryComponent.RIGHT_EARBUD, input.rightCharging, input.rightPresence)
        recordTransitionIfChanged(transitionTs, BatteryComponent.CHARGING_CASE, input.caseChargingState, null)

        val lidObs = CaseLidObservation(
            state = input.lidState,
            observedAtEpochMs = input.observedAtEpochMs,
            source = input.telemetrySource,
            evidenceLevel = input.evidenceLevel,
        )

        return ChargingCaseTelemetrySnapshot(
            modelId = input.modelId,
            caseType = input.caseType,
            hasIndependentBleInterface = input.hasIndependentBleInterface,
            runtimeState = overallRuntimeState,
            caseBatteryPercent = sanitizedCasePercent,
            caseBatteryState = caseBatteryState,
            caseChargingState = input.caseChargingState,
            lidObservation = lidObs,
            leftPresence = input.leftPresence,
            leftCharging = input.leftCharging,
            rightPresence = input.rightPresence,
            rightCharging = input.rightCharging,
            contactSeatingNotes = input.contactSeatingNotes,
            caseFirmwareVersion = input.caseFirmwareVersion?.trim()?.takeIf { it.isNotEmpty() },
            telemetrySource = input.telemetrySource,
            evidenceLevel = input.evidenceLevel,
            observedAtEpochMs = input.observedAtEpochMs,
            transitions = transitionHistory.toList(),
        )
    }

    fun transitions(): List<CaseChargingTransition> = transitionHistory.toList()

    private fun sanitizeBatteryPercent(raw: Int?, caseType: ChargingCaseType): Int? {
        if (caseType == ChargingCaseType.CASE_BATTERY_NOT_EXPOSED) return null
        if (raw == null || raw == -1 || raw == 0x7F) return null
        return raw.takeIf { it in 0..100 }
    }

    private fun recordTransitionIfChanged(
        timestampEpochMs: Long,
        component: BatteryComponent,
        current: EarbudChargingState,
        presence: EarbudSeatingPresence?,
    ) {
        if (current == EarbudChargingState.UNKNOWN) return
        val prev = lastChargingByComponent[component]
        if (prev != null && prev != current) {
            val seatingNote = if (presence == EarbudSeatingPresence.IN_CASE && current == EarbudChargingState.NOT_CHARGING) {
                "Seated in case but not actively charging (full battery or contact/seating issue possible)"
            } else {
                ""
            }
            transitionHistory += CaseChargingTransition(
                timestampEpochMs = timestampEpochMs,
                component = component,
                previousState = prev,
                newState = current,
                note = seatingNote,
            )
        }
        lastChargingByComponent[component] = current
    }

    companion object {
        /**
         * Ground-truth Redmi Buds 4 Lite (M2231E1) fixture input strictly reflecting
         * `docs/reports/REDMI_BUDS_4_LITE_EVIDENCE.md`:
         * - caseBattery sentinel = -1 -> null / UNAVAILABLE
         * - lidState = UNKNOWN (6-scenario HCI snoop capture pending)
         * - hasIndependentBleInterface = false
         * - evidenceLevel = E4_VALIDATED (never VERIFIED case battery)
         */
        fun redmiBuds4LiteObservedInput(observedAtEpochMs: Long): ChargingCaseObservationInput =
            ChargingCaseObservationInput(
                modelId = "XIAOMI_M2231E1",
                caseType = ChargingCaseType.CASE_BATTERY_NOT_EXPOSED,
                hasIndependentBleInterface = false,
                isCaseDetected = false,
                isCaseConnected = false,
                rawCaseBatteryPercent = -1,
                caseChargingState = EarbudChargingState.UNKNOWN,
                lidState = CaseLidState.UNKNOWN,
                leftPresence = EarbudSeatingPresence.OUT_OF_CASE,
                leftCharging = EarbudChargingState.NOT_CHARGING,
                rightPresence = EarbudSeatingPresence.OUT_OF_CASE,
                rightCharging = EarbudChargingState.NOT_CHARGING,
                contactSeatingNotes = listOf("untethered_case_battery=-1 / 0x7F observed; case battery not exposed"),
                caseFirmwareVersion = null,
                telemetrySource = TelemetrySource.FAST_PAIR_ADVERTISEMENT,
                evidenceLevel = EvidenceLevel.E4_VALIDATED,
                observedAtEpochMs = observedAtEpochMs,
            )
    }
}
