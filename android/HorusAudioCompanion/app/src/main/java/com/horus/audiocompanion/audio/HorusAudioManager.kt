package com.horus.audiocompanion.audio

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.NoiseSuppressor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

enum class AudioRoutingPath {
    PATH_A_IN_APP_PCM_RUST,
    PATH_B_EXTERNAL_AUDIO_EFFECT,
    PATH_C_SYSTEM_STREAM_ONLY,
}

enum class EffectAttachStatus {
    DETACHED,
    ATTACHED_TARGET_SESSION,
    ATTACHED_GLOBAL_MIX_BEST_EFFORT,
    UNSUPPORTED_BY_OEM,
}

enum class NoiseControlCapability {
    HARDWARE_ANC_UNAVAILABLE_BT_LATENCY,
    HARDWARE_ANC_NATIVE_VERIFIED,
    ENC_MIC_SUPPRESSION_ACTIVE,
}

data class DspTelemetryFrame(
    val requestedGainDb: Float = 0.0f,
    val actualAppliedGainDb: Float = 0.0f,
    val peakOutputDbfs: Float = -120.0f,
    val maxGainReductionDb: Float = 0.0f,
    val limitedSamples: Long = 0L,
    val hardClippedSamples: Long = 0L,
    val sanitizedNonFiniteSamples: Long = 0L,
)

/**
 * Reusable pre-allocated telemetry sink for the real-time audio thread (zero allocation).
 */
class MutableDspTelemetrySink {
    var requestedGainDb: Float = 0.0f
    var actualAppliedGainDb: Float = 0.0f
    var peakOutputDbfs: Float = -120.0f
    var maxGainReductionDb: Float = 0.0f
    var limitedSamples: Long = 0L
    var hardClippedSamples: Long = 0L
    var sanitizedNonFiniteSamples: Long = 0L

    fun reset() {
        requestedGainDb = 0.0f
        actualAppliedGainDb = 0.0f
        peakOutputDbfs = -120.0f
        maxGainReductionDb = 0.0f
        limitedSamples = 0L
        hardClippedSamples = 0L
        sanitizedNonFiniteSamples = 0L
    }
}

data class HorusAudioState(
    val activePath: AudioRoutingPath = AudioRoutingPath.PATH_A_IN_APP_PCM_RUST,
    val boostDb: Float = 0.0f,
    val limiterCeilingDbtp: Float = HorusAudioManager.MANDATORY_LIMITER_CEILING_DBTP,
    val eqBandsDb: List<Float> = listOf(0f, 0f, 0f, 0f, 0f),
    val externalEffectStatus: EffectAttachStatus = EffectAttachStatus.DETACHED,
    val noiseControl: NoiseControlCapability = NoiseControlCapability.HARDWARE_ANC_UNAVAILABLE_BT_LATENCY,
    val overlayQuickAccessEnabled: Boolean = false,
    val latestDspTelemetry: DspTelemetryFrame = DspTelemetryFrame(),
    val lastWarning: String? = null,
)

/**
 * Lock-free native DSP FFI port (backed by Rust `rust_dsp_bridge.rs` via JNI).
 */
interface NativeDspBridge : Closeable {
    fun configure(gainDb: Float, ceilingDbtp: Float, bypass: Boolean)

    /**
     * Real-time audio-thread processing call. Implementations must not allocate or block,
     * and must write results into [outTelemetry].
     */
    fun processInterleavedF32(
        pcm: FloatArray,
        frameCount: Int,
        outTelemetry: MutableDspTelemetrySink,
    )
}

interface OverlayQuickAccessPort {
    fun hasOverlayPermission(): Boolean
    fun showOverlay(): Boolean
    fun hideOverlay()
}

interface SystemVolumePort {
    fun getStreamMaxVolume(): Int
    fun setStreamVolume(index: Int)
}

interface ExternalEffectSessionHandle : Closeable {
    fun setTargetGainMb(gainMb: Int)
    fun setEqBandLevelsDb(bandsDb: List<Float>)
}

interface AudioEffectPlatformFactory {
    fun createExternalSessionEffects(audioSessionId: Int, initialGainMb: Int): ExternalEffectSessionHandle
    fun createUplinkNoiseSuppressor(captureAudioSessionId: Int): Closeable?
}

