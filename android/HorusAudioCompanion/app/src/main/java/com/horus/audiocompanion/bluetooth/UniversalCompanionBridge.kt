package com.horus.audiocompanion.bluetooth

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.Immutable
import com.horus.audiocompanion.data.AuthoritativeBatterySnapshot
import com.horus.earbudscore.BatteryComponent
import com.horus.earbudscore.BatteryFreshness
import com.horus.earbudscore.BatteryReading
import com.horus.earbudscore.CanonicalCatalogDocument
import com.horus.earbudscore.CanonicalCatalogLoader
import com.horus.earbudscore.CanonicalModelRecord
import com.horus.earbudscore.CapabilityEvidenceRecord
import com.horus.earbudscore.CapabilitySupportState
import com.horus.earbudscore.CapabilityVerification
import com.horus.earbudscore.CaseOpenPopupStateMachine
import com.horus.earbudscore.ChargingCaseType
import com.horus.earbudscore.DeviceCapabilityId
import com.horus.earbudscore.DeviceFormFactor
import com.horus.earbudscore.DeviceIdentityConfidence
import com.horus.earbudscore.DeviceIdentitySignals
import com.horus.earbudscore.DeviceVisualAsset
import com.horus.earbudscore.DeviceVisualAssetResolver
import com.horus.earbudscore.EarbudModelDefinition
import com.horus.earbudscore.EvidenceLevel
import com.horus.earbudscore.IdentityMatchOutcome
import com.horus.earbudscore.IdentityMatchResult
import com.horus.earbudscore.MultiSourceBatteryAggregator
import com.horus.earbudscore.NearbyPopupObservation
import com.horus.earbudscore.PopupDecision
import com.horus.earbudscore.UnifiedDeviceIdentityEngine
import com.horus.earbudscore.UniversalCapabilityRegistry
import com.horus.earbudscore.VisualAssetComponent
import com.horus.earbudscore.VisualAssetResolutionLevel
import java.io.File
import java.security.MessageDigest
import com.horus.earbudscore.TelemetrySource as CoreTelemetrySource

enum class UniversalDeviceVerificationMode {
    REAL_DEVICE,
    RESEARCH_ONLY_PROBABLE,
    UNVERIFIED_READ_ONLY,
}

data class UniversalCatalogModelMeta(
    val definition: EarbudModelDefinition,
    val verificationState: String,
    val provenanceConfidence: String?,
    val canonical: CanonicalModelRecord? = null,
)

data class UniversalCatalogDocument(
    val schemaVersion: Int,
    val catalogVersion: String,
    val models: List<UniversalCatalogModelMeta>,
    val canonicalDocument: CanonicalCatalogDocument? = null,
)

@Immutable
data class UniversalCompanionUiState(
    val deviceKey: String = "default_device",
    val displayName: String = "",
    val manufacturer: String? = null,
    val catalogModelId: String? = null,
    val identityConfidence: DeviceIdentityConfidence = DeviceIdentityConfidence.UNKNOWN_DEVICE,
    val identityMatchOutcome: IdentityMatchOutcome = IdentityMatchOutcome.UNKNOWN_DEVICE,
    val identityEvidenceLevel: EvidenceLevel = EvidenceLevel.E0_UNKNOWN,
    val verificationMode: UniversalDeviceVerificationMode = UniversalDeviceVerificationMode.UNVERIFIED_READ_ONLY,
    val isReadOnly: Boolean = true,
    val formFactor: DeviceFormFactor = DeviceFormFactor.UNKNOWN,
    val chargingCaseType: ChargingCaseType = ChargingCaseType.RELAYED_THROUGH_EARBUDS,
    val visualAsset: DeviceVisualAsset = DeviceVisualAssetResolver.resolve(null, VisualAssetComponent.BOTH_EARBUDS),
    val hasUserCustomPhoto: Boolean = false,
    val leftBattery: BatteryReading? = null,
    val rightBattery: BatteryReading? = null,
    val caseBattery: BatteryReading? = null,
    val singleHeadphoneBattery: BatteryReading? = null,
    val hardwareAncState: CapabilitySupportState = CapabilitySupportState.UNSUPPORTED_BY_PROTOCOL,
    val firmwareUpdateState: CapabilitySupportState = CapabilitySupportState.NEEDS_OFFICIAL_APP,
    val capabilityEvidence: Map<String, CapabilityEvidenceRecord> = emptyMap(),
    val popupDecision: PopupDecision? = null,
    val catalogVersion: String = "",
)

/**
 * Single-source loader for `assets/device_catalog/universal_models_v1.json`.
 * Delegates parsing and validation directly to `:earbuds-core` [CanonicalCatalogLoader].
 */
object UniversalModelCatalogLoader {
    const val ASSET_PATH = CanonicalCatalogLoader.CANONICAL_ASSET_PATH

