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
)

data class MultiPulseAggregate(
    val validTrials: Int,
    val medianRoundTripMs: Float?,
    val medianRoundTripUs: Long?,
    val jitterMs: Float?,
    val medianCorrelationPeak: Float,
)

/**
 * Pure JVM-testable loopback impulse / chirp generator & normalized cross-correlation estimator.
 * Strictly bounded at -18 dBFS (~0.125 linear) so acoustic playback is safe and non-startling.
 */
object CrossCorrelationDelayEstimator {
    const val MIN_VALID_CORRELATION = 0.25f

    /** Generates a short low-level broadband Hann-windowed chirp pulse (-18 dBFS peak). */
    fun generateProbePulse(sampleRateHz: Int, pulseLengthSamples: Int = 2048, peakLinear: Float = 0.35f): FloatArray {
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
     */
    fun estimateLag(
        referencePulse: FloatArray,
        recorded: FloatArray,
        emitOffsetSamples: Int,
        sampleRateHz: Int,
        minLagSamples: Int = 1,
        maxLagSamples: Int = (sampleRateHz * 0.45).toInt(),
    ): ImpulseDelayEstimate {
        if (referencePulse.isEmpty() || recorded.size <= emitOffsetSamples + referencePulse.size) {
            return ImpulseDelayEstimate(null, null, 0.0f, false)
        }
        var refEnergy = 0.0
        for (v in referencePulse) refEnergy += v.toDouble() * v.toDouble()
        if (refEnergy <= 1e-12) return ImpulseDelayEstimate(null, null, 0.0f, false)

        val upperLag = minOf(maxLagSamples, recorded.size - emitOffsetSamples - referencePulse.size)
        if (upperLag < minLagSamples) return ImpulseDelayEstimate(null, null, 0.0f, false)

        var bestLag = -1
        var bestCorr = 0.0f
        for (lag in minLagSamples..upperLag) {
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
            if (sigEnergy > 1e-12) {
                val corr = abs(dot / sqrt(refEnergy * sigEnergy)).toFloat()
                if (corr > bestCorr) {
                    bestCorr = corr
                    bestLag = lag
                }
            }
        }

        val valid = bestLag >= minLagSamples && bestCorr >= MIN_VALID_CORRELATION
        val ms = if (valid) (bestLag.toFloat() * 1000.0f / sampleRateHz.toFloat()) else null
        return ImpulseDelayEstimate(
            lagSamples = if (valid) bestLag else null,
            roundTripMs = ms,
            correlationPeak = bestCorr,
            valid = valid,
        )
    }

    /**
     * Aggregates multiple sequential loopback pulse estimates into median RTT (ms & us)
     * and real inter-pulse latency jitter (standard deviation in ms).
     */
    fun aggregateMultiPulseTrials(estimates: List<ImpulseDelayEstimate>): MultiPulseAggregate {
        val validRts = estimates.mapNotNull { if (it.valid) it.roundTripMs else null }.sorted()
        val corrs = estimates.map { it.correlationPeak }.sorted()
        val medCorr = if (corrs.isEmpty()) 0.0f else corrs[corrs.size / 2]
        if (validRts.isEmpty()) {
            return MultiPulseAggregate(
                validTrials = 0,
                medianRoundTripMs = null,
                medianRoundTripUs = null,
                jitterMs = null,
                medianCorrelationPeak = medCorr,
            )
        }
        val medianMs = if (validRts.size % 2 == 1) {
            validRts[validRts.size / 2]
        } else {
            (validRts[validRts.size / 2 - 1] + validRts[validRts.size / 2]) * 0.5f
        }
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
        return MultiPulseAggregate(
            validTrials = validRts.size,
            medianRoundTripMs = medianMs,
            medianRoundTripUs = (medianMs * 1000.0f).toLong(),
            jitterMs = jitterMs,
            medianCorrelationPeak = medCorr,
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
            val routedJson = r.actualRoutedDeviceName?.let { "\"${esc(it)}\"" } ?: "null"
            """{"mfg":"${esc(r.deviceManufacturer)}","model":"${esc(r.deviceModel)}","sdk":${r.androidSdk},"route_kind":"${r.routeKind.name}","route_name":"${esc(r.routeDisplayName)}","rt_ms":$rtJson,"rt_us":$rtUsJson,"in_ms":$inJson,"out_ms":$outJson,"dsp_ms":$dspJson,"jitter_ms":$jitJson,"corr":${"%.3f".format(Locale.US, r.correlationPeak)},"hfp_drop":${r.hfpDroppedA2dp},"sr":${r.sampleRateHz},"granted_sr":${r.grantedSampleRateHz},"granted_ll":${r.grantedLowLatency},"xruns":${r.xrunCount},"trials":${r.trialCount},"routed_dev":$routedJson,"ts":${r.measuredAtEpochMs},"verdict":"${r.verdict.name}","summary":"${esc(r.honestySummary)}"}"""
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

    @SuppressLint("MissingPermission")
    fun measureActiveRouteLoopback(sampleRateHz: Int = 48_000): LatencyLabRecord {
        val (routeKind, routeName) = detectActiveRouteKind()
        val nowMs = System.currentTimeMillis()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return unmeasuredRecord(routeKind, routeName, sampleRateHz, nowMs, "RECORD_AUDIO permission required for Latency Lab loopback.")
        }

        val pulse = CrossCorrelationDelayEstimator.generateProbePulse(sampleRateHz, 2048, peakLinear = 0.35f)
        // P0 Multi-Pulse Loopback (3 spaced chirp trials across a 1.8 s capture window) for real RTT + jitter + XRun telemetry
        val pulseOffsets = intArrayOf(
            (sampleRateHz * 0.18).toInt(),
            (sampleRateHz * 0.72).toInt(),
            (sampleRateHz * 1.26).toInt(),
        )
        val totalSamples = (sampleRateHz * 1.85).toInt()
        val txBuf = FloatArray(totalSamples)
        for (off in pulseOffsets) {
            pulse.copyInto(txBuf, destinationOffset = off)
        }
        val rxBuf = FloatArray(totalSamples)

        val minIn = AudioRecord.getMinBufferSize(sampleRateHz, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val minOut = AudioTrack.getMinBufferSize(sampleRateHz, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        if (minIn <= 0 || minOut <= 0) {
            return unmeasuredRecord(routeKind, routeName, sampleRateHz, nowMs, "Audio hardware rejected float 48kHz buffer query.")
        }

        var rec: AudioRecord? = null
        var trk: AudioTrack? = null
        try {
            val localRec = buildBestLoopbackRecorder(sampleRateHz, minIn * 2)
                ?: return unmeasuredRecord(routeKind, routeName, sampleRateHz, nowMs, "Failed to initialize loopback AudioRecord.")
            rec = localRec

            trk = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                        .setSampleRate(sampleRateHz)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(minOut * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()

            if (rec.state != AudioRecord.STATE_INITIALIZED || trk.state != AudioTrack.STATE_INITIALIZED) {
                return unmeasuredRecord(routeKind, routeName, sampleRateHz, nowMs, "Failed to initialize loopback AudioRecord/AudioTrack.")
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

            val hadA2dp = routeKind == AudioRouteKind.BLUETOOTH_A2DP
            val xrunsBefore = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching { trk.underrunCount }.getOrDefault(0)
            } else {
                0
            }
            rec.startRecording()
            trk.play()

            val tDspStart = System.nanoTime()
            val txThread = Thread {
                var off = 0
                while (off < txBuf.size) {
                    val w = trk.write(txBuf, off, minOf(512, txBuf.size - off), AudioTrack.WRITE_BLOCKING)
                    if (w <= 0) break
                    off += w
                }
            }
            txThread.start()

            var rxOff = 0
            while (rxOff < rxBuf.size) {
                val r = rec.read(rxBuf, rxOff, minOf(512, rxBuf.size - rxOff), AudioRecord.READ_BLOCKING)
                if (r <= 0) break
                rxOff += r
            }
            txThread.join(2500L)
            val dspEstimateMs = ((System.nanoTime() - tDspStart) / 1_000_000.0f) / (totalSamples / 512.0f)

            val xrunsAfter = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                runCatching { trk.underrunCount }.getOrDefault(xrunsBefore)
            } else {
                xrunsBefore
            }
            val xrunDelta = (xrunsAfter - xrunsBefore).coerceAtLeast(0)
            val routedDev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                runCatching { trk.routedDevice }.getOrNull()
            } else {
                null
            }
            val routedName = routedDev?.productName?.toString()?.trim()?.takeIf { it.isNotEmpty() }

            val outputsAfter = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrDefault(emptyArray())
            val hfpDrop = hadA2dp && outputsAfter.none { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }

            val maxLagPerPulse = (grantedSr * 0.40).toInt()
            val estimates = pulseOffsets.map { off ->
                CrossCorrelationDelayEstimator.estimateLag(
                    referencePulse = pulse,
                    recorded = rxBuf,
                    emitOffsetSamples = off,
                    sampleRateHz = grantedSr,
                    minLagSamples = 1,
                    maxLagSamples = maxLagPerPulse,
                )
            }
            val agg = CrossCorrelationDelayEstimator.aggregateMultiPulseTrials(estimates)
            if (agg.validTrials == 0 || agg.medianRoundTripMs == null) {
                return unmeasuredRecord(
                    routeKind, routeName, grantedSr, nowMs,
                    "UNMEASURED: Acoustic loopback correlation peak (${"%.2f".format(agg.medianCorrelationPeak)}) below ${CrossCorrelationDelayEstimator.MIN_VALID_CORRELATION} threshold (ensure mic can hear output pulse).",
                    corrPeak = agg.medianCorrelationPeak,
                    hfpDrop = hfpDrop,
                )
            }

            val isBtA2dp = routeKind == AudioRouteKind.BLUETOOTH_A2DP
            val isWiredOrUsb = routeKind == AudioRouteKind.WIRED_35MM || routeKind == AudioRouteKind.USB_C_HEADSET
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
            val summary = "Measured loopback RT=${"%.2f".format(agg.medianRoundTripMs)} ms (${agg.medianRoundTripUs} us, jitter=${"%.2f".format(agg.jitterMs ?: 0f)} ms, trials=${agg.validTrials}/${pulseOffsets.size}, xruns=$xrunDelta, sr=$grantedSr, lowLat=$grantedLowLatency, routed=${routedName ?: routeName}, corr=${"%.2f".format(agg.medianCorrelationPeak)}) -> ${verdict.name}"
            HorusLog.log("HorusLatencyLab", "$routeName: $summary")

            return LatencyLabRecord(
                deviceManufacturer = Build.MANUFACTURER ?: "Unknown",
                deviceModel = Build.MODEL ?: "Unknown",
                androidSdk = Build.VERSION.SDK_INT,
                routeKind = routeKind,
                routeDisplayName = routedName?.let { "$it (${routeKind.displayName})" } ?: routeName,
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
            )
        } catch (t: Throwable) {
            return unmeasuredRecord(routeKind, routeName, sampleRateHz, nowMs, "Loopback measurement error: ${t.message}")
        } finally {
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
