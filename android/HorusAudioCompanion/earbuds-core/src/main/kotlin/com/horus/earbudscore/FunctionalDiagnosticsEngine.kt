package com.horus.earbudscore

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/**
 * R11 Wave 3 (WP06) — Safe Level 0 & Level 1 Functional Diagnostics Engine.
 *
 * - Level 0: Read-only software diagnostics snapshot aggregating connectivity, battery/freshness,
 *   RSSI/link hints, audio route/codec, mic/speaker availability, and exposed firmware metadata.
 * - Level 1: Safe low-level L/R channel test tone synthesizer (hard amplitude ceiling <= -12 dBFS,
 *   -18 dBFS default, smooth Hann fade-in/fade-out, bounded duration, instant cancel, zero heap
 *   allocation inside render loop) + structured functional checklist records.
 * - Wave 2 Integration: feeds Level 0/1 observations into [DiagnosticHypothesisEngine] strictly as
 *   [ObservationDomain.SOFTWARE_OBSERVABLE_SYMPTOM] or [ObservationDomain.DEVICE_REPORTED_DIAGNOSTIC]
 *   (NEVER [ObservationDomain.PHYSICALLY_VERIFIED_HARDWARE_FAULT]).
 */

data class Level0DiagnosticSnapshot(
    val capturedAtEpochMs: Long,
    val connectivityState: DeviceConnectionState,
    val earbudDetected: Boolean,
    val leftBatteryPercent: Int? = null,
    val rightBatteryPercent: Int? = null,
    val caseBatteryPercent: Int? = null,
    val batteryFreshness: BatteryFreshness = BatteryFreshness.UNAVAILABLE,
    val rssiDbm: Int? = null,
    val audioRouteLabel: String? = null,
    val activeCodecName: String? = null,
    val selectableCodecs: List<String> = emptyList(),
    val microphoneAvailable: Boolean = false,
    val speakerRouteAvailable: Boolean = false,
    val firmwareVersion: String? = null,
    val caseSnapshot: ChargingCaseTelemetrySnapshot? = null,
)

enum class AudioTestChannel {
    LEFT_ONLY,
    RIGHT_ONLY,
    STEREO_BOTH,
}

data class SafeTestToneConfig(
    val channel: AudioTestChannel = AudioTestChannel.LEFT_ONLY,
    val frequencyHz: Double = 440.0,
    val requestedAmplitudeDbfs: Double = DEFAULT_AMPLITUDE_DBFS,
    val durationMs: Int = DEFAULT_DURATION_MS,
    val sampleRateHz: Int = 48_000,
    val fadeMs: Int = DEFAULT_FADE_MS,
) {
    val effectiveAmplitudeDbfs: Double = requestedAmplitudeDbfs.coerceIn(MIN_AMPLITUDE_DBFS, MAX_SAFE_AMPLITUDE_DBFS)
    val effectiveLinearPeak: Float = 10.0.pow(effectiveAmplitudeDbfs / 20.0).toFloat()
    val effectiveFrequencyHz: Double = frequencyHz.coerceIn(MIN_FREQ_HZ, MAX_FREQ_HZ)
    val effectiveDurationMs: Int = durationMs.coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
    val effectiveSampleRateHz: Int = sampleRateHz.coerceIn(8_000, 96_000)
    val totalFrames: Int = ((effectiveSampleRateHz.toLong() * effectiveDurationMs.toLong()) / 1_000L).toInt().coerceAtLeast(1)
    val fadeFrames: Int = min(
        ((effectiveSampleRateHz.toLong() * fadeMs.coerceIn(5, 100).toLong()) / 1_000L).toInt().coerceAtLeast(1),
        totalFrames / 2,
    )

    companion object {
        const val DEFAULT_AMPLITUDE_DBFS: Double = -18.0
        const val MAX_SAFE_AMPLITUDE_DBFS: Double = -12.0
        const val MIN_AMPLITUDE_DBFS: Double = -60.0
        const val DEFAULT_DURATION_MS: Int = 1_500
        const val MIN_DURATION_MS: Int = 100
        const val MAX_DURATION_MS: Int = 5_000
        const val DEFAULT_FADE_MS: Int = 25
        const val MIN_FREQ_HZ: Double = 100.0
        const val MAX_FREQ_HZ: Double = 4_000.0
    }
}

