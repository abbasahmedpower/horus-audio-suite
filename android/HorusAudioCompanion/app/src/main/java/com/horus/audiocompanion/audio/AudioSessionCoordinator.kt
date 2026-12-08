package com.horus.audiocompanion.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicLong

enum class HorusAudioStreamType {
    NONE,
    HORUS_MUSIC,
    HORUS_VIDEO,
    FIND_MY_BUDS,
    TRANSPARENCY_MONITOR,
    TEST_TONE,
}

data class AudioSessionSnapshot(
    val activeStream: HorusAudioStreamType = HorusAudioStreamType.NONE,
    val sessionGeneration: Long = 0L,
    val configuredBoostPercent: Int = 0,
    val requestedGainDb: Float = 0.0f,
    val effectiveDigitalGainDb: Float = 0.0f,
    val limiterReductionDb: Float = 0.0f,
    val dspScopeLabel: String = "Idle — No active HORUS stream",
    val externalAppDspLabel: String = "External apps: UNAVAILABLE (Android OS boundary; OEM/system integration required)",
)

/** Unified 4-in-1 module coordinator alias (audio_studio, device_center, video_player, music_player). */
typealias HorusSessionCoordinator = AudioSessionCoordinator

/**
 * Single authoritative session coordinator preventing Music, Video, Find My Buds,
 * Transparency Monitor, and Test Tones from overlapping or competing for AudioFocus.
 */
class AudioSessionCoordinator {
    private val _snapshot = MutableStateFlow(AudioSessionSnapshot())
    val snapshot: StateFlow<AudioSessionSnapshot> = _snapshot.asStateFlow()

    private val gen = AtomicLong(0L)
    private val stopHandlers = mutableMapOf<HorusAudioStreamType, () -> Unit>()

    @Synchronized
    fun registerStopHandler(type: HorusAudioStreamType, onStop: () -> Unit) {
        stopHandlers[type] = onStop
    }

    @Synchronized
    fun unregisterStopHandler(type: HorusAudioStreamType) {
        stopHandlers.remove(type)
    }

    /**
     * Deterministic lifecycle teardown: stops every registered stream handler and resets state.
     */
    @Synchronized
    fun stopAllSessions() {
        val handlers = stopHandlers.values.toList()
        for (handler in handlers) {
            runCatching { handler.invoke() }
        }
        _snapshot.value = _snapshot.value.copy(
            activeStream = HorusAudioStreamType.NONE,
            requestedGainDb = 0.0f,
            effectiveDigitalGainDb = 0.0f,
            limiterReductionDb = 0.0f,
            dspScopeLabel = "Idle — No active HORUS stream",
        )
    }

    @Synchronized
    fun acquireSession(type: HorusAudioStreamType): Long {
        val prev = _snapshot.value.activeStream
        if (prev != HorusAudioStreamType.NONE && prev != type) {
            stopHandlers[prev]?.invoke()
        }
        val nextGen = gen.incrementAndGet()
        val scope = when (type) {
            HorusAudioStreamType.HORUS_MUSIC -> "HORUS Player DSP (Music AudioTrack)"
            HorusAudioStreamType.HORUS_VIDEO -> "Platform Video Audio Path (MediaPlayer)"
            HorusAudioStreamType.FIND_MY_BUDS -> "Find My Buds Acoustic Tone"
            HorusAudioStreamType.TRANSPARENCY_MONITOR -> "Experimental Transparency Monitor (Mic -> Headset)"
            HorusAudioStreamType.TEST_TONE -> "HORUS Test Tone Generator"
            HorusAudioStreamType.NONE -> "Idle — No active HORUS stream"
        }
        _snapshot.value = _snapshot.value.copy(
            activeStream = type,
            sessionGeneration = nextGen,
            dspScopeLabel = scope,
        )
        return nextGen
    }

    @Synchronized
    fun releaseSession(type: HorusAudioStreamType, generation: Long) {
        val cur = _snapshot.value
        if (cur.activeStream == type && (generation == 0L || cur.sessionGeneration == generation)) {
            _snapshot.value = cur.copy(
                activeStream = HorusAudioStreamType.NONE,
                effectiveDigitalGainDb = 0.0f,
                dspScopeLabel = "Idle — No active HORUS stream",
            )
        }
    }

    @Synchronized
    fun updateGainTelemetry(
        configuredPercent: Int,
        effectiveGainDb: Float,
        requestedGainDb: Float = effectiveGainDb,
        limiterReductionDb: Float = 0.0f,
    ) {
        _snapshot.value = _snapshot.value.copy(
            configuredBoostPercent = configuredPercent.coerceIn(0, 100),
            requestedGainDb = if (requestedGainDb.isFinite()) requestedGainDb else 0.0f,
            effectiveDigitalGainDb = if (effectiveGainDb.isFinite()) effectiveGainDb else 0.0f,
            limiterReductionDb = if (limiterReductionDb.isFinite()) limiterReductionDb.coerceAtLeast(0.0f) else 0.0f,
        )
    }
}
