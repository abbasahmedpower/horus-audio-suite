package com.horus.audiocompanion.audio.anc

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.engine.HorusLog
import com.horus.audiocompanion.media.iptv.HorusMiniJson
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

enum class AudioRouteKind(val displayName: String) {
    BUILT_IN_SPEAKER("Built-in Speaker"),
    WIRED_35MM("Wired 3.5mm Headset"),
    USB_C_HEADSET("USB-C Headset"),
    BLUETOOTH_A2DP("Bluetooth A2DP"),
    BLUETOOTH_HFP_SCO("Bluetooth HFP/SCO"),
    BLUETOOTH_LE_AUDIO("Bluetooth LE Audio"),
}

enum class LoopbackRejectionReason {
    NONE,
    SILENCE,
    CLIPPING_DETECTED,
    LOW_SNR_OR_NOISE_ONLY,
    MULTIPATH_AMBIGUITY,
    INVALID_INPUT,
}

enum class PercentileConfidenceStatus {
    UNVERIFIED,
    PRELIMINARY,
    VERIFIED,
}

object LoopbackMeasurementIdentity {
    /**
     * Explicit Phase 3 identity for Bluetooth A2DP earbud-speaker-to-phone-mic acoustic loopback.
     * NEVER represents mic-to-ear latency, earbud internal transparency latency, or human-perceived latency.
     */
    const val A2DP_SPEAKER_TO_PHONE_MIC = "A2DP_SPEAKER_TO_PHONE_MIC_ACOUSTIC_LOOPBACK_LATENCY"
    const val GENERIC_SPEAKER_TO_PHONE_MIC = "SPEAKER_TO_PHONE_MIC_ACOUSTIC_LOOPBACK_LATENCY"

    fun forRoute(routeKind: AudioRouteKind): String = when (routeKind) {
        AudioRouteKind.BLUETOOTH_A2DP,
        AudioRouteKind.BLUETOOTH_HFP_SCO,
        AudioRouteKind.BLUETOOTH_LE_AUDIO,
        -> A2DP_SPEAKER_TO_PHONE_MIC
        else -> GENERIC_SPEAKER_TO_PHONE_MIC
    }
}

data class LatencyLabRecord(
    val deviceManufacturer: String,
    val deviceModel: String,
    val androidSdk: Int,
    val routeKind: AudioRouteKind,
    val routeDisplayName: String,
    val measuredRoundTripMs: Float?,
    val measuredInputBufferMs: Float?,
    val measuredOutputBufferMs: Float?,
    val measuredDspBlockMs: Float?,
    val jitterMs: Float?,
    val correlationPeak: Float,
    val hfpDroppedA2dp: Boolean,
    val sampleRateHz: Int,
    val measuredAtEpochMs: Long,
    val verdict: AncFeasibilityVerdict,
    val honestySummary: String,
    val roundTripUs: Long? = measuredRoundTripMs?.let { (it * 1000.0f).toLong() },
    val xrunCount: Int = 0,
    val grantedSampleRateHz: Int = sampleRateHz,
    val grantedLowLatency: Boolean = false,
    val actualRoutedDeviceName: String? = null,
    val trialCount: Int = 1,
    val measurementIdentity: String = LoopbackMeasurementIdentity.forRoute(routeKind),
    val madMs: Float? = null,
    val iqrMs: Float? = null,
    val p95RoundTripMs: Float? = null,
    val p95Status: PercentileConfidenceStatus = PercentileConfidenceStatus.UNVERIFIED,
    val estimatedClockDriftPpm: Float? = null,
    val absoluteSplStatus: String = "UNVERIFIED",
) {
    val storageKey: String
        get() = "${deviceManufacturer}_${deviceModel}_API${androidSdk}_${routeKind.name}".replace(' ', '_').uppercase(Locale.US)

    fun toLatencyBreakdown(): AudioRouteLatencyBreakdown {
        val rt = measuredRoundTripMs?.takeIf { it.isFinite() && it > 0.0f }
            ?: return AudioRouteLatencyBreakdown.UNMEASURED
        return AudioRouteLatencyBreakdown(
            builtInMicCaptureMs = measuredInputBufferMs,
            headsetMicCaptureMs = null,
            dspProcessingMs = measuredDspBlockMs,
            outputBufferMs = measuredOutputBufferMs,
            bluetoothTransportMs = if (routeKind == AudioRouteKind.BLUETOOTH_A2DP || routeKind == AudioRouteKind.BLUETOOTH_HFP_SCO) {
                (rt - (measuredInputBufferMs ?: 0f) - (measuredOutputBufferMs ?: 0f)).coerceAtLeast(0f)
            } else {
                0.0f
            },
            measuredRoundTripLoopMs = rt,
            jitterMs = jitterMs,
            sampleRateHz = sampleRateHz,
            provenance = LatencyMeasurementProvenance.LOOPBACK_IMPULSE_MEASURED,
        )
    }
}

data class ImpulseDelayEstimate(
    val lagSamples: Int?,
    val roundTripMs: Float?,
    val correlationPeak: Float,
    val valid: Boolean,
    val fractionalLagSamples: Double? = lagSamples?.toDouble(),
    val peakToSidelobeRatio: Float = 0.0f,
    val secondPeakRatio: Float = 0.0f,
    val clippedSampleCount: Int = 0,
    val rejectionReason: LoopbackRejectionReason = if (valid) LoopbackRejectionReason.NONE else LoopbackRejectionReason.LOW_SNR_OR_NOISE_ONLY,
)

data class MultiPulseAggregate(
    val validTrials: Int,
    val medianRoundTripMs: Float?,
    val medianRoundTripUs: Long?,
    val jitterMs: Float?,
    val medianCorrelationPeak: Float,
    val madMs: Float? = null,
    val iqrMs: Float? = null,
    val p95RoundTripMs: Float? = null,
    val ci95HalfWidthMs: Float? = null,
    val p95Status: PercentileConfidenceStatus = PercentileConfidenceStatus.UNVERIFIED,
    val estimatedClockDriftPpm: Float? = null,
    val rejectedTrials: Int = 0,
    val percentileMethod: String = "LINEAR_INTERPOLATION_TYPE7",
)

