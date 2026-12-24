package com.horus.audiocompanion.audio.boost

import kotlin.math.abs

enum class HorusBoostPowerTier {
    CLEAN_STUDIO,
    EXTREME_DIRECT,
    UNLEASHED_OVERDRIVE,
}

data class HorusExternalDspParams(
    val boostEnabled: Boolean = false,
    val targetGainDb: Float = 0.0f,
    val eqBandsDb: FloatArray = FloatArray(10) { 0.0f },
    val preampDb: Float = 0.0f,
    val bassStrength: Int = 0,
    val nightModeEnabled: Boolean = false,
    val muted: Boolean = false,
    val eqBypass: Boolean = false,
) {
    val hasActiveProcessing: Boolean
        get() = muted ||
            nightModeEnabled ||
            bassStrength > 0 ||
            (boostEnabled && targetGainDb > 0.05f) ||
            (!eqBypass && (abs(preampDb) > 0.05f || eqBandsDb.any { abs(it) > 0.05f }))

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HorusExternalDspParams) return false
        return boostEnabled == other.boostEnabled &&
            targetGainDb == other.targetGainDb &&
            eqBandsDb.contentEquals(other.eqBandsDb) &&
            preampDb == other.preampDb &&
            bassStrength == other.bassStrength &&
            nightModeEnabled == other.nightModeEnabled &&
            muted == other.muted &&
            eqBypass == other.eqBypass
    }

    override fun hashCode(): Int {
        var result = boostEnabled.hashCode()
        result = 31 * result + targetGainDb.hashCode()
        result = 31 * result + eqBandsDb.contentHashCode()
        result = 31 * result + preampDb.hashCode()
        result = 31 * result + bassStrength
        result = 31 * result + nightModeEnabled.hashCode()
        result = 31 * result + muted.hashCode()
        result = 31 * result + eqBypass.hashCode()
        return result
    }
}

/**
 * Backend abstraction so DynamicsProcessing / LoudnessEnhancer / Equalizer / BassBoost lifecycle,
 * slider drag non-recreation, and failure injection can be unit-tested on JVM.
 */
interface HorusEffectHandle {
    val backendType: AudioEffectBackend
    fun setTargetGainMillibels(mb: Int): AudioEffectStatus
    fun setEnabled(enabled: Boolean): AudioEffectStatus
    fun applyDspParams(params: HorusExternalDspParams): AudioEffectStatus {
        val mb = if (params.muted || !params.boostEnabled) 0 else (params.targetGainDb.coerceAtLeast(0f) * 100f).toInt()
        val upd = setTargetGainMillibels(mb)
        if (upd == AudioEffectStatus.UPDATE_FAILED) return upd
        return setEnabled(!params.muted && params.boostEnabled && mb > 0)
    }
    fun hasControl(): Boolean
    fun readBackTargetGainMillibels(): Int? = null
    fun isVendorClamped(): Boolean = false
    fun activeEffectCount(): Int = 1
    fun appliedEqAllBandGainMb(): Int = 0
    fun release(): AudioEffectStatus
}

enum class SessionDiscoverySource {
    BROADCAST_OPEN_EFFECT_SESSION,
    SHIZUKU_DUMPSYS_AUDIO,
    EXPERIMENTAL_SESSION_ZERO,
    EXPERIMENTAL_PLAYBACK_CAPTURE,
    MEDIA_NOTIFICATION_ONLY,
}

fun interface HorusAudioEffectFactory {
    fun createForSession(
        sessionId: AudioSessionId,
        onControlLost: (AudioSessionId) -> Unit,
    ): Result<HorusEffectHandle>

    /**
     * Explicitly opt-in Session-0 creation, callable ONLY after [TruthProbeEvaluator]
     * verifies a real measured digital delta on the active `(device, outputRoute)`.
     */
    fun createVerifiedGlobalSessionZero(
        onControlLost: (AudioSessionId) -> Unit,
    ): Result<HorusEffectHandle> =
        Result.failure(UnsupportedOperationException("Global Session-0 backend not provided by factory"))
}

data class ManagedSessionEntry(
    val packageIdentity: AudioPackageIdentity,
    val sessionId: AudioSessionId,
    val backend: AudioEffectBackend,
    val status: AudioEffectStatus,
    val capability: AudioEffectCapability,
    val appliedGainDb: Float,
    val reason: String,
    val updatedAtMs: Long,
    val discoverySource: SessionDiscoverySource = SessionDiscoverySource.BROADCAST_OPEN_EFFECT_SESSION,
    val measuredDeltaDb: Float? = null,
)

enum class BoostActivationState {
    OFF,
    REQUESTED,
    INITIALIZING,
    ACTIVE_LOCAL_SESSION,
    ACTIVE_SUPPORTED_TARGET,
    STANDBY_ZERO_GAIN,
    WAITING_FOR_TARGET,
    LIMITED_PLATFORM_SUPPORT,
    WAITING_FOR_ROUTE,
    FAILED,
}

data class BoostEngineUiState(
    val masterEnabled: Boolean = false,
    val activationState: BoostActivationState = BoostActivationState.OFF,
    val policyTier: BoostPolicyTier = BoostPolicyTier.DEFAULT_SAFE,
    val requestedIntensity: RequestedBoostIntensity = RequestedBoostIntensity(0),
    val targetGainDb: TargetGainDb = TargetGainDb(0.0f),
    val targetGainMb: TargetGainMillibels = TargetGainMillibels(0),
    val boostIndex: Int = 0,
    val powerTier: HorusBoostPowerTier = HorusBoostPowerTier.CLEAN_STUDIO,
    val readBackGainMb: Int? = null,
    val eqAllBandGainMb: Int = 0,
    val activeEffectCount: Int = 0,
    val halMaxGainMbProbed: Int? = null,
    val vendorClamped: Boolean = false,
    val hasControl: Boolean = false,
    val activeBackend: AudioEffectBackend = AudioEffectBackend.NONE,
    val activeStatus: AudioEffectStatus = AudioEffectStatus.DISABLED,
    val capability: AudioEffectCapability = AudioEffectCapability.HORUS_OWNED_SESSION_SUPPORTED,
    val activeSessions: List<ManagedSessionEntry> = emptyList(),
    val globalMixEnabled: Boolean = false,
    val globalMixVerifiedDeltaDb: Float? = null,
    val globalMixReason: String = "Disabled (opt-in only after per-route measured Truth Probe)",
    val dspParams: HorusExternalDspParams = HorusExternalDspParams(),
    val lastInitSuccessAtMs: Long? = null,
    val lastFailureReason: String? = null,
)
