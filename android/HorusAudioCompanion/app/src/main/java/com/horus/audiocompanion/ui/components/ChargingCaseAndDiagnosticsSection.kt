package com.horus.audiocompanion.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import com.horus.audiocompanion.R
import com.horus.audiocompanion.bluetooth.ActiveBluetoothCodecSnapshot
import com.horus.audiocompanion.bluetooth.HorusConnectionState
import com.horus.audiocompanion.bluetooth.LidEventState
import com.horus.audiocompanion.bluetooth.TelemetrySource
import com.horus.audiocompanion.data.AuthoritativeBatterySnapshot
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.earbudscore.BatteryFreshness
import com.horus.earbudscore.CaseLidState
import com.horus.earbudscore.CaseRuntimeState
import com.horus.earbudscore.ChargingCaseIntelligenceEngine
import com.horus.earbudscore.ChargingCaseObservationInput
import com.horus.earbudscore.ChargingCaseTelemetrySnapshot
import com.horus.earbudscore.ChargingCaseType
import com.horus.earbudscore.DeviceConnectionState
import com.horus.earbudscore.EarbudChargingState
import com.horus.earbudscore.EvidenceLevel
import com.horus.earbudscore.Level0DiagnosticSnapshot
import com.horus.earbudscore.SafeTestToneConfig
import com.horus.earbudscore.TelemetrySource as CoreTelemetrySource

/**
 * Pure-Kotlin bridge mapping Android runtime snapshots into Wave 3 `:earbuds-core`
 * [ChargingCaseTelemetrySnapshot] and [Level0DiagnosticSnapshot].
 */
object Wave3CaseAndDiagnosticBridge {
    fun buildCaseSnapshot(
        snap: AuthoritativeBatterySnapshot,
        nowEpochMs: Long,
        engine: ChargingCaseIntelligenceEngine = ChargingCaseIntelligenceEngine(),
    ): ChargingCaseTelemetrySnapshot {
        val isRedmiM2231E1 = snap.modelNumber.equals("M2231E1", ignoreCase = true) ||
            snap.fastPairModelIdHex.equals("08c750", ignoreCase = true)
        val caseType = if (isRedmiM2231E1) {
            ChargingCaseType.CASE_BATTERY_NOT_EXPOSED
        } else {
            ChargingCaseType.RELAYED_THROUGH_EARBUDS
        }
        val lidState = when (snap.lidEvent) {
            LidEventState.OPEN_VERIFIED -> CaseLidState.OPEN
            LidEventState.CLOSED_OR_SILENT -> CaseLidState.CLOSED
            LidEventState.UNKNOWN -> CaseLidState.UNKNOWN
        }
        val coreSource = when (snap.batteryTelemetrySource) {
            TelemetrySource.FAST_PAIR_ADVERTISEMENT -> CoreTelemetrySource.FAST_PAIR_ADVERTISEMENT
            TelemetrySource.GATT_STANDARD_BAS,
            TelemetrySource.GATT_STANDARD_DIS,
            -> CoreTelemetrySource.GATT_STANDARD
            TelemetrySource.AUDIO_MANAGER_HEADSET -> CoreTelemetrySource.AUDIO_MANAGER
            TelemetrySource.VENDOR_PROTOCOL -> CoreTelemetrySource.DRIVER_PACK
            TelemetrySource.UNKNOWN -> CoreTelemetrySource.UNKNOWN
        }
        return engine.evaluate(
            input = ChargingCaseObservationInput(
                modelId = snap.modelNumber ?: snap.fastPairModelIdHex,
                caseType = caseType,
                hasIndependentBleInterface = false,
                isCaseDetected = snap.lidEvent != LidEventState.UNKNOWN || snap.casePercent != null,
                isCaseConnected = false,
                rawCaseBatteryPercent = snap.casePercent,
                caseChargingState = mapCharging(snap.caseCharging),
                lidState = lidState,
                leftCharging = mapCharging(snap.leftCharging),
                rightCharging = mapCharging(snap.rightCharging),
                telemetrySource = coreSource,
                evidenceLevel = if (isRedmiM2231E1) EvidenceLevel.E4_VALIDATED else EvidenceLevel.E0_UNKNOWN,
                observedAtEpochMs = snap.lastUpdatedEpochMs,
            ),
            nowEpochMs = nowEpochMs,
        )
    }