/**
 * Pure JVM-testable loopback impulse / chirp generator & normalized cross-correlation estimator (P0 / A3).
 * - Conservative default probe amplitude `-18 dBFS` (`0.125f` linear) for off-ear measurement safety.
 * - Parabolic sub-sample interpolation around integer peak (`fractionalLagSamples`).
 * - Peak-to-sidelobe ratio (PSR), multipath secondary-peak ambiguity rejection, silence & clipping rejection.
 * - Robust multi-pulse statistics (`median`, `MAD`, `IQR`, Type-7 `P95` with minimum-sample gating, clock drift PPM).
 */
object CrossCorrelationDelayEstimator {
    const val MIN_VALID_CORRELATION = 0.25f
    const val MIN_PEAK_TO_SIDELOBE_RATIO = 1.60f
    const val MAX_MULTIPATH_SECOND_PEAK_RATIO = 0.85f
    const val MAIN_LOBE_EXCLUSION_SAMPLES = 32
    const val CLIP_THRESHOLD_LINEAR = 0.99f
    const val SILENCE_RMS_THRESHOLD = 1e-4
    const val CONSERVATIVE_PROBE_PEAK_LINEAR = 0.125f // -18.06 dBFS
    const val MIN_PRELIMINARY_P95_TRIALS = 3
    const val MIN_VERIFIED_P95_TRIALS = 5

    /** Generates a short low-level broadband Hann-windowed chirp pulse (default conservative -18 dBFS peak). */
    fun generateProbePulse(
        sampleRateHz: Int,
        pulseLengthSamples: Int = 2048,
        peakLinear: Float = CONSERVATIVE_PROBE_PEAK_LINEAR,
    ): FloatArray {
        val n = pulseLengthSamples.coerceIn(64, 4096)
        val safePeak = peakLinear.coerceIn(0.01f, 0.50f)
        val out = FloatArray(n)
        val f0 = 800.0
        val f1 = 4_800.0
        val durationSec = n.toDouble() / sampleRateHz.coerceAtLeast(8_000).toDouble()
        for (i in 0 until n) {
            val t = i.toDouble() / sampleRateHz.toDouble()
            val phase = 2.0 * PI * (f0 * t + 0.5 * (f1 - f0) * t * t / durationSec)
            val hann = 0.5 * (1.0 - kotlin.math.cos(2.0 * PI * i.toDouble() / (n - 1).toDouble()))
            out[i] = (safePeak * hann * sin(phase)).toFloat()
        }
        return out
    }

