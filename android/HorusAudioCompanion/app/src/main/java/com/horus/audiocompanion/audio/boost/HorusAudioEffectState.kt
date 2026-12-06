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

fun interface HorusAudioEffectFactory {
    fun createForSession(
        sessionId: AudioSessionId,
        onControlLost: (AudioSessionId) -> Unit,
    ): Result<HorusEffectHandle>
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
)
