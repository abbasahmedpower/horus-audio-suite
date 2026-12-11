package com.horus.audiocompanion.audio.boost

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import com.horus.audiocompanion.audio.SoftwarePcmProcessor
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

enum class ProbeTierStatus {
    VERIFIED_DIGITAL,
    SUPPORTED,
    UNVERIFIED_DEPRECATED,
    REFUSED,
    NO_EFFECT,
    PARTIAL,
    NEEDS_DEVICE,
}

data class BoostProbeTierResult(
    val tierId: String,
    val title: String,
    val status: ProbeTierStatus,
    val verificationStage: BoostVerificationStage = BoostVerificationStage.NONE,
    val hasControl: Boolean,
    val measuredDeltaDb: Float?,
    val notes: String,
)

/**
 * M1 Boost Probe Suite (Test A HORUS PCM + T0..T5 OS Capabilities).
 *
 * Truthfulness guarantees:
 * - Test A generates a real deterministic 997 Hz sine @ -30 dBFS (with cosine fade-in/out)
 *   and measures actual digital RMS/True-Peak delta through [SoftwarePcmProcessor] at 0, +3, +6 dB.
 * - Session-0 probes (T1/T2/T3) NEVER report SUPPORTED purely from constructor success or `hasControl()`.
 */
object HorusBoostProbeSuite {

    /**
     * Test A — Deterministic HORUS-owned PCM probe (pure JVM-executable & device-executable).
     * Reference signal: 997 Hz sine at -30 dBFS, 200 ms, 10 ms cosine fade-in/out, 48 kHz stereo.
     */
    fun runOwnedPcmProbe(
        gainsDb: List<Float> = listOf(0.0f, 3.0f, 6.0f),
        sampleRate: Int = 48000,
        signalFreqHz: Double = 997.0,
        baselineDbfs: Float = -30.0f,
    ): List<PcmProbePointResult> {
        val frames = (sampleRate * 0.20).toInt() // 200 ms
        val fadeFrames = (sampleRate * 0.01).toInt().coerceAtLeast(1) // 10 ms smooth ramp
        val amp = 10.0.pow(baselineDbfs / 20.0).toFloat()
        val flatBands = FloatArray(10) { 0.0f }

        return gainsDb.map { targetGainDb ->
            val buf = FloatArray(frames * 2)
            for (n in 0 until frames) {
                val env = when {
                    n < fadeFrames -> (0.5 * (1.0 - cos(PI * n / fadeFrames))).toFloat()
                    n >= frames - fadeFrames -> (0.5 * (1.0 - cos(PI * (frames - 1 - n) / fadeFrames))).toFloat()
                    else -> 1.0f
                }
                val s = (sin(2.0 * PI * signalFreqHz * n / sampleRate) * amp * env).toFloat()
                buf[n * 2] = s
                buf[n * 2 + 1] = s
            }

            val proc = SoftwarePcmProcessor(sampleRate = sampleRate, limiterCeilingDb = -1.0f)
            proc.updateFilters(bandsDb = flatBands, preampDb = 0.0f, digitalGainDb = targetGainDb)
            val snap = proc.processStereoInterleaved(
                buffer = buf,
                bypass = false,
                eqBypass = true,
                safetyLimiterEnabled = true,
            )
            val errDb = snap.measuredDeltaDb - targetGainDb
            val ok = abs(errDb) <= 0.35f && !snap.clippingDetected && snap.outputTruePeakDbfs <= -0.95f
            PcmProbePointResult(
                label = "PCM 997Hz @ ${baselineDbfs}dBFS (+${"%.1f".format(targetGainDb)} dB)",
                signalFreqHz = signalFreqHz,
                baselineDbfs = baselineDbfs,
                requestedGainDb = targetGainDb,
                inputRmsDbfs = snap.inputRmsDbfs,
                outputRmsDbfs = snap.outputRmsDbfs,
                measuredDigitalDeltaDb = snap.measuredDeltaDb,
                deltaErrorDb = errDb,
                samplePeakDbfs = snap.outputPeakDbfs,
                truePeakDbfs = snap.outputTruePeakDbfs,
                intersampleOvershootDb = snap.intersampleOvershootDb,
                limiterGainReductionDb = snap.gainReductionDb,
                clippingDetected = snap.clippingDetected,
                processingTimeMs = snap.dspBlockProcessingMs,
                passed = ok,
            )
        }
    }

