package com.horus.audiocompanion.audio.boost

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Visualizer
import android.os.Build
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.engine.HorusLog
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Uniquely identifies a device + OS + audio output route tuple so measured probe results
 * are NEVER reused across different headsets, speakers, or OS builds.
 */
data class DeviceRouteKey(
    val manufacturer: String,
    val model: String,
    val androidSdk: Int,
    val outputRoute: String,
) {
    val storageKey: String
        get() = listOf(
            manufacturer.trim().lowercase(),
            model.trim().lowercase(),
            "api$androidSdk",
            outputRoute.trim().lowercase(),
        ).joinToString("|")

    companion object {
        fun current(outputRoute: String): DeviceRouteKey = DeviceRouteKey(
            manufacturer = Build.MANUFACTURER.orEmpty().ifBlank { "unknown" },
            model = Build.MODEL.orEmpty().ifBlank { "unknown" },
            androidSdk = Build.VERSION.SDK_INT,
            outputRoute = outputRoute.ifBlank { "Phone Speaker" },
        )
    }
}

enum class ProbeMeasurementMethod {
    VISUALIZER_RMS,
    PCM_LOOPBACK,
    AUDIO_PLAYBACK_CAPTURE,
    NONE,
}

enum class EffectProbeVerdict {
    VERIFIED_MEASURED,
    CREATED_NO_MEASURED_DELTA,
    UNMEASURED_NO_PERMISSION,
    REFUSED,
    UNSUPPORTED,
    NOT_RUN,
}

data class SingleEffectProbeEvidence(
    val effectName: String,
    val sessionId: Int,
    val created: Boolean,
    val hasControl: Boolean,
    val enabledReported: Boolean,
    val requestedGainDb: Float,
    val baselineRmsDbfs: Float?,
    val boostedRmsDbfs: Float?,
    val measuredDeltaDb: Float?,
    val measurementMethod: ProbeMeasurementMethod,
    val verdict: EffectProbeVerdict,
    val detail: String,
) {
    val isMeasuredEffective: Boolean
        get() = verdict == EffectProbeVerdict.VERIFIED_MEASURED &&
            measuredDeltaDb != null &&
            measuredDeltaDb.isFinite() &&
            measuredDeltaDb >= TruthProbeEvaluator.MIN_MEASURED_DELTA_DB
}

data class DeviceTruthProbeRecord(
    val key: DeviceRouteKey,
    val probedAtMs: Long,
    val ownSessionLoudness: SingleEffectProbeEvidence,
    val globalSessionZeroLoudness: SingleEffectProbeEvidence,
    val dynamicsProcessing: SingleEffectProbeEvidence,
) {
    val ownSessionVerified: Boolean get() = ownSessionLoudness.isMeasuredEffective
    val sessionZeroVerified: Boolean get() = globalSessionZeroLoudness.isMeasuredEffective
    val dynamicsProcessingVerified: Boolean get() = dynamicsProcessing.isMeasuredEffective
}

/**
 * Pure JVM-testable truth evaluator for per-device AudioEffect probes.
 *
 * Non-negotiable honesty rule:
 * - `created == true`, `hasControl == true`, and `enabledReported == true` NEVER suffice to mark
 *   an effect verified. A real measured digital level increase >= [MIN_MEASURED_DELTA_DB] above
 *   the noise floor is mandatory.
 */
object TruthProbeEvaluator {
    const val PROBE_TARGET_GAIN_DB = 6.0f
    const val MIN_MEASURED_DELTA_DB = 1.5f
    const val MIN_VALID_SIGNAL_FLOOR_DBFS = -85.0f