private class AndroidSystemVolumePort(private val audioManager: AudioManager) : SystemVolumePort {
    override fun getStreamMaxVolume(): Int = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    override fun setStreamVolume(index: Int) {
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
    }
}

private class AndroidAudioEffectPlatformFactory : AudioEffectPlatformFactory {
    override fun createExternalSessionEffects(
        audioSessionId: Int,
        initialGainMb: Int,
    ): ExternalEffectSessionHandle {
        val enhancer = LoudnessEnhancer(audioSessionId).apply {
            setTargetGain(initialGainMb)
            enabled = initialGainMb > 0
        }
        val equalizer = try {
            Equalizer(0, audioSessionId).apply { enabled = true }
        } catch (ex: Exception) {
            runCatching { enhancer.release() }
            throw ex
        }
        return object : ExternalEffectSessionHandle {
            override fun setTargetGainMb(gainMb: Int) {
                enhancer.setTargetGain(gainMb)
                enhancer.enabled = gainMb > 0
            }

            override fun setEqBandLevelsDb(bandsDb: List<Float>) {
                val range = equalizer.bandLevelRange
                val count = minOf(equalizer.numberOfBands.toInt(), bandsDb.size)
                for (band in 0 until count) {
                    val mb = (bandsDb[band] * 100f).toInt().coerceIn(range[0].toInt(), range[1].toInt())
                    equalizer.setBandLevel(band.toShort(), mb.toShort())
                }
            }

            override fun close() {
                runCatching { enhancer.release() }
                runCatching { equalizer.release() }
            }
        }
    }

    override fun createUplinkNoiseSuppressor(captureAudioSessionId: Int): Closeable? {
        if (!NoiseSuppressor.isAvailable()) return null
        val ns = NoiseSuppressor.create(captureAudioSessionId) ?: return null
        ns.enabled = true
        return Closeable { runCatching { ns.release() } }
    }
}

/**
 * Clean-room central audio coordinator for HORUS Audio Suite.
 *
 * Real-time safety invariant:
 * [processInAppPcm] NEVER calls `_state.update(...)`, never acquires locks, and never allocates.
 * Telemetry is published through lock-free atomics and pulled into [state] off the audio thread
 * via [refreshTelemetrySnapshot].
 */
