package com.horus.audiocompanion.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class NoiseCompensationBypassReason {
    NONE,
    USER_DISABLED,
    PERMISSION_MISSING,
    MIC_LOST,
    ROUTE_CHANGED,
    NON_FINITE_SIGNAL,
}

data class NoiseCompensationUiState(
    val isEnabled: Boolean = false,
    val isMicActive: Boolean = false,
    val hasMicPermission: Boolean = false,
    val ambientAWeightedDbfs: Float = -80.0f,
    val smoothedLiftDb: Float = 0.0f,
    val speechBandBoostDb: Float = 0.0f,
    val safetyCeilingDbtp: Float = -1.0f,
    val bypassReason: NoiseCompensationBypassReason = NoiseCompensationBypassReason.USER_DISABLED,
    val privacyNotice: String = "No recording, no disk write, no upload. Mic level only.",
)

/**
 * Pure JVM-testable 2nd-order speech-band + A-weighting DSP processor for WP6.1 Noise Compensation:
 * - Estimates A-weighted ambient level (via 300 Hz HPF + 5 kHz LPF approximation + RMS dBFS)
 * - Smooths target gain with configurable attack/release envelope
 * - Applies bounded speech-band emphasis (1–4 kHz) + bounded overall lift (hard ceiling +6.0 dB)
 * - Enforces -1.0 dBTP limiter ceiling (via [HorusTruePeakDsp.LIMITER_CEILING_LINEAR])
 * - Instant bypass to 0.0 dB on mic loss or route change
 */
class NoiseCompensationProcessor(
    sampleRateHz: Int = 48_000,
    private val maxLiftDb: Float = MAX_LIFT_DB,
    private val attackMs: Float = 150.0f,
    private val releaseMs: Float = 800.0f,
) {
    companion object {
        const val MAX_LIFT_DB = 6.0f
        const val MIN_AMBIENT_DBFS = -55.0f
        const val MAX_AMBIENT_DBFS = -20.0f
        const val LIMITER_CEILING_LINEAR = 0.891_250_94f // -1.0 dBTP
    }

    private val sr = sampleRateHz.coerceAtLeast(8_000).toDouble()

    // Simple 1-pole HPF (~300 Hz) + LPF (~5000 Hz) for A-weighting speech-band sensitivity
    private val hpAlpha: Float
    private val lpAlpha: Float
    private var hpPrevIn = 0f
    private var hpPrevOut = 0f
    private var lpPrevOut = 0f

    // 2nd-order peaking EQ at 2200 Hz (Q = 1.0) for speech-band emphasis on playback PCM
    private var eqX1 = 0f
    private var eqX2 = 0f
    private var eqY1 = 0f
    private var eqY2 = 0f

    var smoothedLiftDb: Float = 0.0f
        private set
    var lastAmbientDbfs: Float = -80.0f
        private set
    var activeBypassReason: NoiseCompensationBypassReason = NoiseCompensationBypassReason.NONE
        private set

    init {
        val dt = 1.0 / sr
        val rcHp = 1.0 / (2.0 * PI * 300.0)
        hpAlpha = (rcHp / (rcHp + dt)).toFloat()
        val rcLp = 1.0 / (2.0 * PI * 5_000.0)
        lpAlpha = (dt / (rcLp + dt)).toFloat()
    }

    fun observeAmbientBlock(samples: FloatArray, count: Int = samples.size): Float {
        val n = count.coerceIn(0, samples.size)
        if (n == 0) return smoothedLiftDb
        var sumSq = 0.0
        for (i in 0 until n) {
            val raw = samples[i]
            if (!raw.isFinite()) {
                instantBypass(NoiseCompensationBypassReason.NON_FINITE_SIGNAL)
                return 0.0f
            }
            val hp = hpAlpha * (hpPrevOut + raw - hpPrevIn)
            hpPrevIn = raw
            hpPrevOut = hp
            val weighted = lpPrevOut + lpAlpha * (hp - lpPrevOut)
            lpPrevOut = weighted
            sumSq += weighted.toDouble() * weighted.toDouble()
        }
        val rms = sqrt(sumSq / n.toDouble()).coerceAtLeast(1e-6)
        val dbfs = (20.0 * log10(rms)).toFloat().coerceIn(-90.0f, 0.0f)
        lastAmbientDbfs = dbfs

        val targetLift = mapAmbientToLiftDb(dbfs, maxLiftDb.coerceIn(0.0f, MAX_LIFT_DB))
        val blockDurationMs = (n.toFloat() * 1000.0f) / sr.toFloat()
        val tauMs = if (targetLift > smoothedLiftDb) attackMs else releaseMs
        val alpha = 1.0f - kotlin.math.exp(-blockDurationMs / tauMs.coerceAtLeast(1.0f))
        smoothedLiftDb = (smoothedLiftDb + alpha * (targetLift - smoothedLiftDb)).coerceIn(0.0f, maxLiftDb)
        activeBypassReason = NoiseCompensationBypassReason.NONE
        return smoothedLiftDb
    }

    fun mapAmbientToLiftDb(ambientDbfs: Float, ceilingDb: Float = MAX_LIFT_DB): Float {
        if (!ambientDbfs.isFinite()) return 0.0f
        val norm = ((ambientDbfs - MIN_AMBIENT_DBFS) / (MAX_AMBIENT_DBFS - MIN_AMBIENT_DBFS)).coerceIn(0.0f, 1.0f)
        return (norm * ceilingDb.coerceIn(0.0f, MAX_LIFT_DB)).coerceIn(0.0f, MAX_LIFT_DB)
    }

    /**
     * Applies bounded speech-band emphasis (2.2 kHz peaking EQ) + overall lift through
     * a mandatory -1.0 dBTP hard ceiling (no playback volume escalation beyond ceiling).
     */
    fun processPlaybackInPlace(pcm: FloatArray, count: Int = pcm.size): Int {
        val n = count.coerceIn(0, pcm.size)
        if (n == 0 || smoothedLiftDb <= 0.01f || activeBypassReason != NoiseCompensationBypassReason.NONE) {
            return 0
        }
        val overallGain = 10.0.pow((smoothedLiftDb * 0.5) / 20.0).toFloat()
        val speechBoostDb = (smoothedLiftDb * 0.65f).coerceIn(0.0f, 4.0f)
        val a = 10.0.pow(speechBoostDb / 40.0)
        val w0 = 2.0 * PI * 2200.0 / sr
        val alpha = sin(w0) / (2.0 * 1.0)
        val b0 = (1.0 + alpha * a).toFloat()
        val b1 = (-2.0 * cos(w0)).toFloat()
        val b2 = (1.0 - alpha * a).toFloat()
        val a0 = (1.0 + alpha / a).toFloat()
        val a1 = (-2.0 * cos(w0)).toFloat()
        val a2 = (1.0 - alpha / a).toFloat()

        var limitedCount = 0
        for (i in 0 until n) {
            val x = if (pcm[i].isFinite()) pcm[i] else 0.0f
            val y = ((b0 * x + b1 * eqX1 + b2 * eqX2 - a1 * eqY1 - a2 * eqY2) / a0)
            eqX2 = eqX1
            eqX1 = x
            eqY2 = eqY1
            eqY1 = y

            var out = y * overallGain
            if (out > LIMITER_CEILING_LINEAR) {
                out = LIMITER_CEILING_LINEAR
                limitedCount++
            } else if (out < -LIMITER_CEILING_LINEAR) {
                out = -LIMITER_CEILING_LINEAR
                limitedCount++
            }
            pcm[i] = out
        }
        return limitedCount
    }

    fun instantBypass(reason: NoiseCompensationBypassReason) {
        smoothedLiftDb = 0.0f
        activeBypassReason = reason
        eqX1 = 0f
        eqX2 = 0f
        eqY1 = 0f
        eqY2 = 0f
    }
}