    fun evaluateMeasurement(
        effectName: String,
        sessionId: Int,
        created: Boolean,
        hasControl: Boolean,
        enabledReported: Boolean,
        requestedGainDb: Float,
        baselineRmsDbfs: Float?,
        boostedRmsDbfs: Float?,
        method: ProbeMeasurementMethod,
        error: Throwable? = null,
    ): SingleEffectProbeEvidence {
        if (error != null) {
            val v = if (error is UnsupportedOperationException) {
                EffectProbeVerdict.UNSUPPORTED
            } else {
                EffectProbeVerdict.REFUSED
            }
            return SingleEffectProbeEvidence(
                effectName = effectName,
                sessionId = sessionId,
                created = false,
                hasControl = false,
                enabledReported = false,
                requestedGainDb = requestedGainDb,
                baselineRmsDbfs = null,
                boostedRmsDbfs = null,
                measuredDeltaDb = null,
                measurementMethod = ProbeMeasurementMethod.NONE,
                verdict = v,
                detail = "${error.javaClass.simpleName}: ${error.message ?: "Effect rejected by OS/OEM"}",
            )
        }

        if (!created) {
            return SingleEffectProbeEvidence(
                effectName = effectName,
                sessionId = sessionId,
                created = false,
                hasControl = false,
                enabledReported = false,
                requestedGainDb = requestedGainDb,
                baselineRmsDbfs = null,
                boostedRmsDbfs = null,
                measuredDeltaDb = null,
                measurementMethod = ProbeMeasurementMethod.NONE,
                verdict = EffectProbeVerdict.REFUSED,
                detail = "Effect instance could not be created",
            )
        }

        if (method == ProbeMeasurementMethod.NONE || baselineRmsDbfs == null || boostedRmsDbfs == null ||
            !baselineRmsDbfs.isFinite() || !boostedRmsDbfs.isFinite()
        ) {
            return SingleEffectProbeEvidence(
                effectName = effectName,
                sessionId = sessionId,
                created = true,
                hasControl = hasControl,
                enabledReported = enabledReported,
                requestedGainDb = requestedGainDb,
                baselineRmsDbfs = baselineRmsDbfs,
                boostedRmsDbfs = boostedRmsDbfs,
                measuredDeltaDb = null,
                measurementMethod = method,
                verdict = EffectProbeVerdict.UNMEASURED_NO_PERMISSION,
                detail = "Constructed (hasControl=$hasControl, enabled=$enabledReported) but digital delta was NOT measured (grant RECORD_AUDIO for Visualizer RMS check)",
            )
        }

        if (baselineRmsDbfs <= MIN_VALID_SIGNAL_FLOOR_DBFS && boostedRmsDbfs <= MIN_VALID_SIGNAL_FLOOR_DBFS) {
            return SingleEffectProbeEvidence(
                effectName = effectName,
                sessionId = sessionId,
                created = true,
                hasControl = hasControl,
                enabledReported = enabledReported,
                requestedGainDb = requestedGainDb,
                baselineRmsDbfs = baselineRmsDbfs,
                boostedRmsDbfs = boostedRmsDbfs,
                measuredDeltaDb = 0.0f,
                measurementMethod = method,
                verdict = EffectProbeVerdict.CREATED_NO_MEASURED_DELTA,
                detail = "Visualizer captured silence (base=${"%.1f".format(baselineRmsDbfs)} dBFS); cannot verify boost",
            )
        }

        val deltaDb = boostedRmsDbfs - baselineRmsDbfs
        val verified = enabledReported && deltaDb >= MIN_MEASURED_DELTA_DB
        val verdict = if (verified) {
            EffectProbeVerdict.VERIFIED_MEASURED
        } else {
            EffectProbeVerdict.CREATED_NO_MEASURED_DELTA
        }
        val detail = if (verified) {
            "Verified via ${method.name}: base=${"%.1f".format(baselineRmsDbfs)} -> boost=${"%.1f".format(boostedRmsDbfs)} dBFS (delta=+${"%.2f".format(deltaDb)} dB for +${"%.1f".format(requestedGainDb)} dB req)"
        } else {
            "No verified gain (hasControl=$hasControl, enabled=$enabledReported, measured delta=${"%.2f".format(deltaDb)} dB < +${"%.1f".format(MIN_MEASURED_DELTA_DB)} dB threshold)"
        }
        return SingleEffectProbeEvidence(
            effectName = effectName,
            sessionId = sessionId,
            created = true,
            hasControl = hasControl,
            enabledReported = enabledReported,
            requestedGainDb = requestedGainDb,
            baselineRmsDbfs = baselineRmsDbfs,
            boostedRmsDbfs = boostedRmsDbfs,
            measuredDeltaDb = deltaDb,
            measurementMethod = method,
            verdict = verdict,
            detail = detail,
        )
    }

