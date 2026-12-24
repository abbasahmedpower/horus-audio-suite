package com.horus.audiocompanion.media.video

import androidx.media3.common.C

data class AudioSessionRebindEvent(
    val playerGeneration: Long,
    val audioSessionId: Int,
)

sealed class AudioSessionRebindResult {
    data class Bound(val event: AudioSessionRebindEvent) : AudioSessionRebindResult()
    data class RejectedInvalidSession(val audioSessionId: Int) : AudioSessionRebindResult()
    data class RejectedStaleGeneration(val eventGeneration: Long, val activeGeneration: Long) : AudioSessionRebindResult()
    data class IgnoredDuplicate(val event: AudioSessionRebindEvent) : AudioSessionRebindResult()
}

/**
 * R02-C: Generation-guarded AudioSessionId rebind coordinator for Media3 playback rebuilds.
 * - Rejects [C.AUDIO_SESSION_ID_UNSET] and non-positive session IDs.
 * - Rejects stale callbacks originating from superseded player generations.
 * - Suppresses duplicate emissions for the same `(generation, sessionId)`.
 * - Strictly notification-only: NEVER attaches AudioEffects or mutates WP-02 boost/session internals.
 */
class HorusAudioSessionRebindCoordinator(
    private val onValidSessionBound: (AudioSessionRebindEvent) -> Unit,
) {
    @Volatile
    var activeGeneration: Long = 0L
        private set

    @Volatile
    var lastBoundSessionId: Int? = null
        private set

    private var lastBoundGeneration: Long = -1L

    @Synchronized
    fun onPlayerGenerationAdvanced(newGeneration: Long) {
        if (newGeneration > activeGeneration) {
            activeGeneration = newGeneration
        }
    }

    @Synchronized
    fun onAudioSessionIdChanged(
        playerGeneration: Long,
        audioSessionId: Int,
    ): AudioSessionRebindResult {
        if (playerGeneration < activeGeneration) {
            return AudioSessionRebindResult.RejectedStaleGeneration(playerGeneration, activeGeneration)
        }
        if (playerGeneration > activeGeneration) {
            activeGeneration = playerGeneration
        }
        if (audioSessionId == C.AUDIO_SESSION_ID_UNSET || audioSessionId <= 0) {
            return AudioSessionRebindResult.RejectedInvalidSession(audioSessionId)
        }
        val event = AudioSessionRebindEvent(playerGeneration = playerGeneration, audioSessionId = audioSessionId)
        if (lastBoundGeneration == playerGeneration && lastBoundSessionId == audioSessionId) {
            return AudioSessionRebindResult.IgnoredDuplicate(event)
        }
        lastBoundGeneration = playerGeneration
        lastBoundSessionId = audioSessionId
        onValidSessionBound(event)
        return AudioSessionRebindResult.Bound(event)
    }
}
