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

enum class TruthProbeFailureReason {
    NONE,
    EFFECT_NOT_ATTACHED_TO_OUTPUT_THREAD,
    OFFLOAD_OR_DIRECT_OUTPUT,
    EFFECT_CREATION_FAILED,
    DELTA_BELOW_THRESHOLD,
    NO_AUDIO_PLAYING,
    PERMISSION_RECORD_AUDIO_MISSING,
    CONSENT_REQUIRED,
    ROUTE_CHANGED_RECALIBRATING,
}

data class SessionZeroStackingPoint(
    val label: String,
    val requestedGainDb: Float,
    val created: Boolean,
    val enabledReported: Boolean,
    val hasControl: Boolean,
    val baselineRmsDbfs: Float?,
    val boostedRmsDbfs: Float?,
    val measuredDeltaDb: Float?,
    val peakDbfs: Float?,
    val estimatedLimiterGrDb: Float?,
    val clippingDetected: Boolean,
    val detail: String,
)

data class SessionZeroStackingProbeResult(
    val routeKey: DeviceRouteKey,
    val probedAtMs: Long,
    val points: List<SessionZeroStackingPoint>,
    val safeToRaiseAbove12Db: Boolean,
    val summary: String,
)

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
    val failureReason: TruthProbeFailureReason = TruthProbeFailureReason.NONE,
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
    const val MAX_PROBE_AGE_MS = 7L * 24L * 60L * 60L * 1000L

    fun isRecordFresh(
        record: DeviceTruthProbeRecord?,
        currentKey: DeviceRouteKey,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = MAX_PROBE_AGE_MS,
    ): Boolean {
        if (record == null) return false
        if (record.key.storageKey != currentKey.storageKey) return false
        val ageMs = nowMs - record.probedAtMs
        return ageMs in 0L..maxAgeMs
    }

    /**
     * Determines whether an automatic calibration pass should run for [currentKey].
     * Prevents stale failed probes (e.g. saved before RECORD_AUDIO was granted, or while
     * media was silent) from blocking Session-0 recovery for 7 days.
     */
    fun shouldReprobe(
        record: DeviceTruthProbeRecord?,
        currentKey: DeviceRouteKey,
        hasRecordAudioPermission: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = MAX_PROBE_AGE_MS,
        forceOnExplicitRequest: Boolean = false,
    ): Boolean {
        if (!isRecordFresh(record, currentKey, nowMs, maxAgeMs)) return true
        val rec = record!!
        if (forceOnExplicitRequest && !rec.sessionZeroVerified) return true
        val reason = rec.globalSessionZeroLoudness.failureReason
        if (reason == TruthProbeFailureReason.PERMISSION_RECORD_AUDIO_MISSING && hasRecordAudioPermission) {
            return true
        }
        if (reason == TruthProbeFailureReason.NO_AUDIO_PLAYING ||
            reason == TruthProbeFailureReason.ROUTE_CHANGED_RECALIBRATING
        ) {
            return true
        }
        return false
    }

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
            val fr = if (error is UnsupportedOperationException) {
                TruthProbeFailureReason.OFFLOAD_OR_DIRECT_OUTPUT
            } else {
                TruthProbeFailureReason.EFFECT_CREATION_FAILED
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
                failureReason = fr,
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
                failureReason = TruthProbeFailureReason.EFFECT_CREATION_FAILED,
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
                failureReason = TruthProbeFailureReason.PERMISSION_RECORD_AUDIO_MISSING,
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
                failureReason = TruthProbeFailureReason.NO_AUDIO_PLAYING,
            )
        }

        val deltaDb = boostedRmsDbfs - baselineRmsDbfs
        val verified = enabledReported && deltaDb >= MIN_MEASURED_DELTA_DB
        val verdict = if (verified) {
            EffectProbeVerdict.VERIFIED_MEASURED
        } else {
            EffectProbeVerdict.CREATED_NO_MEASURED_DELTA
        }
        val fr = when {
            verified -> TruthProbeFailureReason.NONE
            !enabledReported || !hasControl -> TruthProbeFailureReason.EFFECT_NOT_ATTACHED_TO_OUTPUT_THREAD
            else -> TruthProbeFailureReason.DELTA_BELOW_THRESHOLD
        }
        val detail = if (verified) {
            "Verified via ${method.name}: base=${"%.1f".format(baselineRmsDbfs)} -> boost=${"%.1f".format(boostedRmsDbfs)} dBFS (delta=+${"%.2f".format(deltaDb)} dB for +${"%.1f".format(requestedGainDb)} dB req)"
        } else {
            "No verified gain (${fr.name}: hasControl=$hasControl, enabled=$enabledReported, measured delta=${"%.2f".format(deltaDb)} dB < +${"%.1f".format(MIN_MEASURED_DELTA_DB)} dB threshold)"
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
            failureReason = fr,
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
        "${e.verdict.name}:${e.failureReason.name}",
    ).joinToString(FIELD_SEP)

    private fun decodeEvidence(parts: List<String>, offset: Int): SingleEffectProbeEvidence? {
        if (offset + 10 >= parts.size) return null
        val method = runCatching { ProbeMeasurementMethod.valueOf(parts[offset + 9]) }.getOrDefault(ProbeMeasurementMethod.NONE)
        val rawVerdictToken = parts[offset + 10]
        val verdictParts = rawVerdictToken.split(":")
        val verdict = runCatching { EffectProbeVerdict.valueOf(verdictParts[0]) }.getOrDefault(EffectProbeVerdict.NOT_RUN)
        val failureReason = verdictParts.getOrNull(1)
            ?.let { runCatching { TruthProbeFailureReason.valueOf(it) }.getOrNull() }
            ?: when (verdict) {
                EffectProbeVerdict.VERIFIED_MEASURED -> TruthProbeFailureReason.NONE
                EffectProbeVerdict.UNMEASURED_NO_PERMISSION -> TruthProbeFailureReason.PERMISSION_RECORD_AUDIO_MISSING
                EffectProbeVerdict.CREATED_NO_MEASURED_DELTA -> TruthProbeFailureReason.DELTA_BELOW_THRESHOLD
                EffectProbeVerdict.UNSUPPORTED -> TruthProbeFailureReason.OFFLOAD_OR_DIRECT_OUTPUT
                EffectProbeVerdict.REFUSED -> TruthProbeFailureReason.EFFECT_CREATION_FAILED
                EffectProbeVerdict.NOT_RUN -> TruthProbeFailureReason.NONE
            }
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
            detail = "Restored from persisted probe (${verdict.name}, reason=${failureReason.name}, delta=${delta?.let { "%.2f dB".format(it) } ?: "N/A"})",
            failureReason = failureReason,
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

    /**
     * WP1.6 — Stacking Test on Session 0:
     * Measures (1) LoudnessEnhancer(0) at +6/+12 dB, (2) DynamicsProcessing(0) at +6/+12 dB with
     * limiter enabled, and (3) LoudnessEnhancer(0) + DynamicsProcessing(0) stacked (+6/+6 dB),
     * capturing RMS delta, peak dBFS, estimated limiter GR, and clipping on the DEEP_BUFFER route.
     */
    fun runSessionZeroStackingProbe(
        context: Context,
        outputRoute: String,
    ): SessionZeroStackingProbeResult {
        val key = DeviceRouteKey.current(outputRoute)
        val nowMs = System.currentTimeMillis()
        val hasRecordPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasRecordPerm) {
            return SessionZeroStackingProbeResult(
                routeKey = key,
                probedAtMs = nowMs,
                points = emptyList(),
                safeToRaiseAbove12Db = false,
                summary = "PERMISSION_RECORD_AUDIO_MISSING: cannot measure Session-0 stacking without Visualizer RMS/peak",
            )
        }

        val sr = 48000
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val deepBufBytes = max(minBuf, sr * 4 / 4)
        var track: AudioTrack? = null
        var toneThread: Thread? = null
        val keepPlaying = AtomicBoolean(true)
        val points = mutableListOf<SessionZeroStackingPoint>()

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
            track.play()
            toneThread = Thread({
                val buf = ShortArray(2048)
                var phase = 0
                val amp = 3276.0 // -20 dBFS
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
            }, "HorusStackProbeTone").apply { start() }
            Thread.sleep(240)

            var vis: Visualizer? = null
            try {
                vis = Visualizer(0).apply {
                    captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
                    scalingMode = Visualizer.SCALING_MODE_AS_PLAYED
                    measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
                    enabled = true
                }
                Thread.sleep(160)
                val (baseRms, _) = measureVisualizerRmsAndPeak(vis)

                // 1) LoudnessEnhancer(0) alone at +6 and +12 dB
                var le: LoudnessEnhancer? = null
                try {
                    le = LoudnessEnhancer(0)
                    for (g in listOf(6.0f, 12.0f)) {
                        le.setTargetGain((g * 100f).toInt())
                        le.enabled = true
                        Thread.sleep(200)
                        val (rms, pk) = measureVisualizerRmsAndPeak(vis)
                        points += buildStackingPoint("LE(0) +${g.toInt()}dB", g, true, le.enabled, le.hasControl(), baseRms, rms, pk)
                    }
                } catch (t: Throwable) {
                    points += failedStackingPoint("LE(0)", 12.0f, t)
                } finally {
                    runCatching { le?.enabled = false; le?.release() }
                }

                // 2) DynamicsProcessing(0) alone at +6 and +12 dB (limiter enabled at -1.0 dB threshold)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    var dp: DynamicsProcessing? = null
                    try {
                        val cfg = DynamicsProcessing.Config.Builder(
                            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                            2,
                            false,
                            0,
                            false,
                            0,
                            false,
                            0,
                            true,
                        ).build()
                        dp = DynamicsProcessing(0, 0, cfg)
                        val lim = DynamicsProcessing.Limiter(true, true, 0, 1.0f, 50.0f, 10.0f, -1.0f, 0.0f)
                        dp.setLimiterAllChannelsTo(lim)
                        for (g in listOf(6.0f, 12.0f)) {
                            dp.setInputGainAllChannelsTo(g)
                            dp.enabled = true
                            Thread.sleep(200)
                            val (rms, pk) = measureVisualizerRmsAndPeak(vis)
                            points += buildStackingPoint("DP(0) +${g.toInt()}dB", g, true, dp.enabled, dp.hasControl(), baseRms, rms, pk)
                        }
                    } catch (t: Throwable) {
                        points += failedStackingPoint("DP(0)", 12.0f, t)
                    } finally {
                        runCatching { dp?.enabled = false; dp?.release() }
                    }

                    // 3) Stacked LE(0) + DP(0) (+6 dB + +6 dB = +12 dB total; +12 dB + +6 dB = +18 dB total)
                    var leS: LoudnessEnhancer? = null
                    var dpS: DynamicsProcessing? = null
                    try {
                        leS = LoudnessEnhancer(0)
                        val cfg = DynamicsProcessing.Config.Builder(
                            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                            2,
                            false,
                            0,
                            false,
                            0,
                            false,
                            0,
                            true,
                        ).build()
                        dpS = DynamicsProcessing(0, 0, cfg)
                        val lim = DynamicsProcessing.Limiter(true, true, 0, 1.0f, 50.0f, 10.0f, -1.0f, 0.0f)
                        dpS.setLimiterAllChannelsTo(lim)

                        for ((leDb, dpDb) in listOf(6.0f to 6.0f, 12.0f to 6.0f)) {
                            leS.setTargetGain((leDb * 100f).toInt())
                            leS.enabled = true
                            dpS.setInputGainAllChannelsTo(dpDb)
                            dpS.enabled = true
                            Thread.sleep(220)
                            val (rms, pk) = measureVisualizerRmsAndPeak(vis)
                            val reqTotal = leDb + dpDb
                            points += buildStackingPoint(
                                "LE(0)+DP(0) +${leDb.toInt()}+${dpDb.toInt()}dB",
                                reqTotal,
                                true,
                                leS.enabled && dpS.enabled,
                                leS.hasControl() && dpS.hasControl(),
                                baseRms,
                                rms,
                                pk,
                            )
                        }
                    } catch (t: Throwable) {
                        points += failedStackingPoint("LE(0)+DP(0)", 18.0f, t)
                    } finally {
                        runCatching { dpS?.enabled = false; dpS?.release() }
                        runCatching { leS?.enabled = false; leS?.release() }
                    }
                }
            } finally {
                runCatching { vis?.enabled = false; vis?.release() }
            }
        } catch (t: Throwable) {
            points += failedStackingPoint("StackingRunner", 0.0f, t)
        } finally {
            keepPlaying.set(false)
            runCatching { toneThread?.join(300) }
            runCatching { track?.stop(); track?.release() }
        }

        val bestClipFree = points
            .filter { it.created && it.enabledReported && !it.clippingDetected && (it.measuredDeltaDb ?: 0f) > 12.0f }
            .maxByOrNull { it.measuredDeltaDb ?: 0f }
        val safeRaise = bestClipFree != null
        val summary = if (safeRaise) {
            "Clip-free gain > +12 dB measured via ${bestClipFree!!.label} (delta=+${"%.2f".format(bestClipFree.measuredDeltaDb)} dB, peak=${"%.2f".format(bestClipFree.peakDbfs ?: -100f)} dBFS)"
        } else {
            "Default external Session-0 cap remains +12.0 dB (no clip-free >12 dB verified stack on ${key.outputRoute})"
        }
        return SessionZeroStackingProbeResult(
            routeKey = key,
            probedAtMs = nowMs,
            points = points,
            safeToRaiseAbove12Db = safeRaise,
            summary = summary,
        )
    }

    private fun buildStackingPoint(
        label: String,
        requestedGainDb: Float,
        created: Boolean,
        enabled: Boolean,
        hasControl: Boolean,
        baseRms: Float?,
        boostRms: Float?,
        peakDbfs: Float?,
    ): SessionZeroStackingPoint {
        val delta = if (baseRms != null && boostRms != null) boostRms - baseRms else null
        val gr = if (delta != null) (requestedGainDb - delta).coerceAtLeast(0.0f) else null
        val clip = peakDbfs != null && peakDbfs >= -0.15f
        val detail = "req=+${"%.1f".format(requestedGainDb)}dB base=${baseRms?.let { "%.2f".format(it) } ?: "null"} boost=${boostRms?.let { "%.2f".format(it) } ?: "null"} delta=${delta?.let { "%.2f".format(it) } ?: "null"}dB peak=${peakDbfs?.let { "%.2f".format(it) } ?: "null"}dBFS gr=${gr?.let { "%.2f".format(it) } ?: "null"}dB clip=$clip"
        return SessionZeroStackingPoint(
            label = label,
            requestedGainDb = requestedGainDb,
            created = created,
            enabledReported = enabled,
            hasControl = hasControl,
            baselineRmsDbfs = baseRms,
            boostedRmsDbfs = boostRms,
            measuredDeltaDb = delta,
            peakDbfs = peakDbfs,
            estimatedLimiterGrDb = gr,
            clippingDetected = clip,
            detail = detail,
        )
    }

    private fun failedStackingPoint(label: String, reqDb: Float, t: Throwable) = SessionZeroStackingPoint(
        label = label,
        requestedGainDb = reqDb,
        created = false,
        enabledReported = false,
        hasControl = false,
        baselineRmsDbfs = null,
        boostedRmsDbfs = null,
        measuredDeltaDb = null,
        peakDbfs = null,
        estimatedLimiterGrDb = null,
        clippingDetected = false,
        detail = "${t.javaClass.simpleName}: ${t.message ?: "refused"}",
    )

    private fun measureVisualizerRmsAndPeak(vis: Visualizer): Pair<Float?, Float?> {
        val peakRms = Visualizer.MeasurementPeakRms()
        var sumRmsMb = 0.0
        var maxPeakMb = Int.MIN_VALUE
        var mbCount = 0
        val wave = ByteArray(vis.captureSize)
        var sumSq = 0.0
        var maxSample = 0.0
        var samples = 0
        repeat(6) {
            if (vis.getMeasurementPeakRms(peakRms) == Visualizer.SUCCESS && peakRms.mRms > -9600) {
                sumRmsMb += peakRms.mRms / 100.0
                if (peakRms.mPeak > maxPeakMb) maxPeakMb = peakRms.mPeak
                mbCount++
            }
            if (vis.getWaveForm(wave) == Visualizer.SUCCESS) {
                for (b in wave) {
                    val norm = ((b.toInt() and 0xFF) - 128) / 128.0
                    val a = kotlin.math.abs(norm)
                    if (a > maxSample) maxSample = a
                    sumSq += norm * norm
                    samples++
                }
            }
            Thread.sleep(25)
        }
        val rmsDbfs = when {
            mbCount > 0 -> (sumRmsMb / mbCount).toFloat()
            samples > 0 -> {
                val rms = sqrt(sumSq / samples).toFloat()
                if (rms > 1e-5f) 20f * log10(rms) else -100f
            }
            else -> null
        }
        val peakDbfs = when {
            mbCount > 0 && maxPeakMb > -9600 -> (maxPeakMb / 100.0).toFloat()
            samples > 0 -> if (maxSample > 1e-5) (20.0 * log10(maxSample)).toFloat() else -100f
            else -> null
        }
        return rmsDbfs to peakDbfs
    }

    private fun measureVisualizerRmsDbfs(vis: Visualizer): Float? =
        measureVisualizerRmsAndPeak(vis).first
}
