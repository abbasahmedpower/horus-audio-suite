package com.horus.audiocompanion.audio.boost

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.projection.MediaProjection
import android.os.Build
import com.horus.audiocompanion.audio.SoftwarePcmProcessor
import com.horus.audiocompanion.engine.HorusLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max

/**
 * Explicit real-world platform limitations of Android AudioPlaybackCapture + re-render.
 * Surfaced directly in UI and logs so users are NEVER misled about experimental capture.
 */
data class PlaybackCaptureLimits(
    val experimentalOnlyNotDefault: Boolean = true,
    val drmAndOptOutAppsBlocked: String =
        "Apps setting android:allowAudioPlaybackCapture=\"false\", ALLOW_CAPTURE_BY_NONE, or Widevine/DRM streams return silence.",
    val extraLatencyMsRange: String = "40–100 ms extra capture + DSP + AudioTrack re-render latency.",
    val doubleAudioRisk: String =
        "Android keeps the source app's original audio stream audible during capture, creating double-audio/echo unless source output is muted or isolated.",
    val requiresMediaProjectionConsent: Boolean = true,
)

enum class PlaybackCaptureStatus {
    DISABLED_OPT_IN,
    UNSUPPORTED_API,
    AWAITING_USER_CONSENT,
    CAPTURING_EXPERIMENTAL,
    SILENCE_OR_DRM_BLOCKED,
    STOPPED_ROUTE_SAFETY,
    ERROR,
}

data class PlaybackCaptureUiState(
    val optedIn: Boolean = false,
    val status: PlaybackCaptureStatus = PlaybackCaptureStatus.DISABLED_OPT_IN,
    val appliedGainDb: Float = 0.0f,
    val limiterGainReductionDb: Float = 0.0f,
    val detail: String = "Experimental AudioPlaybackCapture is OFF by default. DRM/opt-out apps are blocked by Android, adds 40–100 ms latency, and risks double audio.",
    val limits: PlaybackCaptureLimits = PlaybackCaptureLimits(),
)

/**
 * Pure JVM-testable guard for the experimental AudioPlaybackCapture tier.
 */
object PlaybackCaptureGuard {
    const val MIN_SUPPORTED_API = 29
    const val SILENCE_THRESHOLD_DBFS = -85.0f
    const val DRM_SILENCE_WINDOW_MS = 1_500L

    fun evaluateStartEligibility(
        apiLevel: Int,
        userOptedIn: Boolean,
        hasMediaProjectionConsent: Boolean,
        hasRecordAudioPermission: Boolean,
    ): Pair<Boolean, PlaybackCaptureStatus> {
        if (apiLevel < MIN_SUPPORTED_API) {
            return false to PlaybackCaptureStatus.UNSUPPORTED_API
        }
        if (!userOptedIn) {
            return false to PlaybackCaptureStatus.DISABLED_OPT_IN
        }
        if (!hasMediaProjectionConsent || !hasRecordAudioPermission) {
            return false to PlaybackCaptureStatus.AWAITING_USER_CONSENT
        }
        return true to PlaybackCaptureStatus.CAPTURING_EXPERIMENTAL
    }

    fun isLikelyDrmOrOptOutSilence(
        inputRmsDbfs: Float,
        consecutiveSilentMs: Long,
    ): Boolean = inputRmsDbfs <= SILENCE_THRESHOLD_DBFS && consecutiveSilentMs >= DRM_SILENCE_WINDOW_MS
}

/**
 * Opt-in experimental AudioPlaybackCapture + SoftwarePcmProcessor (-1.0 dBTP TruePeakLimiter)
 * + AudioTrack re-render tier (API 29+).
 *
 * Never enabled by default; stops immediately on route change or headset disconnect.
 */
class HorusPlaybackCaptureController {
    private val _state = MutableStateFlow(PlaybackCaptureUiState())
    val state: StateFlow<PlaybackCaptureUiState> = _state.asStateFlow()

    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null
    @Volatile private var requestedGainDb: Float = 0.0f
    @Volatile private var policyTier: BoostPolicyTier = BoostPolicyTier.DEFAULT_SAFE