/**
 * Zero-allocation, hard-capped low-level stereo test tone synthesizer.
 * Enforces <= -12 dBFS peak amplitude, click-free Hann fade-in/fade-out envelope,
 * bounded duration, strict L/R channel isolation, and instant cancellation.
 */
class SafeAudioTestToneSynthesizer(
    val config: SafeTestToneConfig,
) {
    private var renderedFrames: Int = 0
    @Volatile private var cancelled: Boolean = false

    fun cancel() {
        cancelled = true
    }

    fun isCancelled(): Boolean = cancelled

    fun isFinished(): Boolean = cancelled || renderedFrames >= config.totalFrames

    fun reset() {
        cancelled = false
        renderedFrames = 0
    }

    /**
     * Renders up to [framesToRender] interleaved stereo float frames directly into [outBuffer]
     * without heap allocations. Returns actual frames rendered (0 if cancelled or complete).
     */
    fun renderInterleavedStereoInto(outBuffer: FloatArray, framesToRender: Int): Int {
        val maxFrames = min(framesToRender, outBuffer.size / 2)
        if (maxFrames <= 0) return 0
        if (cancelled || renderedFrames >= config.totalFrames) {
            var i = 0
            val samples = maxFrames * 2
            while (i < samples) {
                outBuffer[i] = 0.0f
                i++
            }
            return 0
        }

        val remaining = config.totalFrames - renderedFrames
        val count = min(maxFrames, remaining)
        val total = config.totalFrames
        val fade = config.fadeFrames
        val peak = config.effectiveLinearPeak
        val omega = (2.0 * PI * config.effectiveFrequencyHz) / config.effectiveSampleRateHz.toDouble()
        val writeLeft = config.channel == AudioTestChannel.LEFT_ONLY || config.channel == AudioTestChannel.STEREO_BOTH
        val writeRight = config.channel == AudioTestChannel.RIGHT_ONLY || config.channel == AudioTestChannel.STEREO_BOTH

        var f = 0
        while (f < count) {
            if (cancelled) {
                var z = f * 2
                val end = maxFrames * 2
                while (z < end) {
                    outBuffer[z] = 0.0f
                    z++
                }
                return f
            }
            val frameIdx = renderedFrames + f
            val env = computeEnvelope(frameIdx, total, fade)
            val sample = (sin(omega * frameIdx.toDouble()) * peak * env).toFloat()
            val outIdx = f * 2
            outBuffer[outIdx] = if (writeLeft) sample else 0.0f
            outBuffer[outIdx + 1] = if (writeRight) sample else 0.0f
            f++
        }

        // Zero any trailing buffer tail beyond rendered frames
        var tail = count * 2
        val end = maxFrames * 2
        while (tail < end) {
            outBuffer[tail] = 0.0f
            tail++
        }

        renderedFrames += count
        return count
    }

    private fun computeEnvelope(frameIdx: Int, totalFrames: Int, fadeFrames: Int): Double {
        if (fadeFrames <= 1) return 1.0
        if (frameIdx < fadeFrames) {
            return 0.5 * (1.0 - cos(PI * frameIdx.toDouble() / (fadeFrames - 1).toDouble()))
        }
        val distFromEnd = (totalFrames - 1) - frameIdx
        if (distFromEnd < fadeFrames) {
            return 0.5 * (1.0 - cos(PI * distFromEnd.toDouble() / (fadeFrames - 1).toDouble()))
        }
        return 1.0
    }
}

enum class FunctionalTestKind {
    LR_AUDIO_BALANCE,
    MICROPHONE_METERING,
    TOUCH_BUTTON_RESPONSE,
    RECONNECT_STABILITY,
    CHARGING_TRANSITION_OBSERVER,
    EARBUD_CASE_SYNC,
}

enum class FunctionalTestOutcome {
    PASSED,
    FAILED,
    INCONCLUSIVE,
    NOT_TESTED,
}

/**
 * Privacy-safe read-only microphone metering contract:
 * never automatically records audio files to disk or uploads audio.
 */
