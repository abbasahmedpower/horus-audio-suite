package com.horus.audiocompanion.audio.boost

import android.media.audiofx.LoudnessEnhancer
import com.horus.audiocompanion.engine.HorusLog

/**
 * Clean-room Android LoudnessEnhancer adapter:
 * - Normal priority only (never Integer.MAX_VALUE).
 * - Requires nonzero valid sessionId (never treats session 0 as global proof).
 * - Updates gain in place without re-creating the effect on slider drags.
 * - Releases exactly once.
 */
class HorusLoudnessEnhancerHandle(
    private val sessionId: AudioSessionId,
    private val enhancer: LoudnessEnhancer,
    private val onControlLost: (AudioSessionId) -> Unit,
    override val backendType: AudioEffectBackend = AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER,
) : HorusEffectHandle {
    private var released = false

    init {
        runCatching {
            enhancer.setControlStatusListener { _, controlGranted ->
                if (!controlGranted) {
                    HorusLog.log("HorusLoudness", "Control lost for session=${sessionId.id}")
                    onControlLost(sessionId)
                }
            }
        }
    }

    override fun setTargetGainMillibels(mb: Int): AudioEffectStatus {
        if (released) return AudioEffectStatus.RELEASED
        // WP1.4: Single cap source enforced defensively against HorusBoostPolicy
        val cappedMb = HorusBoostPolicy.dbToMillibelsFor(
            requestedDb = mb / 100.0f,
            tier = BoostPolicyTier.LAB,
            backend = backendType,
        ).millibels
        return try {
            enhancer.setTargetGain(cappedMb)
            AudioEffectStatus.UPDATED
        } catch (t: Throwable) {
            HorusLog.log("HorusLoudness", "setTargetGain($cappedMb) failed: ${t.javaClass.simpleName}: ${t.message}")
            AudioEffectStatus.UPDATE_FAILED
        }
    }

    override fun setEnabled(enabled: Boolean): AudioEffectStatus {
        if (released) return AudioEffectStatus.RELEASED
        return try {
            val res = enhancer.setEnabled(enabled)
            if (res == android.media.audiofx.AudioEffect.SUCCESS && enhancer.enabled == enabled) {
                if (enabled) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
            } else {
                AudioEffectStatus.CONTROL_NOT_GRANTED
            }
        } catch (t: Throwable) {
            HorusLog.log("HorusLoudness", "setEnabled($enabled) failed: ${t.javaClass.simpleName}: ${t.message}")
            AudioEffectStatus.UPDATE_FAILED
        }
    }

    override fun hasControl(): Boolean = if (released) false else runCatching { enhancer.hasControl() }.getOrDefault(false)

    override fun release(): AudioEffectStatus {
        if (released) return AudioEffectStatus.RELEASED
        released = true
        runCatching { enhancer.setControlStatusListener(null) }
        runCatching { enhancer.enabled = false }
        runCatching { enhancer.release() }
        runCatching { android.util.Log.i("HorusLoudness", "RELEASED sid=${sessionId.id}") }
        return AudioEffectStatus.RELEASED
    }
}

class AndroidLoudnessEnhancerFactory : HorusAudioEffectFactory {
    override fun createForSession(
        sessionId: AudioSessionId,
        onControlLost: (AudioSessionId) -> Unit,
    ): Result<HorusEffectHandle> {
        if (!sessionId.isValidNonZero) {
            return Result.failure(IllegalArgumentException("Session ID must be nonzero (${sessionId.id})"))
        }
        return try {
            val enhancer = LoudnessEnhancer(sessionId.id)
            val desc = runCatching { enhancer.descriptor }.getOrNull()
            val ctrl = runCatching { enhancer.hasControl() }.getOrDefault(false)
            runCatching {
                android.util.Log.i(
                    "HorusLoudness",
                    "CREATED sid=${sessionId.id} hasControl=$ctrl descName=${desc?.name} descImpl=${desc?.implementor} uuid=${desc?.uuid}",
                )
            }
            Result.success(HorusLoudnessEnhancerHandle(sessionId, enhancer, onControlLost))
        } catch (t: Throwable) {
            HorusLog.log("HorusEffectFactory", "Create failed for session=${sessionId.id}: ${t.javaClass.simpleName}: ${t.message}")
            Result.failure(t)
        }
    }

    override fun createVerifiedGlobalSessionZero(
        onControlLost: (AudioSessionId) -> Unit,
    ): Result<HorusEffectHandle> {
        return try {
            val enhancer = LoudnessEnhancer(0)
            val ctrl = runCatching { enhancer.hasControl() }.getOrDefault(false)
            runCatching {
                android.util.Log.i("HorusLoudness", "CREATED_VERIFIED_SESSION_ZERO hasControl=$ctrl")
            }
            Result.success(
                HorusLoudnessEnhancerHandle(
                    sessionId = AudioSessionId(0),
                    enhancer = enhancer,
                    onControlLost = onControlLost,
                    backendType = AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO,
                ),
            )
        } catch (t: Throwable) {
            HorusLog.log("HorusEffectFactory", "Verified Session-0 create failed: ${t.javaClass.simpleName}: ${t.message}")
            Result.failure(t)
        }
    }
}