class HorusAudioManager(
    private val systemVolumePort: SystemVolumePort,
    private val nativeDsp: NativeDspBridge,
    private val effectFactory: AudioEffectPlatformFactory = AndroidAudioEffectPlatformFactory(),
    private val overlayPort: OverlayQuickAccessPort? = null,
) : Closeable {

    constructor(
        context: Context,
        nativeDsp: NativeDspBridge,
        overlayPort: OverlayQuickAccessPort? = null,
    ) : this(
        systemVolumePort = AndroidSystemVolumePort(
            context.getSystemService(Context.AUDIO_SERVICE) as AudioManager,
        ),
        nativeDsp = nativeDsp,
        effectFactory = AndroidAudioEffectPlatformFactory(),
        overlayPort = overlayPort,
    )

    companion object {
        const val MIN_BOOST_DB = 0.0f
        const val MAX_PATH_A_BOOST_DB = 120.0f
        const val MAX_PATH_B_LOUDNESS_MB = 12000 // +120.0 dB full multi-tier range (millibels)
        const val MANDATORY_LIMITER_CEILING_DBTP = -1.0f
    }

    private val released = AtomicBoolean(false)
    private var externalEffects: ExternalEffectSessionHandle? = null
    private var micNoiseSuppressor: Closeable? = null

    // Lock-free telemetry bridge written exclusively by the real-time audio thread.
    private val audioThreadSink = MutableDspTelemetrySink()
    private val lastRequestedGainDbBits = AtomicInteger((0.0f).toRawBits())
    private val lastActualAppliedGainDbBits = AtomicInteger((0.0f).toRawBits())
    private val lastPeakDbfsBits = AtomicInteger((-120.0f).toRawBits())
    private val lastMaxGrDbBits = AtomicInteger((0.0f).toRawBits())
    private val totalLimitedSamples = AtomicLong(0L)
    private val totalHardClippedSamples = AtomicLong(0L)
    private val totalSanitizedNonFiniteSamples = AtomicLong(0L)

    private val _state = MutableStateFlow(HorusAudioState())
    val state: StateFlow<HorusAudioState> = _state.asStateFlow()

    @Synchronized
    fun setBoostDb(requestedDb: Float) {
        if (released.get()) return
        val safeDb = requestedDb.takeIf { it.isFinite() }?.coerceIn(MIN_BOOST_DB, MAX_PATH_A_BOOST_DB) ?: 0.0f

        nativeDsp.configure(
            gainDb = safeDb,
            ceilingDbtp = MANDATORY_LIMITER_CEILING_DBTP,
            bypass = false,
        )

        var warning: String? = if (safeDb > 18.0f) {
            "High digital gain (+%.1f dB): Path A -1.0 dBTP limiter actively protecting output.".format(safeDb)
        } else {
            null
        }

        externalEffects?.let { handle ->
            val targetMb = (safeDb * 100f).toInt().coerceIn(0, MAX_PATH_B_LOUDNESS_MB)
            runCatching {
                handle.setTargetGainMb(targetMb)
            }.onFailure { err ->
                warning = "OEM rejected external LoudnessEnhancer update: ${err.message}"
                _state.update { it.copy(externalEffectStatus = EffectAttachStatus.UNSUPPORTED_BY_OEM) }
            }
        }

        _state.update { it.copy(boostDb = safeDb, lastWarning = warning) }
    }

    /**
     * Real-time Path A audio-thread entry point.
     * Guaranteed lock-free, zero-allocation, and never touches StateFlow (`_state.update`).
     */
    fun processInAppPcm(interleavedPcm: FloatArray, frameCount: Int) {
        if (released.get() || frameCount <= 0) return
        audioThreadSink.reset()
        nativeDsp.processInterleavedF32(interleavedPcm, frameCount, audioThreadSink)

        lastRequestedGainDbBits.lazySet(audioThreadSink.requestedGainDb.toRawBits())
        lastActualAppliedGainDbBits.lazySet(audioThreadSink.actualAppliedGainDb.toRawBits())
        lastPeakDbfsBits.lazySet(audioThreadSink.peakOutputDbfs.toRawBits())
        lastMaxGrDbBits.lazySet(audioThreadSink.maxGainReductionDb.toRawBits())
        totalLimitedSamples.addAndGet(audioThreadSink.limitedSamples)
        totalHardClippedSamples.addAndGet(audioThreadSink.hardClippedSamples)
        totalSanitizedNonFiniteSamples.addAndGet(audioThreadSink.sanitizedNonFiniteSamples)
    }

    /**
     * Lock-free telemetry snapshot reader safe to call from UI / diagnostics coroutines.
     */
    fun readLatestTelemetryLockFree(): DspTelemetryFrame = DspTelemetryFrame(
        requestedGainDb = Float.fromBits(lastRequestedGainDbBits.get()),
        actualAppliedGainDb = Float.fromBits(lastActualAppliedGainDbBits.get()),
        peakOutputDbfs = Float.fromBits(lastPeakDbfsBits.get()),
        maxGainReductionDb = Float.fromBits(lastMaxGrDbBits.get()),
        limitedSamples = totalLimitedSamples.get(),
        hardClippedSamples = totalHardClippedSamples.get(),
        sanitizedNonFiniteSamples = totalSanitizedNonFiniteSamples.get(),
    )

    /**
     * Pulls the latest lock-free DSP telemetry into [state] from a non-audio (UI/control) thread.
     */
    fun refreshTelemetrySnapshot(): DspTelemetryFrame {
        val snapshot = readLatestTelemetryLockFree()
        _state.update { it.copy(latestDspTelemetry = snapshot) }
        return snapshot
    }

    @Synchronized
    fun attachExternalAudioEffect(audioSessionId: Int): EffectAttachStatus {
        if (released.get()) return EffectAttachStatus.DETACHED
        releaseExternalEffects()

        return try {
            val initialMb = (_state.value.boostDb * 100f).toInt().coerceIn(0, MAX_PATH_B_LOUDNESS_MB)
            val handle = effectFactory.createExternalSessionEffects(audioSessionId, initialMb)
            externalEffects = handle

            val status = if (audioSessionId == 0) {
                EffectAttachStatus.ATTACHED_GLOBAL_MIX_BEST_EFFORT
            } else {
                EffectAttachStatus.ATTACHED_TARGET_SESSION
            }
            _state.update {
                it.copy(
                    activePath = AudioRoutingPath.PATH_B_EXTERNAL_AUDIO_EFFECT,
                    externalEffectStatus = status,
                    lastWarning = null,
                )
            }
            status
        } catch (ex: Exception) {
            releaseExternalEffects()
            _state.update {
                it.copy(
                    activePath = AudioRoutingPath.PATH_C_SYSTEM_STREAM_ONLY,
                    externalEffectStatus = EffectAttachStatus.UNSUPPORTED_BY_OEM,
                    lastWarning = "External AudioEffect unavailable on this OS/OEM (${ex.javaClass.simpleName}); Path A & Path C remain active.",
                )
            }
            EffectAttachStatus.UNSUPPORTED_BY_OEM
        }
    }

    @Synchronized
    fun setEqBandLevels(bandsDb: List<Float>) {
        if (released.get()) return
        val sanitized = bandsDb.map { v -> if (v.isFinite()) v.coerceIn(-12f, 12f) else 0f }
        externalEffects?.let { handle ->
            runCatching { handle.setEqBandLevelsDb(sanitized) }
        }
        _state.update { it.copy(eqBandsDb = sanitized) }
    }

    /**
     * Honest noise-control toggle:
     * Hardware in-ear ANC cannot be synthesized over Bluetooth A2DP/HFP from the phone mic.
     * Uplink capture suppression is explicitly surfaced as ENC.
     */
    @Synchronized
    fun setUplinkEncSuppression(captureAudioSessionId: Int, enabled: Boolean): NoiseControlCapability {
        if (released.get()) return NoiseControlCapability.HARDWARE_ANC_UNAVAILABLE_BT_LATENCY
        runCatching { micNoiseSuppressor?.close() }
        micNoiseSuppressor = null

        val capability = if (enabled) {
            runCatching {
                val created = effectFactory.createUplinkNoiseSuppressor(captureAudioSessionId)
                micNoiseSuppressor = created
                if (created != null) {
                    NoiseControlCapability.ENC_MIC_SUPPRESSION_ACTIVE
                } else {
                    NoiseControlCapability.HARDWARE_ANC_UNAVAILABLE_BT_LATENCY
                }
            }.getOrDefault(NoiseControlCapability.HARDWARE_ANC_UNAVAILABLE_BT_LATENCY)
        } else {
            NoiseControlCapability.HARDWARE_ANC_UNAVAILABLE_BT_LATENCY
        }

        _state.update { it.copy(noiseControl = capability) }
        return capability
    }

    fun setSystemMusicVolumeRatio(ratio: Float) {
        if (released.get()) return
        val clamped = ratio.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: return
        val maxVol = systemVolumePort.getStreamMaxVolume().coerceAtLeast(0)
        val targetIndex = (clamped * maxVol).toInt().coerceIn(0, maxVol)
        systemVolumePort.setStreamVolume(targetIndex)
    }

    @Synchronized
    fun setOverlayQuickAccessEnabled(enable: Boolean): Boolean {
        if (released.get()) return false
        val port = overlayPort ?: return false
        if (!enable) {
            port.hideOverlay()
            _state.update { it.copy(overlayQuickAccessEnabled = false) }
            return false
        }
        if (!port.hasOverlayPermission()) {
            _state.update {
                it.copy(
                    overlayQuickAccessEnabled = false,
                    lastWarning = "Overlay permission (SYSTEM_ALERT_WINDOW) not granted.",
                )
            }
            return false
        }
        val shown = port.showOverlay()
        _state.update { it.copy(overlayQuickAccessEnabled = shown) }
        return shown
    }

    private fun releaseExternalEffects() {
        runCatching { externalEffects?.close() }
        externalEffects = null
    }

    @Synchronized
    override fun close() {
        if (!released.compareAndSet(false, true)) return
        overlayPort?.hideOverlay()
        releaseExternalEffects()
        runCatching { micNoiseSuppressor?.close() }
        micNoiseSuppressor = null
        runCatching { nativeDsp.close() }
        _state.update {
            it.copy(
                externalEffectStatus = EffectAttachStatus.DETACHED,
                overlayQuickAccessEnabled = false,
            )
        }
    }
}
