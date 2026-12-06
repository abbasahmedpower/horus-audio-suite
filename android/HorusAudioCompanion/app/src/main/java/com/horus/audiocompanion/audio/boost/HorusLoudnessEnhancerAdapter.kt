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
) : HorusEffectHandle {
    override val backendType: AudioEffectBackend = AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER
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
        return try {
            enhancer.setTargetGain(mb)
            AudioEffectStatus.UPDATED
        } catch (t: Throwable) {
            HorusLog.log("HorusLoudness", "setTargetGain($mb) failed: ${t.javaClass.simpleName}: ${t.message}")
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
            Result.success(HorusLoudnessEnhancerHandle(sessionId, enhancer, onControlLost))
        } catch (t: Throwable) {
            HorusLog.log("HorusEffectFactory", "Create failed for session=${sessionId.id}: ${t.javaClass.simpleName}: ${t.message}")
            Result.failure(t)
        }
    }
}