/**
 * Privacy-preserving host Noise Compensation controller:
 * - Zero recording to disk, zero network upload
 * - Explicit `isMicActive` indicator
 * - Instant off on mic loss, permission revocation, or audio route change
 */
class HorusNoiseCompensationEngine(private val context: Context) {
    private val _state = MutableStateFlow(
        NoiseCompensationUiState(hasMicPermission = hasMicPermission()),
    )
    val state: StateFlow<NoiseCompensationUiState> = _state.asStateFlow()

    val processor = NoiseCompensationProcessor()
    private val running = AtomicBoolean(false)
    @Volatile private var worker: Thread? = null
    @Volatile private var activeRecord: AudioRecord? = null

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun onRouteChanged() {
        if (running.get()) {
            stop(NoiseCompensationBypassReason.ROUTE_CHANGED)
        } else {
            processor.instantBypass(NoiseCompensationBypassReason.ROUTE_CHANGED)
        }
    }

    fun onMicLost() {
        stop(NoiseCompensationBypassReason.MIC_LOST)
    }

    fun start(userConsented: Boolean) {
        if (!userConsented || running.get()) return
        if (!hasMicPermission()) {
            _state.value = _state.value.copy(
                hasMicPermission = false,
                isEnabled = false,
                isMicActive = false,
                bypassReason = NoiseCompensationBypassReason.PERMISSION_MISSING,
            )
            return
        }
        val sr = 48_000
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        if (minBuf <= 0) {
            stop(NoiseCompensationBypassReason.MIC_LOST)
            return
        }
        val rec = runCatching {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(max(minBuf, 2048 * 4))
                .build()
        }.getOrNull()
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec?.release() }
            stop(NoiseCompensationBypassReason.MIC_LOST)
            return
        }

        activeRecord = rec
        running.set(true)
        _state.value = _state.value.copy(
            isEnabled = true,
            isMicActive = true,
            hasMicPermission = true,
            bypassReason = NoiseCompensationBypassReason.NONE,
        )
        worker = thread(name = "HorusNoiseCompMic", isDaemon = true) {
            val buf = FloatArray(1024)
            runCatching { rec.startRecording() }.onFailure {
                stop(NoiseCompensationBypassReason.MIC_LOST)
                return@thread
            }
            while (running.get()) {
                val read = rec.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                if (read <= 0) {
                    stop(NoiseCompensationBypassReason.MIC_LOST)
                    break
                }
                val lift = processor.observeAmbientBlock(buf, read)
                _state.value = _state.value.copy(
                    ambientAWeightedDbfs = processor.lastAmbientDbfs,
                    smoothedLiftDb = lift,
                    speechBandBoostDb = (lift * 0.65f).coerceIn(0.0f, 4.0f),
                )
            }
        }
    }

    fun stop(reason: NoiseCompensationBypassReason = NoiseCompensationBypassReason.USER_DISABLED) {
        running.set(false)
        processor.instantBypass(reason)
        val rec = activeRecord
        activeRecord = null
        runCatching { rec?.stop() }
        runCatching { rec?.release() }
        worker = null
        _state.value = _state.value.copy(
            isEnabled = false,
            isMicActive = false,
            smoothedLiftDb = 0.0f,
            speechBandBoostDb = 0.0f,
            bypassReason = reason,
        )
    }
}