    /**
     * Gate for opt-in experimental Session-0 global mix:
     * Allowed ONLY when:
     *  1) User explicitly opted in (`userOptedIn == true`),
     *  2) A probe record exists for the EXACT current `(manufacturer, model, androidSdk, outputRoute)`, AND
     *  3) `globalSessionZeroLoudness` measured a real digital RMS delta >= [MIN_MEASURED_DELTA_DB].
     */
    fun isSessionZeroPermitted(
        record: DeviceTruthProbeRecord?,
        currentKey: DeviceRouteKey,
        userOptedIn: Boolean,
    ): Pair<Boolean, String> {
        if (!userOptedIn) {
            return false to "Opt-in Session-0 global mix is disabled by user"
        }
        if (record == null) {
            return false to "No per-device Truth Probe recorded yet for ${currentKey.outputRoute}; run Truth Probe first"
        }
        if (record.key.storageKey != currentKey.storageKey) {
            return false to "Route or device changed (probed '${record.key.outputRoute}', active '${currentKey.outputRoute}'); re-probe required"
        }
        if (!record.sessionZeroVerified) {
            return false to "Truth Probe did NOT measure real Session-0 gain on '${currentKey.outputRoute}' (${record.globalSessionZeroLoudness.verdict.name}: ${record.globalSessionZeroLoudness.detail})"
        }
        val delta = record.globalSessionZeroLoudness.measuredDeltaDb ?: 0f
        return true to "Verified opt-in Session-0 on '${currentKey.outputRoute}' (measured +${"%.2f".format(delta)} dB via ${record.globalSessionZeroLoudness.measurementMethod.name})"
    }
}

/**
 * Pure Kotlin serializer (no Android JSON dependency) so probe persistence works identically
 * in JVM unit tests and Android DataStore.
 */
object DeviceTruthProbeSerializer {
    private const val FIELD_SEP = "\u001F"
    private const val RECORD_SEP = "\u001E"

    fun encodeAll(records: Map<String, DeviceTruthProbeRecord>): String {
        return records.values.joinToString(RECORD_SEP) { rec ->
            listOf(
                sanitize(rec.key.manufacturer),
                sanitize(rec.key.model),
                rec.key.androidSdk.toString(),
                sanitize(rec.key.outputRoute),
                rec.probedAtMs.toString(),
                encodeEvidence(rec.ownSessionLoudness),
                encodeEvidence(rec.globalSessionZeroLoudness),
                encodeEvidence(rec.dynamicsProcessing),
            ).joinToString(FIELD_SEP)
        }
    }

    fun decodeAll(raw: String?): Map<String, DeviceTruthProbeRecord> {
        if (raw.isNullOrBlank()) return emptyMap()
        val map = linkedMapOf<String, DeviceTruthProbeRecord>()
        raw.split(RECORD_SEP).forEach { line ->
            if (line.isBlank()) return@forEach
            val parts = line.split(FIELD_SEP)
            if (parts.size < 38) return@forEach
            val key = DeviceRouteKey(
                manufacturer = parts[0],
                model = parts[1],
                androidSdk = parts[2].toIntOrNull() ?: return@forEach,
                outputRoute = parts[3],
            )
            val probedAt = parts[4].toLongOrNull() ?: 0L
            val own = decodeEvidence(parts, 5) ?: return@forEach
            val global = decodeEvidence(parts, 16) ?: return@forEach
            val dp = decodeEvidence(parts, 27) ?: return@forEach
            map[key.storageKey] = DeviceTruthProbeRecord(
                key = key,
                probedAtMs = probedAt,
                ownSessionLoudness = own,
                globalSessionZeroLoudness = global,
                dynamicsProcessing = dp,
            )
        }
        return map
    }

    private fun encodeEvidence(e: SingleEffectProbeEvidence): String = listOf(
        sanitize(e.effectName),
        e.sessionId.toString(),
        e.created.toString(),
        e.hasControl.toString(),
        e.enabledReported.toString(),
        e.requestedGainDb.toString(),
        e.baselineRmsDbfs?.toString().orEmpty(),
        e.boostedRmsDbfs?.toString().orEmpty(),
        e.measuredDeltaDb?.toString().orEmpty(),
        e.measurementMethod.name,
        e.verdict.name,
    ).joinToString(FIELD_SEP)