    /**
     * Finds the positive lag in `minLagSamples..maxLagSamples` maximizing normalized cross-correlation
     * between [referencePulse] (emitted starting at index `emitOffsetSamples`) and [recorded].
     * Enforces silence, clipping, peak-to-sidelobe SNR, and multipath multi-peak ambiguity rejection,
     * plus 3-point parabolic fractional-sample delay estimation.
     */
    fun estimateLag(
        referencePulse: FloatArray,
        recorded: FloatArray,
        emitOffsetSamples: Int,
        sampleRateHz: Int,
        minLagSamples: Int = 1,
        maxLagSamples: Int = (sampleRateHz * 0.45).toInt(),
    ): ImpulseDelayEstimate {
        if (referencePulse.isEmpty() || sampleRateHz <= 0 || emitOffsetSamples < 0 ||
            recorded.size <= emitOffsetSamples + referencePulse.size
        ) {
            return ImpulseDelayEstimate(
                lagSamples = null,
                roundTripMs = null,
                correlationPeak = 0.0f,
                valid = false,
                rejectionReason = LoopbackRejectionReason.INVALID_INPUT,
            )
        }
        var refEnergy = 0.0
        for (v in referencePulse) refEnergy += v.toDouble() * v.toDouble()
        if (refEnergy <= 1e-12) {
            return ImpulseDelayEstimate(
                lagSamples = null,
                roundTripMs = null,
                correlationPeak = 0.0f,
                valid = false,
                rejectionReason = LoopbackRejectionReason.INVALID_INPUT,
            )
        }

        val upperLag = minOf(maxLagSamples, recorded.size - emitOffsetSamples - referencePulse.size)
        if (upperLag < minLagSamples) {
            return ImpulseDelayEstimate(
                lagSamples = null,
                roundTripMs = null,
                correlationPeak = 0.0f,
                valid = false,
                rejectionReason = LoopbackRejectionReason.INVALID_INPUT,
            )
        }

        // Pre-check search window for silence & clipping (reject corrupted/saturated captures immediately)
        val winStart = emitOffsetSamples + minLagSamples
        val winEnd = emitOffsetSamples + upperLag + referencePulse.size
        var winSumSq = 0.0
        var clippedCount = 0
        val winLen = (winEnd - winStart).coerceAtLeast(1)
        for (idx in winStart until winEnd) {
            val s = recorded[idx]
            if (!s.isFinite()) {
                return ImpulseDelayEstimate(
                    lagSamples = null,
                    roundTripMs = null,
                    correlationPeak = 0.0f,
                    valid = false,
                    rejectionReason = LoopbackRejectionReason.INVALID_INPUT,
                )
            }
            val a = abs(s)
            if (a >= CLIP_THRESHOLD_LINEAR) clippedCount++
            winSumSq += s.toDouble() * s.toDouble()
        }
        val winRms = sqrt(winSumSq / winLen.toDouble())
        if (winRms < SILENCE_RMS_THRESHOLD) {
            return ImpulseDelayEstimate(
                lagSamples = null,
                roundTripMs = null,
                correlationPeak = 0.0f,
                valid = false,
                rejectionReason = LoopbackRejectionReason.SILENCE,
            )
        }
        val maxAllowedClips = (referencePulse.size / 100).coerceAtLeast(4)
        if (clippedCount >= maxAllowedClips) {
            return ImpulseDelayEstimate(
                lagSamples = null,
                roundTripMs = null,
                correlationPeak = 0.0f,
                valid = false,
                clippedSampleCount = clippedCount,
                rejectionReason = LoopbackRejectionReason.CLIPPING_DETECTED,
            )
        }

        val lagCount = upperLag - minLagSamples + 1
        val corrCurve = FloatArray(lagCount)
        var bestIdx = -1
        var bestCorr = 0.0f

        for (i in 0 until lagCount) {
            val lag = minLagSamples + i
            val start = emitOffsetSamples + lag
            var sumSig = 0.0
            for (k in referencePulse.indices) {
                sumSig += recorded[start + k].toDouble()
            }
            val meanSig = sumSig / referencePulse.size.toDouble()
            var dot = 0.0
            var sigEnergy = 0.0
            for (k in referencePulse.indices) {
                val s = recorded[start + k].toDouble() - meanSig
                dot += referencePulse[k].toDouble() * s
                sigEnergy += s * s
            }
            val corr = if (sigEnergy > 1e-12) {
                abs(dot / sqrt(refEnergy * sigEnergy)).toFloat()
            } else {
                0.0f
            }
            corrCurve[i] = corr
            if (corr > bestCorr) {
                bestCorr = corr
                bestIdx = i
            }
        }

        if (bestIdx < 0 || bestCorr < MIN_VALID_CORRELATION) {
            return ImpulseDelayEstimate(
                lagSamples = null,
                roundTripMs = null,
                correlationPeak = bestCorr,
                valid = false,
                clippedSampleCount = clippedCount,
                rejectionReason = LoopbackRejectionReason.LOW_SNR_OR_NOISE_ONLY,
            )
        }

        // Compute sidelobe RMS floor & strongest competing secondary peak outside main-lobe exclusion window
        val excl = minOf(MAIN_LOBE_EXCLUSION_SAMPLES, (referencePulse.size / 4).coerceAtLeast(8))
        var sidelobeSumSq = 0.0
        var sidelobeCount = 0
        var secondPeak = 0.0f
        for (i in 0 until lagCount) {
            if (abs(i - bestIdx) > excl) {
                val c = corrCurve[i]
                if (c > secondPeak) secondPeak = c
                sidelobeSumSq += c.toDouble() * c.toDouble()
                sidelobeCount++
            }
        }
        val sidelobeRms = if (sidelobeCount > 0) sqrt(sidelobeSumSq / sidelobeCount.toDouble()).toFloat() else 0.0f
        val psr = if (sidelobeRms > 1e-6f) bestCorr / sidelobeRms else 999.0f
        val secondRatio = if (bestCorr > 1e-6f) secondPeak / bestCorr else 1.0f

        if (sidelobeCount > 0 && secondRatio >= MAX_MULTIPATH_SECOND_PEAK_RATIO) {
            return ImpulseDelayEstimate(
                lagSamples = null,
                roundTripMs = null,
                correlationPeak = bestCorr,
                valid = false,
                peakToSidelobeRatio = psr,
                secondPeakRatio = secondRatio,
                clippedSampleCount = clippedCount,
                rejectionReason = LoopbackRejectionReason.MULTIPATH_AMBIGUITY,
            )
        }
        if (sidelobeCount > 0 && psr < MIN_PEAK_TO_SIDELOBE_RATIO) {
            return ImpulseDelayEstimate(
                lagSamples = null,
                roundTripMs = null,
                correlationPeak = bestCorr,
                valid = false,
                peakToSidelobeRatio = psr,
                secondPeakRatio = secondRatio,
                clippedSampleCount = clippedCount,
                rejectionReason = LoopbackRejectionReason.LOW_SNR_OR_NOISE_ONLY,
            )
        }

        // 3-point parabolic fractional-sample delay interpolation around bestIdx
        val bestLag = minLagSamples + bestIdx
        val fracDelta = if (bestIdx in 1 until (lagCount - 1)) {
            val yPrev = corrCurve[bestIdx - 1].toDouble()
            val yMid = corrCurve[bestIdx].toDouble()
            val yNext = corrCurve[bestIdx + 1].toDouble()
            val denom = yPrev - 2.0 * yMid + yNext
            if (abs(denom) > 1e-12) {
                (0.5 * (yPrev - yNext) / denom).coerceIn(-0.5, 0.5)
            } else {
                0.0
            }
        } else {
            0.0
        }
        val fracLag = bestLag.toDouble() + fracDelta
        val ms = (fracLag * 1000.0 / sampleRateHz.toDouble()).toFloat()

        return ImpulseDelayEstimate(
            lagSamples = bestLag,
            roundTripMs = ms,
            correlationPeak = bestCorr,
            valid = true,
            fractionalLagSamples = fracLag,
            peakToSidelobeRatio = psr,
            secondPeakRatio = secondRatio,
            clippedSampleCount = clippedCount,
            rejectionReason = LoopbackRejectionReason.NONE,
        )
    }

    /**
     * Type-7 linear interpolation percentile (matches NumPy/R default `method='linear'`).
     * Requires non-empty ascending-sorted list.
     */
    fun percentileLinear(sorted: List<Float>, p: Double): Float {
        require(sorted.isNotEmpty()) { "Cannot compute percentile of empty list" }
        if (sorted.size == 1) return sorted[0]
        val clampedP = p.coerceIn(0.0, 1.0)
        val pos = clampedP * (sorted.size - 1)
        val lo = pos.toInt().coerceIn(0, sorted.size - 1)
        val hi = (lo + 1).coerceIn(0, sorted.size - 1)
        val frac = (pos - lo).toFloat()
        return sorted[lo] + frac * (sorted[hi] - sorted[lo])
    }