    fun buildLevel0Snapshot(
        snap: AuthoritativeBatterySnapshot,
        activeCodec: ActiveBluetoothCodecSnapshot,
        caseSnapshot: ChargingCaseTelemetrySnapshot,
        nowEpochMs: Long,
    ): Level0DiagnosticSnapshot {
        val conn = when (snap.connectionState) {
            HorusConnectionState.CONNECTED -> DeviceConnectionState.CONNECTED_TELEMETRY_ACTIVE
            HorusConnectionState.CONNECTING -> DeviceConnectionState.CONNECTING
            HorusConnectionState.DISCOVERED,
            HorusConnectionState.IDENTIFIED,
            -> DeviceConnectionState.NEARBY_OBSERVED
            else -> DeviceConnectionState.DISCONNECTED
        }
        val freshness = when (caseSnapshot.runtimeState) {
            CaseRuntimeState.STALE -> BatteryFreshness.STALE
            CaseRuntimeState.OBSERVED,
            CaseRuntimeState.VERIFIED,
            CaseRuntimeState.CONNECTED,
            -> BatteryFreshness.LIVE
            else -> if (snap.leftPercent != null || snap.rightPercent != null) BatteryFreshness.RECENT else BatteryFreshness.UNAVAILABLE
        }
        return Level0DiagnosticSnapshot(
            capturedAtEpochMs = nowEpochMs,
            connectivityState = conn,
            earbudDetected = snap.connectionState != HorusConnectionState.DISCONNECTED,
            leftBatteryPercent = snap.leftPercent,
            rightBatteryPercent = snap.rightPercent,
            caseBatteryPercent = caseSnapshot.caseBatteryPercent,
            batteryFreshness = freshness,
            audioRouteLabel = activeCodec.activeAudioRouteName,
            activeCodecName = activeCodec.activeCodecName,
            selectableCodecs = activeCodec.selectableCodecs,
            microphoneAvailable = !activeCodec.activeAudioRouteName.isNullOrBlank(),
            speakerRouteAvailable = !activeCodec.activeAudioRouteName.isNullOrBlank(),
            caseSnapshot = caseSnapshot,
        )
    }

    private fun mapCharging(raw: Boolean?): EarbudChargingState = when (raw) {
        true -> EarbudChargingState.CHARGING
        false -> EarbudChargingState.NOT_CHARGING
        null -> EarbudChargingState.UNKNOWN
    }
}

@Composable
fun ChargingCaseAndDiagnosticsCard(
    snap: AuthoritativeBatterySnapshot,
    activeCodec: ActiveBluetoothCodecSnapshot,
    modifier: Modifier = Modifier,
) {
    val nowMs = remember(snap.lastUpdatedEpochMs) { System.currentTimeMillis() }
    val caseSnap = remember(snap, nowMs) { Wave3CaseAndDiagnosticBridge.buildCaseSnapshot(snap, nowMs) }
    val level0 = remember(snap, activeCodec, caseSnap, nowMs) {
        Wave3CaseAndDiagnosticBridge.buildLevel0Snapshot(snap, activeCodec, caseSnap, nowMs)
    }

    val caseStateLabel = caseRuntimeStateLabel(caseSnap.runtimeState)
    val caseBatteryStateLabel = caseRuntimeStateLabel(caseSnap.caseBatteryState)
    val caseBatteryValue = caseSnap.caseBatteryPercent?.let { "$it%" } ?: caseBatteryStateLabel
    val lidLabel = when (caseSnap.lidObservation.state) {
        CaseLidState.OPEN -> stringResource(R.string.wave3_lid_open)
        CaseLidState.CLOSED -> stringResource(R.string.wave3_lid_closed)
        CaseLidState.UNKNOWN -> stringResource(R.string.wave3_state_unknown)
    }
    val codecValue = level0.activeCodecName ?: stringResource(R.string.wave3_state_unavailable)
    val routeValue = level0.audioRouteLabel ?: stringResource(R.string.wave3_state_unavailable)

    Card(shape = RoundedCornerShape(HorusDesignTokens.RadiusCard), modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceXs),
        ) {
            Text(
                text = stringResource(R.string.wave3_case_diag_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.wave3_case_runtime_state_fmt, caseStateLabel),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(R.string.wave3_case_battery_state_fmt, caseBatteryValue, caseBatteryStateLabel),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = stringResource(R.string.wave3_case_lid_state_fmt, lidLabel),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = stringResource(R.string.wave3_level0_route_codec_fmt, routeValue, codecValue),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(
                    R.string.wave3_level1_tone_ceiling_fmt,
                    SafeTestToneConfig.DEFAULT_AMPLITUDE_DBFS.toInt(),
                    SafeTestToneConfig.MAX_SAFE_AMPLITUDE_DBFS.toInt(),
                ),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun caseRuntimeStateLabel(state: CaseRuntimeState): String = when (state) {
    CaseRuntimeState.DETECTED -> stringResource(R.string.wave3_state_detected)
    CaseRuntimeState.CONNECTED -> stringResource(R.string.wave3_state_connected)
    CaseRuntimeState.OBSERVED -> stringResource(R.string.wave3_state_observed)
    CaseRuntimeState.UNAVAILABLE -> stringResource(R.string.wave3_state_unavailable)
    CaseRuntimeState.UNKNOWN -> stringResource(R.string.wave3_state_unknown)
    CaseRuntimeState.STALE -> stringResource(R.string.wave3_state_stale)
    CaseRuntimeState.VERIFIED -> stringResource(R.string.wave3_state_verified)
}