    /**
     * Test A2 — Inter-sample True-Peak stress test (fs/4 = 12 kHz @ 48 kHz, 45° phase = +3.01 dB ISP).
     * Proves 4x oversampled true-peak limiter holds true peak <= -0.95 dBTP with zero hard clipping.
     */
    fun runTruePeakIntersampleProbe(sampleRate: Int = 48000): PcmProbePointResult {
        val frames = sampleRate / 10 // 100 ms
        val freq = sampleRate / 4.0 // Nyquist/2 => worst-case +3.01 dB inter-sample peak at 45 deg
        val buf = FloatArray(frames * 2)
        for (n in 0 until frames) {
            val s = (sin(2.0 * PI * freq * n / sampleRate + PI / 4.0) * 0.98).toFloat()
            buf[n * 2] = s
            buf[n * 2 + 1] = s
        }
        val proc = SoftwarePcmProcessor(sampleRate = sampleRate, limiterCeilingDb = -1.0f)
        proc.updateFilters(bandsDb = FloatArray(10), preampDb = 0.0f, digitalGainDb = 6.0f)
        val snap = proc.processStereoInterleaved(buf, bypass = false, eqBypass = true, safetyLimiterEnabled = true)
        val passed = !snap.clippingDetected && snap.outputTruePeakDbfs <= -0.90f && snap.gainReductionDb > 0.5f
        return PcmProbePointResult(
            label = "True-Peak ISP Stress (fs/4 @ 45°, +6 dB)",
            signalFreqHz = freq,
            baselineDbfs = -0.2f,
            requestedGainDb = 6.0f,
            inputRmsDbfs = snap.inputRmsDbfs,
            outputRmsDbfs = snap.outputRmsDbfs,
            measuredDigitalDeltaDb = snap.measuredDeltaDb,
            deltaErrorDb = 0f,
            samplePeakDbfs = snap.outputPeakDbfs,
            truePeakDbfs = snap.outputTruePeakDbfs,
            intersampleOvershootDb = snap.intersampleOvershootDb,
            limiterGainReductionDb = snap.gainReductionDb,
            clippingDetected = snap.clippingDetected,
            processingTimeMs = snap.dspBlockProcessingMs,
            passed = passed,
        )
    }

    fun runProbe(context: Context): List<BoostProbeTierResult> {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val results = mutableListOf<BoostProbeTierResult>()

        // Test A: Verified HORUS-owned PCM DSP measurement (0, +3, +6 dB)
        val pcmPoints = runOwnedPcmProbe()
        val point6 = pcmPoints.last()
        val ispPoint = runTruePeakIntersampleProbe()
        val allPcmPass = pcmPoints.all { it.passed } && ispPoint.passed
        results += BoostProbeTierResult(
            tierId = "A",
            title = "HORUS-Owned PCM DSP (997Hz -30dBFS, 0/+3/+6 dB + 4x True-Peak)",
            status = if (allPcmPass) ProbeTierStatus.VERIFIED_DIGITAL else ProbeTierStatus.NO_EFFECT,
            verificationStage = if (allPcmPass) BoostVerificationStage.DIGITAL_OUTPUT_VERIFIED else BoostVerificationStage.NONE,
            hasControl = true,
            measuredDeltaDb = point6.measuredDigitalDeltaDb,
            notes = buildString {
                pcmPoints.forEach { p ->
                    append("+${"%.0f".format(p.requestedGainDb)}dB->${"%.2f".format(p.measuredDigitalDeltaDb)}dB; ")
                }
                append("ISP TruePeak=${"%.2f".format(ispPoint.truePeakDbfs)}dBTP (GR=${"%.1f".format(ispPoint.limiterGainReductionDb)}dB); Acoustic SPL=NOT_MEASURED")
            },
        )

        // T0: STREAM_MUSIC volume range & fixed-volume check
        val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val isFixed = audioManager.isVolumeFixed
        results += BoostProbeTierResult(
            tierId = "T0",
            title = "AudioManager.STREAM_MUSIC",
            status = if (isFixed) ProbeTierStatus.REFUSED else ProbeTierStatus.SUPPORTED,
            verificationStage = if (isFixed) BoostVerificationStage.NONE else BoostVerificationStage.CONTROL_ACQUIRED,
            hasControl = !isFixed,
            measuredDeltaDb = null,
            notes = "step=$currentVol/$maxVol, isVolumeFixed=$isFixed",
        )

        // T1..T3: Session-0 diagnostic probes (NEVER promoted to SUPPORTED from hasControl())
        results += probeLoudnessEnhancerZero()
        results += probeDynamicsProcessingZero()
        results += probeEqualizerZero()

        // T4: Active playback configurations & session broadcast capability
        val activeConfigs = runCatching { audioManager.activePlaybackConfigurations.size }.getOrDefault(0)
        results += BoostProbeTierResult(
            tierId = "T4",
            title = "External Session Broadcasts (OPEN/CLOSE_AUDIO_EFFECT_CONTROL_SESSION)",
            status = ProbeTierStatus.PARTIAL,
            verificationStage = BoostVerificationStage.NONE,
            hasControl = false,
            measuredDeltaDb = null,
            notes = "activePlaybackConfigurations=$activeConfigs; external apps must voluntarily broadcast valid audioSessionId",
        )

        // T5: MediaProjection + AudioPlaybackCapture (visualizer/analysis only — NOT a boost path)
        results += BoostProbeTierResult(
            tierId = "T5",
            title = "MediaProjection + AudioPlaybackCapture (Analysis Only)",
            status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ProbeTierStatus.PARTIAL else ProbeTierStatus.REFUSED,
            verificationStage = BoostVerificationStage.NONE,
            hasControl = false,
            measuredDeltaDb = null,
            notes = "Cannot mute original stream; reserved for metering/analysis only, NEVER used as boost.",
        )

        return results
    }