    /**
     * Aggregates multiple sequential loopback pulse estimates into robust statistics:
     * median RTT (ms & us), std-dev jitter, MAD, IQR, Type-7 P95 gated by minimum valid trials,
     * robust 95% confidence half-width, and optional multi-pulse clock drift (PPM).
     */
    fun aggregateMultiPulseTrials(
        estimates: List<ImpulseDelayEstimate>,
        emitOffsetsSamples: IntArray? = null,
    ): MultiPulseAggregate {
        val validRts = estimates.mapNotNull { if (it.valid) it.roundTripMs else null }.sorted()
        val rejectedCount = estimates.count { !it.valid }
        val corrs = estimates.map { it.correlationPeak }.sorted()
        val medCorr = if (corrs.isEmpty()) 0.0f else percentileLinear(corrs, 0.50)
        if (validRts.isEmpty()) {
            return MultiPulseAggregate(
                validTrials = 0,
                medianRoundTripMs = null,
                medianRoundTripUs = null,
                jitterMs = null,
                medianCorrelationPeak = medCorr,
                p95Status = PercentileConfidenceStatus.UNVERIFIED,
                rejectedTrials = rejectedCount,
            )
        }
        val medianMs = percentileLinear(validRts, 0.50)
        val jitterMs = if (validRts.size >= 2) {
            val mean = validRts.sum() / validRts.size.toFloat()
            val variance = validRts.fold(0.0) { acc, v ->
                val d = (v - mean).toDouble()
                acc + d * d
            } / validRts.size.toDouble()
            sqrt(variance).toFloat()
        } else {
            0.0f
        }
        val absDevs = validRts.map { abs(it - medianMs) }.sorted()
        val madMs = percentileLinear(absDevs, 0.50)
        val q1 = percentileLinear(validRts, 0.25)
        val q3 = percentileLinear(validRts, 0.75)
        val iqrMs = (q3 - q1).coerceAtLeast(0.0f)

        val p95Status = when {
            validRts.size >= MIN_VERIFIED_P95_TRIALS -> PercentileConfidenceStatus.VERIFIED
            validRts.size >= MIN_PRELIMINARY_P95_TRIALS -> PercentileConfidenceStatus.PRELIMINARY
            else -> PercentileConfidenceStatus.UNVERIFIED
        }
        val p95Ms = if (p95Status != PercentileConfidenceStatus.UNVERIFIED) {
            percentileLinear(validRts, 0.95)
        } else {
            null
        }
        val ci95Half = if (validRts.size >= MIN_PRELIMINARY_P95_TRIALS) {
            // Robust normal-equivalent scale (1.4826 * MAD) / sqrt(n) * 1.96
            (1.96 * 1.4826 * madMs.toDouble() / sqrt(validRts.size.toDouble())).toFloat()
        } else {
            null
        }

        // Sample-clock drift check from first to last valid pulse lag spacing (when emitOffsets provided)
        val driftPpm = if (emitOffsetsSamples != null && emitOffsetsSamples.size == estimates.size) {
            val validIndexed = estimates.mapIndexedNotNull { idx, e ->
                val lag = e.fractionalLagSamples
                if (e.valid && lag != null) idx to lag else null
            }
            if (validIndexed.size >= 2) {
                val (firstIdx, firstLag) = validIndexed.first()
                val (lastIdx, lastLag) = validIndexed.last()
                val deltaEmit = (emitOffsetsSamples[lastIdx] - emitOffsetsSamples[firstIdx]).toDouble()
                if (deltaEmit > 0.0) {
                    (((lastLag - firstLag) / deltaEmit) * 1_000_000.0).toFloat()
                } else {
                    null
                }
            } else {
                null
            }
        } else {
            null
        }

        return MultiPulseAggregate(
            validTrials = validRts.size,
            medianRoundTripMs = medianMs,
            medianRoundTripUs = (medianMs * 1000.0f).toLong(),
            jitterMs = jitterMs,
            medianCorrelationPeak = medCorr,
            madMs = madMs,
            iqrMs = iqrMs,
            p95RoundTripMs = p95Ms,
            ci95HalfWidthMs = ci95Half,
            p95Status = p95Status,
            estimatedClockDriftPpm = driftPpm,
            rejectedTrials = rejectedCount,
        )
    }
}

/** Pure JVM JSON serializer for persisting Latency Lab results per device+route. */
object LatencyLabStoreCodec {
    private const val SCHEMA_VERSION = 1

    fun encodeMap(records: Map<String, LatencyLabRecord>): String {
        val items = records.values.sortedBy { it.storageKey }.joinToString(",") { r ->
            val rtJson = r.measuredRoundTripMs?.let { "%.3f".format(Locale.US, it) } ?: "null"
            val rtUsJson = r.roundTripUs?.toString() ?: "null"
            val inJson = r.measuredInputBufferMs?.let { "%.3f".format(Locale.US, it) } ?: "null"
            val outJson = r.measuredOutputBufferMs?.let { "%.3f".format(Locale.US, it) } ?: "null"
            val dspJson = r.measuredDspBlockMs?.let { "%.3f".format(Locale.US, it) } ?: "null"
            val jitJson = r.jitterMs?.let { "%.3f".format(Locale.US, it) } ?: "null"
            val madJson = r.madMs?.let { "%.3f".format(Locale.US, it) } ?: "null"
            val iqrJson = r.iqrMs?.let { "%.3f".format(Locale.US, it) } ?: "null"
            val p95Json = r.p95RoundTripMs?.let { "%.3f".format(Locale.US, it) } ?: "null"
            val driftJson = r.estimatedClockDriftPpm?.let { "%.2f".format(Locale.US, it) } ?: "null"
            val routedJson = r.actualRoutedDeviceName?.let { "\"${esc(it)}\"" } ?: "null"
            """{"mfg":"${esc(r.deviceManufacturer)}","model":"${esc(r.deviceModel)}","sdk":${r.androidSdk},"route_kind":"${r.routeKind.name}","route_name":"${esc(r.routeDisplayName)}","identity":"${esc(r.measurementIdentity)}","rt_ms":$rtJson,"rt_us":$rtUsJson,"in_ms":$inJson,"out_ms":$outJson,"dsp_ms":$dspJson,"jitter_ms":$jitJson,"mad_ms":$madJson,"iqr_ms":$iqrJson,"p95_ms":$p95Json,"p95_status":"${r.p95Status.name}","drift_ppm":$driftJson,"spl_status":"${esc(r.absoluteSplStatus)}","corr":${"%.3f".format(Locale.US, r.correlationPeak)},"hfp_drop":${r.hfpDroppedA2dp},"sr":${r.sampleRateHz},"granted_sr":${r.grantedSampleRateHz},"granted_ll":${r.grantedLowLatency},"xruns":${r.xrunCount},"trials":${r.trialCount},"routed_dev":$routedJson,"ts":${r.measuredAtEpochMs},"verdict":"${r.verdict.name}","summary":"${esc(r.honestySummary)}"}"""
        }
        return """{"schema_version":$SCHEMA_VERSION,"records":[$items]}"""
    }