data class MicrophoneMeteringContract(
    val permissionGranted: Boolean,
    val activeInputAvailable: Boolean,
    val rmsDbfs: Float? = null,
    val peakDbfs: Float? = null,
    val audioRecordedToDisk: Boolean = false,
    val audioUploaded: Boolean = false,
) {
    init {
        require(!audioRecordedToDisk) { "Level 1 microphone metering must never record audio files automatically" }
        require(!audioUploaded) { "Level 1 microphone metering must never upload audio" }
    }
}

data class FunctionalTestRecord(
    val kind: FunctionalTestKind,
    val outcome: FunctionalTestOutcome,
    val summary: String,
    val observedAtEpochMs: Long,
    val disconnectCount: Int = 0,
    val reconnectCount: Int = 0,
    val micMetering: MicrophoneMeteringContract? = null,
) {
    init {
        require(summary.isNotBlank()) { "Functional test summary must not be blank" }
        require(disconnectCount >= 0 && reconnectCount >= 0) { "Counts must be non-negative" }
    }
}

/**
 * Bridges Wave 3 Level 0 & Level 1 diagnostic outputs into Wave 2's [DiagnosticHypothesisEngine].
 * Invariant: NEVER emits [ObservationDomain.PHYSICALLY_VERIFIED_HARDWARE_FAULT].
 */
object Level01DiagnosticBridge {
    fun toDiagnosticObservations(
        level0: Level0DiagnosticSnapshot,
        level1Records: List<FunctionalTestRecord> = emptyList(),
    ): List<DiagnosticObservation> = buildList {
        add(
            DiagnosticObservation(
                domain = ObservationDomain.SOFTWARE_OBSERVABLE_SYMPTOM,
                sourceCheckId = "AUDIO_ROUTE",
                summary = level0.audioRouteLabel ?: "No active Bluetooth audio route observed",
                passed = level0.speakerRouteAvailable,
            ),
        )
        add(
            DiagnosticObservation(
                domain = ObservationDomain.SOFTWARE_OBSERVABLE_SYMPTOM,
                sourceCheckId = "BLUETOOTH_CODEC",
                summary = level0.activeCodecName ?: "Active Bluetooth codec not exposed by Android",
                passed = !level0.activeCodecName.isNullOrBlank(),
            ),
        )
        add(
            DiagnosticObservation(
                domain = ObservationDomain.SOFTWARE_OBSERVABLE_SYMPTOM,
                sourceCheckId = "MIC_EXCLUSIVITY",
                summary = if (level0.microphoneAvailable) "Microphone input available" else "Microphone input unavailable or permission missing",
                passed = level0.microphoneAvailable,
            ),
        )
        level0.caseSnapshot?.let { cs ->
            if (cs.leftPresence == EarbudSeatingPresence.IN_CASE && cs.leftCharging == EarbudChargingState.NOT_CHARGING) {
                add(
                    DiagnosticObservation(
                        domain = ObservationDomain.DEVICE_REPORTED_DIAGNOSTIC,
                        sourceCheckId = "LEFT_SEATED_NOT_CHARGING",
                        summary = "Left earbud seated in case but reported not charging",
                        passed = false,
                    ),
                )
            }
            if (cs.rightPresence == EarbudSeatingPresence.IN_CASE && cs.rightCharging == EarbudChargingState.NOT_CHARGING) {
                add(
                    DiagnosticObservation(
                        domain = ObservationDomain.DEVICE_REPORTED_DIAGNOSTIC,
                        sourceCheckId = "RIGHT_SEATED_NOT_CHARGING",
                        summary = "Right earbud seated in case but reported not charging",
                        passed = false,
                    ),
                )
            }
        }
        level1Records.forEach { rec ->
            if (rec.outcome == FunctionalTestOutcome.FAILED || rec.outcome == FunctionalTestOutcome.INCONCLUSIVE) {
                add(
                    DiagnosticObservation(
                        domain = ObservationDomain.SOFTWARE_OBSERVABLE_SYMPTOM,
                        sourceCheckId = rec.kind.name,
                        summary = rec.summary,
                        passed = false,
                    ),
                )
            }
        }
    }

    fun evaluateHypotheses(
        level0: Level0DiagnosticSnapshot,
        level1Records: List<FunctionalTestRecord> = emptyList(),
        engine: DiagnosticHypothesisEngine = DiagnosticHypothesisEngine(),
    ): List<FaultHypothesis> = engine.evaluateObservations(toDiagnosticObservations(level0, level1Records))
}