    fun loadFromAssets(context: Context): UniversalCatalogDocument {
        val canonical = CanonicalCatalogBridge.loadCanonicalFromAssets(context)
        return fromCanonical(canonical)
    }

    fun parse(rawJson: String): UniversalCatalogDocument =
        fromCanonical(CanonicalCatalogLoader.parse(rawJson))

    fun fromCanonical(canonical: CanonicalCatalogDocument): UniversalCatalogDocument =
        UniversalCatalogDocument(
            schemaVersion = canonical.schemaVersion,
            catalogVersion = canonical.catalogVersion,
            models = canonical.models.map { rec ->
                UniversalCatalogModelMeta(
                    definition = rec.definition,
                    verificationState = rec.verificationState,
                    provenanceConfidence = rec.provenanceConfidence,
                    canonical = rec,
                )
            },
            canonicalDocument = canonical,
        )
}

/**
 * Local-only per-device custom photo store (never uploaded, never embeds raw MACs in filenames).
 * Kept completely isolated from AuthoritativeDeviceRepository schema v3.
 */
class UniversalCustomPhotoStore(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val photoDir: File by lazy {
        File(context.filesDir, "device_custom_photos").apply { mkdirs() }
    }

    fun getPhotoPath(deviceKey: String): String? {
        val path = prefs.getString(keyHash(deviceKey), null) ?: return null
        return if (File(path).isFile) path else null
    }

    fun savePhotoFromUri(deviceKey: String, uri: Uri): String? {
        val hash = keyHash(deviceKey)
        val outFile = File(photoDir, "dev_$hash.img")
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            } ?: return null
            if (!outFile.isFile || outFile.length() == 0L) return null
            prefs.edit().putString(hash, outFile.absolutePath).apply()
            outFile.absolutePath
        }.getOrNull()
    }

    fun clearPhoto(deviceKey: String) {
        val hash = keyHash(deviceKey)
        prefs.getString(hash, null)?.let { runCatching { File(it).delete() } }
        prefs.edit().remove(hash).apply()
    }

    companion object {
        private const val PREFS_NAME = "horus_universal_custom_photos"

        fun keyHash(rawKey: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(rawKey.trim().lowercase().toByteArray())
            return digest.take(12).joinToString("") { "%02x".format(it) }
        }
    }
}

/**
 * WP-03.06 Read-Only Core-to-App Vertical Slice Bridge.
 * Feeds live discovery/battery snapshots into [:earbuds-core] without modifying
 * AuthoritativeDeviceRepository schema v3 or issuing any hardware writes.
 */