    private fun decodeEvidence(parts: List<String>, offset: Int): SingleEffectProbeEvidence? {
        if (offset + 10 >= parts.size) return null
        val method = runCatching { ProbeMeasurementMethod.valueOf(parts[offset + 9]) }.getOrDefault(ProbeMeasurementMethod.NONE)
        val verdict = runCatching { EffectProbeVerdict.valueOf(parts[offset + 10]) }.getOrDefault(EffectProbeVerdict.NOT_RUN)
        val base = parts[offset + 6].toFloatOrNull()
        val boost = parts[offset + 7].toFloatOrNull()
        val delta = parts[offset + 8].toFloatOrNull()
        return SingleEffectProbeEvidence(
            effectName = parts[offset],
            sessionId = parts[offset + 1].toIntOrNull() ?: -1,
            created = parts[offset + 2].toBoolean(),
            hasControl = parts[offset + 3].toBoolean(),
            enabledReported = parts[offset + 4].toBoolean(),
            requestedGainDb = parts[offset + 5].toFloatOrNull() ?: TruthProbeEvaluator.PROBE_TARGET_GAIN_DB,
            baselineRmsDbfs = base,
            boostedRmsDbfs = boost,
            measuredDeltaDb = delta,
            measurementMethod = method,
            verdict = verdict,
            detail = "Restored from persisted probe (${verdict.name}, delta=${delta?.let { "%.2f dB".format(it) } ?: "N/A"})",
        )
    }

    private fun sanitize(s: String): String =
        s.replace(FIELD_SEP, " ").replace(RECORD_SEP, " ").replace("\n", " ").replace("\r", " ")
}

/**
 * On-device Per-Device Truth Probe runner:
 * Plays a safe low-level (-30 dBFS) 997 Hz sine on an owned AudioTrack and measures actual
 * Visualizer RMS delta (OFF vs +6 dB) for:
 *  (a) LoudnessEnhancer on HORUS own session,
 *  (b) LoudnessEnhancer(0) global output mix,
 *  (c) DynamicsProcessing (API 28+) on HORUS own session.
 */
object HorusDeviceTruthProbeRunner {
    private const val TAG = "HorusTruthProbe"

