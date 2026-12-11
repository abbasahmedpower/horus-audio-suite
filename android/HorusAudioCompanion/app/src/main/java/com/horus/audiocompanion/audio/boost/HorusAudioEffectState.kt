package com.horus.audiocompanion.audio.boost

/**
 * Backend abstraction so LoudnessEnhancer / DynamicsProcessing lifecycle,
 * slider drag non-recreation, and failure injection can be unit-tested on JVM.
 */
interface HorusEffectHandle {
    val backendType: AudioEffectBackend
    fun setTargetGainMillibels(mb: Int): AudioEffectStatus
    fun setEnabled(enabled: Boolean): AudioEffectStatus
    fun hasControl(): Boolean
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

data class BoostEngineUiState(
    val masterEnabled: Boolean = false,
    val policyTier: BoostPolicyTier = BoostPolicyTier.DEFAULT_SAFE,
    val requestedIntensity: RequestedBoostIntensity = RequestedBoostIntensity(0),
    val targetGainDb: TargetGainDb = TargetGainDb(0.0f),
    val targetGainMb: TargetGainMillibels = TargetGainMillibels(0),
    val activeBackend: AudioEffectBackend = AudioEffectBackend.NONE,
    val activeStatus: AudioEffectStatus = AudioEffectStatus.DISABLED,
    val capability: AudioEffectCapability = AudioEffectCapability.HORUS_OWNED_SESSION_SUPPORTED,
    val activeSessions: List<ManagedSessionEntry> = emptyList(),
    val globalMixEnabled: Boolean = false,
    val globalMixVerifiedDeltaDb: Float? = null,
    val globalMixReason: String = "Disabled (opt-in only after per-route measured Truth Probe)",
)