    fun setOptIn(enabled: Boolean) {
        if (!enabled) {
            stop("Experimental AudioPlaybackCapture disabled by user.")
            _state.value = _state.value.copy(optedIn = false, status = PlaybackCaptureStatus.DISABLED_OPT_IN)
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            _state.value = _state.value.copy(
                optedIn = false,
                status = PlaybackCaptureStatus.UNSUPPORTED_API,
                detail = "AudioPlaybackCapture requires Android 10 (API 29)+.",
            )
            return
        }
        _state.value = _state.value.copy(
            optedIn = true,
            status = PlaybackCaptureStatus.AWAITING_USER_CONSENT,
            detail = "Opted in (EXPERIMENTAL). Grant MediaProjection & RECORD_AUDIO to start capture. Warning: DRM apps return silence, +40–100 ms latency, double-audio echo risk.",
        )
    }

    fun updateGain(gainDb: Float, tier: BoostPolicyTier) {
        policyTier = tier
        requestedGainDb = HorusBoostPolicy.clampGainDbFor(
            requestedDb = gainDb,
            tier = tier,
            backend = AudioEffectBackend.EXPERIMENTAL_PLAYBACK_CAPTURE,
        ).db
    }

    @SuppressLint("MissingPermission")
    fun startWithProjection(
        mediaProjection: MediaProjection,
        hasRecordAudioPermission: Boolean,
    ): Boolean {
        val (ok, status) = PlaybackCaptureGuard.evaluateStartEligibility(
            apiLevel = Build.VERSION.SDK_INT,
            userOptedIn = _state.value.optedIn,
            hasMediaProjectionConsent = true,
            hasRecordAudioPermission = hasRecordAudioPermission,
        )
        if (!ok) {
            _state.value = _state.value.copy(status = status)
            return false
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        stop("Restarting capture session")

        val sr = 48000
        val minRecBuf = AudioRecord.getMinBufferSize(
            sr,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_FLOAT,
        )
        val minPlayBuf = AudioTrack.getMinBufferSize(
            sr,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_FLOAT,
        )
        if (minRecBuf <= 0 || minPlayBuf <= 0) {
            _state.value = _state.value.copy(
                status = PlaybackCaptureStatus.ERROR,
                detail = "AudioRecord/AudioTrack rejected PCM_FLOAT 48 kHz buffer size.",
            )
            return false
        }

        val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .build()

        val formatIn = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(sr)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val formatOut = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setSampleRate(sr)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()

        val record = runCatching {
            AudioRecord.Builder()
                .setAudioFormat(formatIn)
                .setBufferSizeInBytes(max(minRecBuf * 2, 4096))
                .setAudioPlaybackCaptureConfig(captureConfig)
                .build()
        }.getOrElse { exc ->
            _state.value = _state.value.copy(
                status = PlaybackCaptureStatus.ERROR,
                detail = "AudioPlaybackCapture init failed: ${exc.javaClass.simpleName}: ${exc.message}",
            )
            return false
        }

        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(formatOut)
                .setBufferSizeInBytes(max(minPlayBuf * 2, 4096))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrElse { exc ->
            runCatching { record.release() }
            _state.value = _state.value.copy(
                status = PlaybackCaptureStatus.ERROR,
                detail = "Re-render AudioTrack init failed: ${exc.javaClass.simpleName}: ${exc.message}",
            )
            return false
        }

        running.set(true)
        _state.value = _state.value.copy(
            status = PlaybackCaptureStatus.CAPTURING_EXPERIMENTAL,
            detail = "EXPERIMENTAL capture active with -1.0 dBTP limiter (40–100 ms latency; double-audio risk; DRM apps silent).",
        )

        workerThread = Thread({
            val dsp = SoftwarePcmProcessor(sampleRate = sr, limiterCeilingDb = HorusBoostPolicy.LIMITER_CEILING_DBTP)
            val flatBands = FloatArray(10) { 0.0f }
            val buf = FloatArray(1024) // 512 stereo frames (~10.7 ms)
            var silentMs = 0L
            try {
                record.startRecording()
                track.play()
                while (running.get()) {
                    val read = record.read(buf, 0, buf.size, AudioRecord.READ_BLOCKING)
                    if (read <= 0) continue
                    val gainDb = requestedGainDb
                    dsp.updateFilters(bandsDb = flatBands, preampDb = 0.0f, digitalGainDb = gainDb)
                    val slice = if (read == buf.size) buf else buf.copyOf(read)
                    val snap = dsp.processStereoInterleaved(
                        buffer = slice,
                        bypass = false,
                        eqBypass = true,
                        safetyLimiterEnabled = true,
                    )
                    val blockMs = ((read / 2) * 1000L) / sr
                    silentMs = if (snap.inputRmsDbfs <= PlaybackCaptureGuard.SILENCE_THRESHOLD_DBFS) {
                        silentMs + blockMs
                    } else {
                        0L
                    }
                    if (PlaybackCaptureGuard.isLikelyDrmOrOptOutSilence(snap.inputRmsDbfs, silentMs)) {
                        if (_state.value.status != PlaybackCaptureStatus.SILENCE_OR_DRM_BLOCKED) {
                            _state.value = _state.value.copy(
                                status = PlaybackCaptureStatus.SILENCE_OR_DRM_BLOCKED,
                                appliedGainDb = 0.0f,
                                limiterGainReductionDb = 0.0f,
                                detail = "Capture receiving silence — active app likely blocks AudioPlaybackCapture (DRM / ALLOW_CAPTURE_BY_NONE).",
                            )
                        }
                    } else {
                        track.write(slice, 0, slice.size, AudioTrack.WRITE_BLOCKING)
                        if (_state.value.status != PlaybackCaptureStatus.CAPTURING_EXPERIMENTAL) {
                            _state.value = _state.value.copy(
                                status = PlaybackCaptureStatus.CAPTURING_EXPERIMENTAL,
                                appliedGainDb = gainDb,
                                limiterGainReductionDb = snap.gainReductionDb,
                                detail = "EXPERIMENTAL capture active (+${"%.1f".format(gainDb)} dB, -1.0 dBTP limiter; double-audio echo risk).",
                            )
                        }
                    }
                }
            } catch (t: Throwable) {
                HorusLog.log("HorusPlaybackCapture", "Capture loop error: ${t.javaClass.simpleName}: ${t.message}")
                _state.value = _state.value.copy(
                    status = PlaybackCaptureStatus.ERROR,
                    detail = "Capture stopped: ${t.javaClass.simpleName}: ${t.message}",
                )
            } finally {
                running.set(false)
                runCatching { record.stop(); record.release() }
                runCatching { track.stop(); track.release() }
            }
        }, "HorusExperimentalCapture").apply {
            isDaemon = true
            start()
        }
        return true
    }

    fun stopOnRouteSafety(reason: String) {
        stop(reason)
        _state.value = _state.value.copy(
            status = PlaybackCaptureStatus.STOPPED_ROUTE_SAFETY,
            appliedGainDb = 0.0f,
            limiterGainReductionDb = 0.0f,
            detail = reason,
        )
    }

    fun stop(reason: String = "Stopped") {
        running.set(false)
        runCatching { workerThread?.join(300) }
        workerThread = null
        if (_state.value.status == PlaybackCaptureStatus.CAPTURING_EXPERIMENTAL ||
            _state.value.status == PlaybackCaptureStatus.SILENCE_OR_DRM_BLOCKED
        ) {
            _state.value = _state.value.copy(
                status = if (_state.value.optedIn) PlaybackCaptureStatus.AWAITING_USER_CONSENT else PlaybackCaptureStatus.DISABLED_OPT_IN,
                appliedGainDb = 0.0f,
                limiterGainReductionDb = 0.0f,
                detail = reason,
            )
        }
    }
}