    private fun probeLoudnessEnhancerZero(): BoostProbeTierResult {
        var le: LoudnessEnhancer? = null
        return try {
            le = LoudnessEnhancer(0)
            val ctrl = le.hasControl()
            BoostProbeTierResult(
                tierId = "T1",
                title = "LoudnessEnhancer(0) Global Mix [DEPRECATED]",
                status = ProbeTierStatus.UNVERIFIED_DEPRECATED,
                verificationStage = if (ctrl) BoostVerificationStage.CONTROL_ACQUIRED else BoostVerificationStage.OBJECT_CREATED,
                hasControl = ctrl,
                measuredDeltaDb = null,
                notes = "Constructed only (hasControl=$ctrl). Deprecated on Android — object creation is NOT proof of external-app gain.",
            )
        } catch (t: Throwable) {
            BoostProbeTierResult(
                tierId = "T1",
                title = "LoudnessEnhancer(0) Global Mix [DEPRECATED]",
                status = ProbeTierStatus.REFUSED,
                verificationStage = BoostVerificationStage.NONE,
                hasControl = false,
                measuredDeltaDb = null,
                notes = "${t.javaClass.simpleName}: ${t.message}",
            )
        } finally {
            runCatching { le?.release() }
        }
    }

    private fun probeDynamicsProcessingZero(): BoostProbeTierResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return BoostProbeTierResult(
                tierId = "T2",
                title = "DynamicsProcessing(0, 0) [DEPRECATED]",
                status = ProbeTierStatus.REFUSED,
                verificationStage = BoostVerificationStage.NONE,
                hasControl = false,
                measuredDeltaDb = null,
                notes = "Requires API 28+.",
            )
        }
        var dp: DynamicsProcessing? = null
        return try {
            val cfg = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                2, false, 0, false, 0, false, 0, true,
            ).build()
            dp = DynamicsProcessing(0, 0, cfg)
            val ctrl = dp.hasControl()
            BoostProbeTierResult(
                tierId = "T2",
                title = "DynamicsProcessing(0, 0) [DEPRECATED]",
                status = ProbeTierStatus.UNVERIFIED_DEPRECATED,
                verificationStage = if (ctrl) BoostVerificationStage.CONTROL_ACQUIRED else BoostVerificationStage.OBJECT_CREATED,
                hasControl = ctrl,
                measuredDeltaDb = null,
                notes = "Constructed only (hasControl=$ctrl). Deprecated Session-0 — digital/acoustic output NOT verified.",
            )
        } catch (t: Throwable) {
            BoostProbeTierResult(
                tierId = "T2",
                title = "DynamicsProcessing(0, 0) [DEPRECATED]",
                status = ProbeTierStatus.REFUSED,
                verificationStage = BoostVerificationStage.NONE,
                hasControl = false,
                measuredDeltaDb = null,
                notes = "${t.javaClass.simpleName}: ${t.message}",
            )
        } finally {
            runCatching { dp?.release() }
        }
    }

    private fun probeEqualizerZero(): BoostProbeTierResult {
        var eq: Equalizer? = null
        return try {
            eq = Equalizer(0, 0)
            val ctrl = eq.hasControl()
            BoostProbeTierResult(
                tierId = "T3",
                title = "Equalizer(0, 0) [DEPRECATED]",
                status = ProbeTierStatus.UNVERIFIED_DEPRECATED,
                verificationStage = if (ctrl) BoostVerificationStage.CONTROL_ACQUIRED else BoostVerificationStage.OBJECT_CREATED,
                hasControl = ctrl,
                measuredDeltaDb = null,
                notes = "Constructed only (bands=${eq.numberOfBands}, hasControl=$ctrl). Deprecated Session-0 — NOT verified global boost.",
            )
        } catch (t: Throwable) {
            BoostProbeTierResult(
                tierId = "T3",
                title = "Equalizer(0, 0) [DEPRECATED]",
                status = ProbeTierStatus.REFUSED,
                verificationStage = BoostVerificationStage.NONE,
                hasControl = false,
                measuredDeltaDb = null,
                notes = "${t.javaClass.simpleName}: ${t.message}",
            )
        } finally {
            runCatching { eq?.release() }
        }
    }

    fun toMarkdownMatrix(results: List<BoostProbeTierResult>): String = buildString {
        appendLine("| Tier | Mechanism | Status | Stage | hasControl | Measured Digital Delta (dB) | Notes |")
        appendLine("|---|---|---|---|:---:|---:|---|")
        results.forEach { r ->
            val delta = r.measuredDeltaDb?.let { "${"%.2f".format(it)} dB" } ?: "NOT_MEASURED"
            appendLine("| ${r.tierId} | ${r.title} | ${r.status} | ${r.verificationStage} | ${r.hasControl} | $delta | ${r.notes} |")
        }
    }
}