class UniversalCompanionBridge(
    private val catalog: UniversalCatalogDocument,
    private val popupStateMachine: CaseOpenPopupStateMachine = CaseOpenPopupStateMachine(),
) {
    fun evaluate(
        snap: AuthoritativeBatterySnapshot,
        nowEpochMs: Long,
        userPhotoPath: String? = null,
        isBondedOrConfirmed: Boolean = true,
        singleGenericPercent: Int? = null,
    ): UniversalCompanionUiState {
        val matchResult = matchUnified(snap)
        val matchedMeta = matchResult.matchedModel?.let { rec ->
            catalog.models.firstOrNull { it.definition.catalogModelId == rec.definition.catalogModelId }
        }
        val model = matchedMeta?.definition
        val isConnected = snap.connectionState == HorusConnectionState.CONNECTED ||
            snap.connectionState == HorusConnectionState.IDENTIFIED ||
            snap.connectionState == HorusConnectionState.DISCOVERED

        val (confidence, verificationMode) = resolveConfidenceAndMode(snap, matchedMeta, matchResult)
        val formFactor = model?.formFactor ?: DeviceFormFactor.UNKNOWN
        val caseType = model?.chargingCaseType ?: ChargingCaseType.RELAYED_THROUGH_EARBUDS

        val registry = UniversalCapabilityRegistry.forGenericReadOnlyDevice(model?.catalogModelId ?: "generic")
        model?.declaredCapabilities?.values?.forEach { registry.register(it) }

        val aggregator = MultiSourceBatteryAggregator()
        val coreSource = mapTelemetrySource(snap.batteryTelemetrySource)
        if (caseType == ChargingCaseType.CASE_BATTERY_NOT_EXPOSED) {
            aggregator.recordCaseNotExposed(coreSource)
        }

        val isSingleHeadphoneForm = formFactor == DeviceFormFactor.OVER_EAR_HEADPHONE
        val hasSplitEarbuds = snap.leftPercent != null || snap.rightPercent != null

        if (singleGenericPercent != null && !hasSplitEarbuds) {
            aggregator.record(
                BatteryReading(
                    component = BatteryComponent.HEADPHONE,
                    percent = singleGenericPercent.takeIf { it in 0..100 },
                    isCharging = null,
                    source = coreSource,
                    observedAtEpochMs = snap.lastUpdatedEpochMs ?: nowEpochMs,
                    confidence = 0.80f,
                    freshness = BatteryFreshness.LIVE,
                ),
            )
        } else {
            val safeLeft = snap.leftPercent?.takeIf { it in 0..100 }
            if (safeLeft != null) {
                aggregator.record(
                    BatteryReading(
                        component = BatteryComponent.LEFT_EARBUD,
                        percent = safeLeft,
                        isCharging = snap.leftCharging,
                        source = coreSource,
                        observedAtEpochMs = snap.lastUpdatedEpochMs,
                        confidence = 0.90f,
                        freshness = BatteryFreshness.LIVE,
                    ),
                )
            }
            val safeRight = snap.rightPercent?.takeIf { it in 0..100 }
            if (safeRight != null) {
                aggregator.record(
                    BatteryReading(
                        component = BatteryComponent.RIGHT_EARBUD,
                        percent = safeRight,
                        isCharging = snap.rightCharging,
                        source = coreSource,
                        observedAtEpochMs = snap.lastUpdatedEpochMs,
                        confidence = 0.90f,
                        freshness = BatteryFreshness.LIVE,
                    ),
                )
            }
            val safeCase = snap.casePercent?.takeIf { it in 0..100 }
            if (caseType != ChargingCaseType.CASE_BATTERY_NOT_EXPOSED && safeCase != null) {
                aggregator.record(
                    BatteryReading(
                        component = BatteryComponent.CHARGING_CASE,
                        percent = safeCase,
                        isCharging = snap.caseCharging,
                        source = coreSource,
                        observedAtEpochMs = snap.lastUpdatedEpochMs,
                        confidence = 0.90f,
                        freshness = BatteryFreshness.LIVE,
                    ),
                )
            }
        }

        val singleReading = if (singleGenericPercent != null && !hasSplitEarbuds) {
            aggregator.evaluateComponent(BatteryComponent.HEADPHONE, nowEpochMs, isConnected, caseType).selected
        } else if (isSingleHeadphoneForm && !hasSplitEarbuds) {
            aggregator.evaluateComponent(BatteryComponent.HEADPHONE, nowEpochMs, isConnected, caseType).selected
        } else {
            null
        }

        val leftReading = if (singleReading == null) {
            aggregator.evaluateComponent(BatteryComponent.LEFT_EARBUD, nowEpochMs, isConnected, caseType).selected
        } else {
            null
        }
        val rightReading = if (singleReading == null) {
            aggregator.evaluateComponent(BatteryComponent.RIGHT_EARBUD, nowEpochMs, isConnected, caseType).selected
        } else {
            null
        }
        val caseReading = if (singleReading == null) {
            aggregator.evaluateComponent(BatteryComponent.CHARGING_CASE, nowEpochMs, isConnected, caseType).selected
        } else {
            null
        }

        val visualComponent = if (isSingleHeadphoneForm) {
            VisualAssetComponent.OVER_EAR_HEADPHONE
        } else {
            VisualAssetComponent.BOTH_EARBUDS
        }
        val visualAsset = DeviceVisualAssetResolver.resolve(
            model = model,
            component = visualComponent,
            userPhotoLocalPath = userPhotoPath,
        )

        val deviceKey = buildStableDeviceKey(snap, model)
        val popupDecision = when (snap.lidEvent) {
            LidEventState.OPEN_VERIFIED -> popupStateMachine.onObservation(
                NearbyPopupObservation(
                    ephemeralDeviceKey = deviceKey,
                    isBondedOrUserConfirmed = isBondedOrConfirmed,
                    lidOpen = true,
                    observedAtEpochMs = nowEpochMs,
                ),
            )
            LidEventState.CLOSED_OR_SILENT -> popupStateMachine.onObservation(
                NearbyPopupObservation(
                    ephemeralDeviceKey = deviceKey,
                    isBondedOrUserConfirmed = isBondedOrConfirmed,
                    lidOpen = false,
                    observedAtEpochMs = nowEpochMs,
                ),
            )
            LidEventState.UNKNOWN -> null
        }

        return UniversalCompanionUiState(
            deviceKey = deviceKey,
            displayName = model?.marketingModelName ?: snap.deviceName,
            manufacturer = model?.manufacturer ?: matchResult.manufacturer,
            catalogModelId = model?.catalogModelId,
            identityConfidence = confidence,
            identityMatchOutcome = matchResult.outcome,
            identityEvidenceLevel = matchResult.evidenceLevel,
            verificationMode = verificationMode,
            isReadOnly = true,
            formFactor = formFactor,
            chargingCaseType = caseType,
            visualAsset = visualAsset,
            hasUserCustomPhoto = visualAsset.resolutionLevel == VisualAssetResolutionLevel.LEVEL_D_USER_PHOTO,
            leftBattery = leftReading,
            rightBattery = rightReading,
            caseBattery = caseReading,
            singleHeadphoneBattery = singleReading,
            hardwareAncState = registry.stateOf(DeviceCapabilityId.AUDIO_HARDWARE_ANC),
            firmwareUpdateState = registry.stateOf(DeviceCapabilityId.OPERATION_FIRMWARE_UPDATE),
            capabilityEvidence = matchedMeta?.canonical?.capabilityEvidence?.allRecords()?.associateBy { it.capabilityKey }.orEmpty(),
            popupDecision = popupDecision,
            catalogVersion = catalog.catalogVersion,
        )
    }

    private fun canonicalDocument(): CanonicalCatalogDocument =
        catalog.canonicalDocument ?: CanonicalCatalogDocument(
            schemaVersion = catalog.schemaVersion,
            catalogVersion = catalog.catalogVersion,
            models = catalog.models.map { meta ->
                meta.canonical ?: CanonicalModelRecord(
                    definition = meta.definition,
                    verificationState = meta.verificationState,
                    provenanceConfidence = meta.provenanceConfidence,
                )
            },
        )

    private fun matchUnified(snap: AuthoritativeBatterySnapshot): IdentityMatchResult =
        UnifiedDeviceIdentityEngine.match(
            signals = DeviceIdentitySignals(
                advertisedName = snap.deviceName,
                fastPairModelIdHex = snap.fastPairModelIdHex,
                observedModelNumber = snap.modelNumber,
                hasFastPairServiceUuid = snap.batteryTelemetrySource == TelemetrySource.FAST_PAIR_ADVERTISEMENT,
            ),
            catalog = canonicalDocument(),
        )

    private fun resolveConfidenceAndMode(
        snap: AuthoritativeBatterySnapshot,
        matchedMeta: UniversalCatalogModelMeta?,
        matchResult: IdentityMatchResult,
    ): Pair<DeviceIdentityConfidence, UniversalDeviceVerificationMode> {
        if (matchedMeta != null && matchResult.outcome != IdentityMatchOutcome.CONFLICTING_IDENTITY_EVIDENCE) {
            val isOwnerVerified = matchedMeta.verificationState.equals("OWNER_DEVICE_VERIFIED", ignoreCase = true) &&
                (matchResult.outcome == IdentityMatchOutcome.EXACT_MODEL_AND_REVISION ||
                    matchResult.outcome == IdentityMatchOutcome.EXACT_MODEL_UNKNOWN_REVISION)
            return if (isOwnerVerified) {
                DeviceIdentityConfidence.EXACT_MODEL_VERIFIED to UniversalDeviceVerificationMode.REAL_DEVICE
            } else {
                DeviceIdentityConfidence.PROBABLE_MODEL to UniversalDeviceVerificationMode.RESEARCH_ONLY_PROBABLE
            }
        }
        val hasDevice = !snap.deviceAddress.isNullOrBlank() ||
            (snap.deviceName.isNotBlank() && !snap.deviceName.equals("No device selected", ignoreCase = true))
        return if (hasDevice) {
            DeviceIdentityConfidence.GENERIC_AUDIO_DEVICE to UniversalDeviceVerificationMode.UNVERIFIED_READ_ONLY
        } else {
            DeviceIdentityConfidence.UNKNOWN_DEVICE to UniversalDeviceVerificationMode.UNVERIFIED_READ_ONLY
        }
    }

    private fun buildStableDeviceKey(snap: AuthoritativeBatterySnapshot, model: EarbudModelDefinition?): String {
        val raw = snap.deviceAddress?.takeIf { it.isNotBlank() }
            ?: model?.catalogModelId
            ?: snap.modelNumber?.takeIf { it.isNotBlank() }
            ?: "default_device"
        return UniversalCustomPhotoStore.keyHash(raw)
    }

    private fun mapTelemetrySource(source: TelemetrySource): CoreTelemetrySource = when (source) {
        TelemetrySource.FAST_PAIR_ADVERTISEMENT -> CoreTelemetrySource.FAST_PAIR_ADVERTISEMENT
        TelemetrySource.GATT_STANDARD_BAS,
        TelemetrySource.GATT_STANDARD_DIS,
        -> CoreTelemetrySource.GATT_STANDARD
        TelemetrySource.AUDIO_MANAGER_HEADSET -> CoreTelemetrySource.AUDIO_MANAGER
        TelemetrySource.VENDOR_PROTOCOL -> CoreTelemetrySource.DRIVER_PACK
        TelemetrySource.UNKNOWN -> CoreTelemetrySource.UNKNOWN
    }
}