    fun runForCurrentRoute(
        context: Context,
        outputRoute: String,
        targetGainDb: Float = TruthProbeEvaluator.PROBE_TARGET_GAIN_DB,
    ): DeviceTruthProbeRecord {
        val key = DeviceRouteKey.current(outputRoute)
        val hasRecordPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        val sr = 48000
        // Use stereo + >=250ms buffer so Android AudioPolicyManager routes the probe AudioTrack
        // onto the DEEP_BUFFER media output mixer (e.g. AudioOut_15) — the exact same mixer thread
        // where YouTube/Spotify/Chrome and Session-0 LoudnessEnhancer(0) attach on Xiaomi HyperOS.
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val deepBufBytes = max(minBuf, sr * 4 / 4) // 250 ms stereo 16-bit PCM = 48,000 bytes
        var track: AudioTrack? = null
        var toneThread: Thread? = null
        val keepPlaying = AtomicBoolean(true)

        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build(),
                )
                .setBufferSizeInBytes(deepBufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            val ownSessionId = track.audioSessionId
            track.play()

            // Safe low-level -20 dBFS 997 Hz stereo sine (amplitude ~ 0.10 * 32767 = 3276)
            toneThread = Thread({
                val buf = ShortArray(2048)
                var phase = 0
                val amp = 3276.0
                while (keepPlaying.get()) {
                    var idx = 0
                    while (idx < buf.size) {
                        val s = (amp * sin(2.0 * PI * 997.0 * phase / sr)).toInt().toShort()
                        buf[idx++] = s
                        buf[idx++] = s
                        phase++
                    }
                    runCatching { track.write(buf, 0, buf.size) }
                }
            }, "HorusTruthProbeTone").apply { start() }
            Thread.sleep(240)

            val ownEvidence = probeLoudnessEnhancer(
                effectName = "LoudnessEnhancer(ownSession)",
                sessionId = ownSessionId,
                targetGainDb = targetGainDb,
                hasRecordPerm = hasRecordPerm,
            )
            val globalEvidence = probeLoudnessEnhancer(
                effectName = "LoudnessEnhancer(0)",
                sessionId = 0,
                targetGainDb = targetGainDb,
                hasRecordPerm = hasRecordPerm,
            )
            val dpEvidence = probeDynamicsProcessing(
                sessionId = ownSessionId,
                targetGainDb = targetGainDb,
                hasRecordPerm = hasRecordPerm,
            )

            HorusLog.log(
                TAG,
                "Probe[${key.storageKey}]: own=${ownEvidence.verdict}(${ownEvidence.measuredDeltaDb}) " +
                    "s0=${globalEvidence.verdict}(${globalEvidence.measuredDeltaDb}) " +
                    "dp=${dpEvidence.verdict}(${dpEvidence.measuredDeltaDb})",
            )

            return DeviceTruthProbeRecord(
                key = key,
                probedAtMs = System.currentTimeMillis(),
                ownSessionLoudness = ownEvidence,
                globalSessionZeroLoudness = globalEvidence,
                dynamicsProcessing = dpEvidence,
            )
        } catch (t: Throwable) {
            val errEvidence = TruthProbeEvaluator.evaluateMeasurement(
                effectName = "TruthProbeRunner",
                sessionId = -1,
                created = false,
                hasControl = false,
                enabledReported = false,
                requestedGainDb = targetGainDb,
                baselineRmsDbfs = null,
                boostedRmsDbfs = null,
                method = ProbeMeasurementMethod.NONE,
                error = t,
            )
            return DeviceTruthProbeRecord(
                key = key,
                probedAtMs = System.currentTimeMillis(),
                ownSessionLoudness = errEvidence.copy(effectName = "LoudnessEnhancer(ownSession)"),
                globalSessionZeroLoudness = errEvidence.copy(effectName = "LoudnessEnhancer(0)"),
                dynamicsProcessing = errEvidence.copy(effectName = "DynamicsProcessing(ownSession)"),
            )
        } finally {
            keepPlaying.set(false)
            runCatching { toneThread?.join(300) }
            runCatching { track?.stop(); track?.release() }
        }
    }

    private fun probeLoudnessEnhancer(
        effectName: String,
        sessionId: Int,
        targetGainDb: Float,
        hasRecordPerm: Boolean,
    ): SingleEffectProbeEvidence {
        var le: LoudnessEnhancer? = null
        var vis: Visualizer? = null
        return try {
            le = LoudnessEnhancer(sessionId)
            val hasControl = le.hasControl()
            if (!hasRecordPerm) {
                le.setTargetGain((targetGainDb * 100f).toInt())
                le.enabled = true
                val enabled = le.enabled
                return TruthProbeEvaluator.evaluateMeasurement(
                    effectName = effectName,
                    sessionId = sessionId,
                    created = true,
                    hasControl = hasControl,
                    enabledReported = enabled,
                    requestedGainDb = targetGainDb,
                    baselineRmsDbfs = null,
                    boostedRmsDbfs = null,
                    method = ProbeMeasurementMethod.NONE,
                )
            }
            vis = Visualizer(sessionId).apply {
                captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
                scalingMode = Visualizer.SCALING_MODE_AS_PLAYED
                measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
                enabled = true
            }
            le.enabled = false
            Thread.sleep(140)
            val baseDb = measureVisualizerRmsDbfs(vis)

            le.setTargetGain((targetGainDb * 100f).toInt())
            le.enabled = true
            Thread.sleep(180)
            val enabled = le.enabled
            val boostDb = measureVisualizerRmsDbfs(vis)

            TruthProbeEvaluator.evaluateMeasurement(
                effectName = effectName,
                sessionId = sessionId,
                created = true,
                hasControl = hasControl,
                enabledReported = enabled,
                requestedGainDb = targetGainDb,
                baselineRmsDbfs = baseDb,
                boostedRmsDbfs = boostDb,
                method = ProbeMeasurementMethod.VISUALIZER_RMS,
            )
        } catch (t: Throwable) {
            TruthProbeEvaluator.evaluateMeasurement(
                effectName = effectName,
                sessionId = sessionId,
                created = false,
                hasControl = false,
                enabledReported = false,
                requestedGainDb = targetGainDb,
                baselineRmsDbfs = null,
                boostedRmsDbfs = null,
                method = ProbeMeasurementMethod.NONE,
                error = t,
            )
        } finally {
            runCatching { vis?.enabled = false; vis?.release() }
            runCatching { le?.enabled = false; le?.release() }
        }
    }

    private fun probeDynamicsProcessing(
        sessionId: Int,
        targetGainDb: Float,
        hasRecordPerm: Boolean,
    ): SingleEffectProbeEvidence {
        val effectName = "DynamicsProcessing(ownSession)"
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return TruthProbeEvaluator.evaluateMeasurement(
                effectName = effectName,
                sessionId = sessionId,
                created = false,
                hasControl = false,
                enabledReported = false,
                requestedGainDb = targetGainDb,
                baselineRmsDbfs = null,
                boostedRmsDbfs = null,
                method = ProbeMeasurementMethod.NONE,
                error = UnsupportedOperationException("DynamicsProcessing requires Android 9 (API 28)+"),
            )
        }
        var dp: DynamicsProcessing? = null
        var vis: Visualizer? = null
        return try {
            val cfg = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                1,
                false,
                0,
                false,
                0,
                false,
                0,
                true,
            ).build()
            dp = DynamicsProcessing(0, sessionId, cfg)
            val hasControl = dp.hasControl()
            if (!hasRecordPerm) {
                dp.setInputGainAllChannelsTo(targetGainDb)
                dp.enabled = true
                val enabled = dp.enabled
                return TruthProbeEvaluator.evaluateMeasurement(
                    effectName = effectName,
                    sessionId = sessionId,
                    created = true,
                    hasControl = hasControl,
                    enabledReported = enabled,
                    requestedGainDb = targetGainDb,
                    baselineRmsDbfs = null,
                    boostedRmsDbfs = null,
                    method = ProbeMeasurementMethod.NONE,
                )
            }
            vis = Visualizer(sessionId).apply {
                captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
                scalingMode = Visualizer.SCALING_MODE_AS_PLAYED
                measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
                enabled = true
            }
            dp.setInputGainAllChannelsTo(0.0f)
            dp.enabled = false
            Thread.sleep(140)
            val baseDb = measureVisualizerRmsDbfs(vis)

            dp.setInputGainAllChannelsTo(targetGainDb)
            dp.enabled = true
            Thread.sleep(180)
            val enabled = dp.enabled
            val boostDb = measureVisualizerRmsDbfs(vis)

            TruthProbeEvaluator.evaluateMeasurement(
                effectName = effectName,
                sessionId = sessionId,
                created = true,
                hasControl = hasControl,
                enabledReported = enabled,
                requestedGainDb = targetGainDb,
                baselineRmsDbfs = baseDb,
                boostedRmsDbfs = boostDb,
                method = ProbeMeasurementMethod.VISUALIZER_RMS,
            )
        } catch (t: Throwable) {
            TruthProbeEvaluator.evaluateMeasurement(
                effectName = effectName,
                sessionId = sessionId,
                created = false,
                hasControl = false,
                enabledReported = false,
                requestedGainDb = targetGainDb,
                baselineRmsDbfs = null,
                boostedRmsDbfs = null,
                method = ProbeMeasurementMethod.NONE,
                error = t,
            )
        } finally {
            runCatching { vis?.enabled = false; vis?.release() }
            runCatching { dp?.enabled = false; dp?.release() }
        }
    }

    private fun measureVisualizerRmsDbfs(vis: Visualizer): Float? {
        val peakRms = Visualizer.MeasurementPeakRms()
        var sumMb = 0.0
        var mbCount = 0
        val wave = ByteArray(vis.captureSize)
        var sumSq = 0.0
        var samples = 0
        repeat(6) {
            if (vis.getMeasurementPeakRms(peakRms) == Visualizer.SUCCESS && peakRms.mRms > -9600) {
                sumMb += peakRms.mRms / 100.0
                mbCount++
            }
            if (vis.getWaveForm(wave) == Visualizer.SUCCESS) {
                for (b in wave) {
                    val norm = ((b.toInt() and 0xFF) - 128) / 128.0
                    sumSq += norm * norm
                    samples++
                }
            }
            Thread.sleep(25)
        }
        if (mbCount > 0) return (sumMb / mbCount).toFloat()
        if (samples == 0) return null
        val rms = sqrt(sumSq / samples).toFloat()
        return if (rms > 1e-5f) 20f * log10(rms) else -100f
    }
}