    fun decodeMap(rawJson: String?): Map<String, LatencyLabRecord> {
        if (rawJson.isNullOrBlank()) return emptyMap()
        val root = HorusMiniJson.parse(rawJson) as? Map<*, *> ?: return emptyMap()
        val list = root["records"] as? List<*> ?: return emptyMap()
        val out = LinkedHashMap<String, LatencyLabRecord>()
        for (item in list) {
            val o = item as? Map<*, *> ?: continue
            val rk = o["route_kind"]?.toString()?.let { runCatching { AudioRouteKind.valueOf(it) }.getOrNull() } ?: continue
            val verdict = o["verdict"]?.toString()?.let { runCatching { AncFeasibilityVerdict.valueOf(it) }.getOrNull() }
                ?: AncFeasibilityVerdict.UNMEASURED
            val rtMs = (o["rt_ms"] as? Number)?.toFloat()
            val srVal = (o["sr"] as? Number)?.toInt() ?: 48_000
            val rec = LatencyLabRecord(
                deviceManufacturer = o["mfg"]?.toString().orEmpty(),
                deviceModel = o["model"]?.toString().orEmpty(),
                androidSdk = (o["sdk"] as? Number)?.toInt() ?: 0,
                routeKind = rk,
                routeDisplayName = o["route_name"]?.toString().orEmpty().ifEmpty { rk.displayName },
                measuredRoundTripMs = rtMs,
                measuredInputBufferMs = (o["in_ms"] as? Number)?.toFloat(),
                measuredOutputBufferMs = (o["out_ms"] as? Number)?.toFloat(),
                measuredDspBlockMs = (o["dsp_ms"] as? Number)?.toFloat(),
                jitterMs = (o["jitter_ms"] as? Number)?.toFloat(),
                correlationPeak = (o["corr"] as? Number)?.toFloat() ?: 0.0f,
                hfpDroppedA2dp = (o["hfp_drop"] as? Boolean) ?: false,
                sampleRateHz = srVal,
                measuredAtEpochMs = (o["ts"] as? Number)?.toLong() ?: 0L,
                verdict = verdict,
                honestySummary = o["summary"]?.toString().orEmpty(),
                roundTripUs = (o["rt_us"] as? Number)?.toLong() ?: rtMs?.let { (it * 1000.0f).toLong() },
                xrunCount = (o["xruns"] as? Number)?.toInt() ?: 0,
                grantedSampleRateHz = (o["granted_sr"] as? Number)?.toInt() ?: srVal,
                grantedLowLatency = (o["granted_ll"] as? Boolean) ?: false,
                actualRoutedDeviceName = o["routed_dev"]?.toString()?.takeIf { it.isNotBlank() && it != "null" },
                trialCount = (o["trials"] as? Number)?.toInt() ?: 1,
                measurementIdentity = o["identity"]?.toString()?.takeIf { it.isNotBlank() }
                    ?: LoopbackMeasurementIdentity.forRoute(rk),
                madMs = (o["mad_ms"] as? Number)?.toFloat(),
                iqrMs = (o["iqr_ms"] as? Number)?.toFloat(),
                p95RoundTripMs = (o["p95_ms"] as? Number)?.toFloat(),
                p95Status = o["p95_status"]?.toString()?.let {
                    runCatching { PercentileConfidenceStatus.valueOf(it) }.getOrNull()
                } ?: PercentileConfidenceStatus.UNVERIFIED,
                estimatedClockDriftPpm = (o["drift_ppm"] as? Number)?.toFloat(),
                absoluteSplStatus = o["spl_status"]?.toString()?.takeIf { it.isNotBlank() } ?: "UNVERIFIED",
            )
            out[rec.storageKey] = rec
        }
        return out
    }

    private fun esc(s: String): String =
        s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")
}

/**
 * Deliverable 2 — Live Android Latency Lab Loopback Impulse Measurer.
 * Plays a low-level (-18 dBFS) chirp pulse on the active route while capturing simultaneously,
 * computes real cross-correlation round-trip latency, and returns UNMEASURED on failure (never hardcoded).
 */
class HorusLatencyLabMeasurer(private val context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun detectActiveRouteKind(): Pair<AudioRouteKind, String> {
        val outputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrDefault(emptyArray())
        val le = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET } else null
        val a2dp = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        val sco = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        val usb = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
        val wired = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES }
        return when {
            le != null -> AudioRouteKind.BLUETOOTH_LE_AUDIO to "${le.productName} (LE Audio)"
            a2dp != null -> AudioRouteKind.BLUETOOTH_A2DP to "${a2dp.productName} (Bluetooth A2DP)"
            usb != null -> AudioRouteKind.USB_C_HEADSET to "${usb.productName} (USB-C)"
            wired != null -> AudioRouteKind.WIRED_35MM to "${wired.productName} (Wired 3.5mm)"
            sco != null -> AudioRouteKind.BLUETOOTH_HFP_SCO to "${sco.productName} (Bluetooth HFP)"
            else -> AudioRouteKind.BUILT_IN_SPEAKER to "Built-in Speaker"
        }
    }

    fun detectActiveRouteDevice(): AudioDeviceInfo? {
        val outputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrDefault(emptyArray())
        val le = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLE_HEADSET } else null
        val a2dp = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        val sco = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        val usb = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_USB_HEADSET }
        val wired = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES }
        return le ?: a2dp ?: usb ?: wired ?: sco
    }

    private fun routeKindFromDeviceType(deviceType: Int?): AudioRouteKind = when (deviceType) {
        AudioDeviceInfo.TYPE_BLE_HEADSET -> AudioRouteKind.BLUETOOTH_LE_AUDIO
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> AudioRouteKind.BLUETOOTH_A2DP
        AudioDeviceInfo.TYPE_USB_HEADSET -> AudioRouteKind.USB_C_HEADSET
        AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> AudioRouteKind.WIRED_35MM
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> AudioRouteKind.BLUETOOTH_HFP_SCO
        else -> AudioRouteKind.BUILT_IN_SPEAKER
    }

    @SuppressLint("MissingPermission")
    fun measureActiveRouteLoopback(
        sampleRateHz: Int = 48_000,
        pulsePeakLinear: Float = CrossCorrelationDelayEstimator.CONSERVATIVE_PROBE_PEAK_LINEAR,
        requestLowLatencyOnBluetooth: Boolean = false,
    ): LatencyLabRecord {
        val (detectedRouteKind, detectedRouteName) = detectActiveRouteKind()
        val preferredOutputDevice = detectActiveRouteDevice()
        val nowMs = System.currentTimeMillis()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return unmeasuredRecord(detectedRouteKind, detectedRouteName, sampleRateHz, nowMs, "RECORD_AUDIO permission required for Latency Lab loopback.")
        }

        // Conservative off-ear amplitude (-18 dBFS default, hard-capped <= 0.25f) and 5 spaced chirp trials
        // so valid multi-pulse runs can reach VERIFIED P95/MAD/IQR/drift statistics.
        val safePeak = pulsePeakLinear.coerceIn(0.02f, 0.25f)
        val pulse = CrossCorrelationDelayEstimator.generateProbePulse(sampleRateHz, 1024, peakLinear = safePeak)
        val pulseOffsets = intArrayOf(
            (sampleRateHz * 0.20).toInt(),
            (sampleRateHz * 0.75).toInt(),
            (sampleRateHz * 1.30).toInt(),
            (sampleRateHz * 1.85).toInt(),
            (sampleRateHz * 2.40).toInt(),
        )
        val totalSamples = (sampleRateHz * 3.05).toInt()
        val txBuf = FloatArray(totalSamples)
        for (off in pulseOffsets) {
            pulse.copyInto(txBuf, destinationOffset = off)
        }
        val rxBuf = FloatArray(totalSamples)

        val minIn = AudioRecord.getMinBufferSize(sampleRateHz, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val minOut = AudioTrack.getMinBufferSize(sampleRateHz, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        if (minIn <= 0 || minOut <= 0) {
            return unmeasuredRecord(detectedRouteKind, detectedRouteName, sampleRateHz, nowMs, "Audio hardware rejected float ${sampleRateHz}Hz buffer query.")
        }

        val isBtRoute = detectedRouteKind == AudioRouteKind.BLUETOOTH_A2DP ||
            detectedRouteKind == AudioRouteKind.BLUETOOTH_LE_AUDIO ||
            detectedRouteKind == AudioRouteKind.BLUETOOTH_HFP_SCO
        val requestLowLat = if (isBtRoute) requestLowLatencyOnBluetooth else true

        var rec: AudioRecord? = null
        var trk: AudioTrack? = null
        try {
            val localRec = buildBestLoopbackRecorder(sampleRateHz, minIn * 2)
                ?: return unmeasuredRecord(detectedRouteKind, detectedRouteName, sampleRateHz, nowMs, "Failed to initialize loopback AudioRecord.")
            rec = localRec

            // Pin built-in phone mic explicitly so Bluetooth stays on A2DP (never hijacks into HFP/SCO).
            val builtInMic = runCatching {
                audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
                    .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
            }.getOrNull()
            if (builtInMic != null) {
                runCatching { rec.setPreferredDevice(builtInMic) }
            }

            // Use CONTENT_TYPE_MUSIC (not SONIFICATION) + setPreferredDevice so Android routes cleanly to A2DP headset.
            val trkBuilder = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sampleRateHz)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minOut * 2, 4096 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (requestLowLat && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                trkBuilder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }
            trk = trkBuilder.build()
            if (preferredOutputDevice != null) {
                runCatching { trk.setPreferredDevice(preferredOutputDevice) }
            }

            if (rec.state != AudioRecord.STATE_INITIALIZED || trk.state != AudioTrack.STATE_INITIALIZED) {
                return unmeasuredRecord(detectedRouteKind, detectedRouteName, sampleRateHz, nowMs, "Failed to initialize loopback AudioRecord/AudioTrack.")
            }

            // P0: Verify actual granted hardware parameters after opening (never assume request succeeded)
            val grantedSr = trk.sampleRate.takeIf { it > 0 } ?: sampleRateHz
            val grantedLowLatency = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                runCatching { trk.performanceMode == AudioTrack.PERFORMANCE_MODE_LOW_LATENCY }.getOrDefault(false)
            } else {
                false
            }
            val inBufFrames = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching { rec.bufferSizeInFrames }.getOrDefault(minIn / 4)
            } else {
                minIn / 4
            }
            val outBufFrames = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching { trk.bufferSizeInFrames }.getOrDefault(minOut / 4)
            } else {
                minOut / 4
            }
            val inBufMs = inBufFrames * 1000.0f / grantedSr.toFloat()
            val outBufMs = outBufFrames * 1000.0f / grantedSr.toFloat()

            val hadA2dp = detectedRouteKind == AudioRouteKind.BLUETOOTH_A2DP
            val xrunsBefore = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching { trk.underrunCount }.getOrDefault(0)
            } else {
                0
            }

            // Start both streams together and record monotonic thread-alignment timestamps + AudioTimestamp where supported
            val startLatch = java.util.concurrent.CountDownLatch(1)
            val txStartNs = java.util.concurrent.atomic.AtomicLong(0L)
            val rxStartNs = java.util.concurrent.atomic.AtomicLong(0L)
            val txTs = AudioTimestamp()
            val rxTs = AudioTimestamp()
            val hasTxTs = java.util.concurrent.atomic.AtomicBoolean(false)
            val hasRxTs = java.util.concurrent.atomic.AtomicBoolean(false)

            val txThread = Thread({
                startLatch.await()
                txStartNs.set(System.nanoTime())
                var off = 0
                while (off < txBuf.size) {
                    val w = trk.write(txBuf, off, minOf(512, txBuf.size - off), AudioTrack.WRITE_BLOCKING)
                    if (w <= 0) break
                    off += w
                    if (!hasTxTs.get() && off > grantedSr / 2) {
                        if (runCatching { trk.getTimestamp(txTs) }.getOrDefault(false)) {
                            hasTxTs.set(true)
                        }
                    }
                }
            }, "HorusLoopbackTx")
            txThread.start()

            rec.startRecording()
            trk.play()
            val tMonoStartNs = System.nanoTime()
            startLatch.countDown()

            var rxOff = 0
            while (rxOff < rxBuf.size) {
                val r = rec.read(rxBuf, rxOff, minOf(512, rxBuf.size - rxOff), AudioRecord.READ_BLOCKING)
                if (r <= 0) break
                if (rxOff == 0) {
                    rxStartNs.set(System.nanoTime())
                }
                rxOff += r
                if (!hasRxTs.get() && rxOff > grantedSr / 2 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    if (runCatching { rec.getTimestamp(rxTs, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS }.getOrDefault(false)) {
                        hasRxTs.set(true)
                    }
                }
            }
            txThread.join(4000L)
            val dspEstimateMs = ((System.nanoTime() - tMonoStartNs) / 1_000_000.0f) / (totalSamples / 512.0f)

            val xrunsAfter = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching { trk.underrunCount }.getOrDefault(xrunsBefore)
            } else {
                xrunsBefore
            }
            val xrunDelta = (xrunsAfter - xrunsBefore).coerceAtLeast(0)

            // Verify ACTUAL routed output device from AudioTrack (never assume detected route was honored!)
            val routedDev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching { trk.routedDevice }.getOrNull()
            } else {
                null
            }
            val actualRouteKind = if (routedDev != null) routeKindFromDeviceType(routedDev.type) else detectedRouteKind
            val identity = LoopbackMeasurementIdentity.forRoute(actualRouteKind)
            val routedName = routedDev?.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            val actualRouteName = routedName?.let { "$it (${actualRouteKind.displayName})" } ?: detectedRouteName

            // Compute monotonic TX-to-RX frame-0 alignment offset (samples) to remove thread-startup skew
            val nsPerSample = 1_000_000_000.0 / grantedSr.toDouble()
            val txTsOk = hasTxTs.get() && txTs.nanoTime > 0L
            val rxTsOk = hasRxTs.get() && rxTs.nanoTime > 0L
            val alignOffsetSamples = if (txTsOk && rxTsOk) {
                val t0TxNs = txTs.nanoTime.toDouble() - txTs.framePosition.toDouble() * nsPerSample
                val t0RxNs = rxTs.nanoTime.toDouble() - rxTs.framePosition.toDouble() * nsPerSample
                ((t0RxNs - t0TxNs) / nsPerSample)
            } else if (txStartNs.get() > 0L && rxStartNs.get() > 0L) {
                ((rxStartNs.get() - txStartNs.get()).toDouble() / nsPerSample)
            } else {
                0.0
            }

            val outputsAfter = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrDefault(emptyArray())
            val hfpDrop = hadA2dp && outputsAfter.none { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }

            val maxLagPerPulse = (grantedSr * 0.45).toInt()
            val rawEstimates = pulseOffsets.map { off ->
                CrossCorrelationDelayEstimator.estimateLag(
                    referencePulse = pulse,
                    recorded = rxBuf,
                    emitOffsetSamples = off,
                    sampleRateHz = grantedSr,
                    minLagSamples = 1,
                    maxLagSamples = maxLagPerPulse,
                )
            }
            // Adjust raw buffer-index lags by monotonic AudioTimestamp TX/RX frame-0 alignment if physically positive
            val estimates = rawEstimates.map { e ->
                if (!e.valid || e.fractionalLagSamples == null) {
                    e
                } else {
                    val alignedLag = e.fractionalLagSamples + alignOffsetSamples
                    if (alignedLag > 0.0 && alignedLag < grantedSr * 0.8) {
                        e.copy(
                            lagSamples = alignedLag.toInt(),
                            fractionalLagSamples = alignedLag,
                            roundTripMs = (alignedLag * 1000.0 / grantedSr.toDouble()).toFloat(),
                        )
                    } else {
                        e
                    }
                }
            }
            val agg = CrossCorrelationDelayEstimator.aggregateMultiPulseTrials(estimates, pulseOffsets)
            if (agg.validTrials == 0 || agg.medianRoundTripMs == null) {
                val reasons = estimates.map { it.rejectionReason.name }.distinct().joinToString(",")
                return unmeasuredRecord(
                    actualRouteKind, actualRouteName, grantedSr, nowMs,
                    "UNMEASURED [$identity]: 0/${pulseOffsets.size} valid pulses (corr=${"%.2f".format(agg.medianCorrelationPeak)}, reasons=$reasons, routed=${routedName ?: actualRouteName}; SPL=UNVERIFIED).",
                    corrPeak = agg.medianCorrelationPeak,
                    hfpDrop = hfpDrop,
                )
            }

            val isBtA2dp = actualRouteKind == AudioRouteKind.BLUETOOTH_A2DP
            val isWiredOrUsb = actualRouteKind == AudioRouteKind.WIRED_35MM || actualRouteKind == AudioRouteKind.USB_C_HEADSET
            val breakdown = AudioRouteLatencyBreakdown(
                builtInMicCaptureMs = inBufMs,
                dspProcessingMs = dspEstimateMs,
                outputBufferMs = outBufMs,
                measuredRoundTripLoopMs = agg.medianRoundTripMs,
                jitterMs = agg.jitterMs,
                sampleRateHz = grantedSr,
                provenance = LatencyMeasurementProvenance.LOOPBACK_IMPULSE_MEASURED,
            )
            val verdict = DualMicrophoneAcquisitionEvaluator.classifyVerdict(breakdown, isBtA2dp, isWiredOrUsb, hfpDrop)
            val p95Text = agg.p95RoundTripMs?.let { "${"%.2f".format(Locale.US, it)} ms (${agg.p95Status.name})" } ?: agg.p95Status.name
            val driftText = agg.estimatedClockDriftPpm?.let { "${"%.1f".format(Locale.US, it)} ppm" } ?: "UNVERIFIED"
            val tsMode = if (txTsOk && rxTsOk) "AUDIO_TIMESTAMP" else "MONOTONIC_WALL"
            val summary = "$identity: median=${"%.2f".format(Locale.US, agg.medianRoundTripMs)} ms (${agg.medianRoundTripUs} us, MAD=${"%.2f".format(Locale.US, agg.madMs ?: 0f)} ms, IQR=${"%.2f".format(Locale.US, agg.iqrMs ?: 0f)} ms, P95=$p95Text, drift=$driftText, ts=$tsMode, trials=${agg.validTrials}/${pulseOffsets.size}, xruns=$xrunDelta, reqSr=$sampleRateHz, grantedSr=$grantedSr, lowLat=$grantedLowLatency, routed=${routedName ?: actualRouteName}, corr=${"%.2f".format(Locale.US, agg.medianCorrelationPeak)}, SPL=UNVERIFIED) -> ${verdict.name}"
            HorusLog.log("HorusLatencyLab", "$actualRouteName: $summary")

            return LatencyLabRecord(
                deviceManufacturer = Build.MANUFACTURER ?: "Unknown",
                deviceModel = Build.MODEL ?: "Unknown",
                androidSdk = Build.VERSION.SDK_INT,
                routeKind = actualRouteKind,
                routeDisplayName = actualRouteName,
                measuredRoundTripMs = agg.medianRoundTripMs,
                measuredInputBufferMs = inBufMs,
                measuredOutputBufferMs = outBufMs,
                measuredDspBlockMs = dspEstimateMs,
                jitterMs = agg.jitterMs,
                correlationPeak = agg.medianCorrelationPeak,
                hfpDroppedA2dp = hfpDrop,
                sampleRateHz = grantedSr,
                measuredAtEpochMs = nowMs,
                verdict = verdict,
                honestySummary = summary,
                roundTripUs = agg.medianRoundTripUs,
                xrunCount = xrunDelta,
                grantedSampleRateHz = grantedSr,
                grantedLowLatency = grantedLowLatency,
                actualRoutedDeviceName = routedName,
                trialCount = agg.validTrials,
                measurementIdentity = identity,
                madMs = agg.madMs,
                iqrMs = agg.iqrMs,
                p95RoundTripMs = agg.p95RoundTripMs,
                p95Status = agg.p95Status,
                estimatedClockDriftPpm = agg.estimatedClockDriftPpm,
                absoluteSplStatus = "UNVERIFIED",
            )
        } catch (t: Throwable) {
            return unmeasuredRecord(detectedRouteKind, detectedRouteName, sampleRateHz, nowMs, "Loopback measurement error: ${HorusLog.redactSecrets(t.message ?: t.javaClass.simpleName)}")
        } finally {
            // Scrub volatile RAM mic capture buffer immediately (never persisted to disk)
            rxBuf.fill(0.0f)
            runCatching { rec?.stop(); rec?.release() }
            runCatching { trk?.pause(); trk?.flush(); trk?.stop(); trk?.release() }
        }
    }

    @SuppressLint("MissingPermission")
    private fun buildBestLoopbackRecorder(sampleRateHz: Int, bufferBytes: Int): AudioRecord? {
        val sources = listOf(MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.MIC)
        for (src in sources) {
            val rec = runCatching {
                AudioRecord.Builder()
                    .setAudioSource(src)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(sampleRateHz)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(bufferBytes)
                    .build()
            }.getOrNull()
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) return rec
            runCatching { rec?.release() }
        }
        return null
    }

    private fun unmeasuredRecord(
        routeKind: AudioRouteKind,
        routeName: String,
        sr: Int,
        nowMs: Long,
        reason: String,
        corrPeak: Float = 0.0f,
        hfpDrop: Boolean = false,
    ) = LatencyLabRecord(
        deviceManufacturer = Build.MANUFACTURER ?: "Unknown",
        deviceModel = Build.MODEL ?: "Unknown",
        androidSdk = Build.VERSION.SDK_INT,
        routeKind = routeKind,
        routeDisplayName = routeName,
        measuredRoundTripMs = null,
        measuredInputBufferMs = null,
        measuredOutputBufferMs = null,
        measuredDspBlockMs = null,
        jitterMs = null,
        correlationPeak = corrPeak,
        hfpDroppedA2dp = hfpDrop,
        sampleRateHz = sr,
        measuredAtEpochMs = nowMs,
        verdict = if (hfpDrop) AncFeasibilityVerdict.INFEASIBLE_HFP_DROPS_A2DP else AncFeasibilityVerdict.UNMEASURED,
        honestySummary = reason,
    )
}
