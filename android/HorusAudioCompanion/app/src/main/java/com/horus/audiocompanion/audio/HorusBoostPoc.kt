package com.horus.audiocompanion.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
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

enum class PocVerdict { NOT_RUN, PASS, FAIL, UNKNOWN }

data class BoostPocResult(
    val verdict: PocVerdict = PocVerdict.NOT_RUN,
    val created: Boolean = false,
    val enabled: Boolean = false,
    val hasControl: Boolean = false,
    val requestedDb: Float = 0f,
    val baselineRmsDbfs: Float? = null,
    val boostedRmsDbfs: Float? = null,
    val measuredDeltaDb: Float? = null,
    val details: String = "Not run yet. Play HORUS test tone or a third-party app (YouTube/Spotify), then run POC.",
    val matrixRowTemplate: String = "",
)

/**
 * Debug-only Proof of Concept for STEP 1:
 * Tests whether normal-priority LoudnessEnhancer(0) audibly boosts session-0 output mix
 * on the physical device using Visualizer(0) RMS comparison.
 */
object HorusBoostPoc {
    fun runGlobalSessionZeroPoc(
        context: Context,
        playInternalTestTone: Boolean,
        requestedDb: Float = 6.0f,
    ): BoostPocResult {
        val tag = "HorusBoostPoc"
        var enhancer: LoudnessEnhancer? = null
        var visualizer: Visualizer? = null
        var testToneTrack: AudioTrack? = null
        var toneThread: Thread? = null
        val keepTone = AtomicBoolean(playInternalTestTone)

        try {
            if (playInternalTestTone) {
                val sr = 48000
                val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                testToneTrack = AudioTrack.Builder()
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
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(max(minBuf, 4096))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                testToneTrack.play()
                toneThread = Thread {
                    val buf = ShortArray(1024)
                    var phase = 0
                    while (keepTone.get()) {
                        for (i in buf.indices) {
                            buf[i] = (3276.0 * sin(2.0 * PI * 440.0 * (phase + i) / sr)).toInt().toShort()
                        }
                        phase += buf.size
                        runCatching { testToneTrack.write(buf, 0, buf.size) }
                    }
                }.apply { start() }
                Thread.sleep(200)
            }

            // 1. Create LoudnessEnhancer(0) at normal priority (never Integer.MAX_VALUE)
            enhancer = LoudnessEnhancer(0)
            val hasControl = enhancer.hasControl()
            HorusLog.log(tag, "Created LoudnessEnhancer(0): hasControl=$hasControl")

            val hasMicPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            if (!hasMicPerm) {
                // Still exercise +3 dB -> +6 dB API calls cleanly, then return UNKNOWN for listening check
                enhancer.setTargetGain(300)
                enhancer.enabled = true
                Thread.sleep(150)
                enhancer.setTargetGain((requestedDb * 100).toInt())
                val enabled = enhancer.enabled
                HorusLog.log(tag, "RECORD_AUDIO missing; applied +3dB/+${requestedDb}dB enabled=$enabled")
                val tpl = buildMatrixRow(requestedDb, null, "UNKNOWN (Manual listen required: no RECORD_AUDIO)")
                return BoostPocResult(
                    verdict = PocVerdict.UNKNOWN,
                    created = true,
                    enabled = enabled,
                    hasControl = hasControl,
                    requestedDb = requestedDb,
                    details = "LoudnessEnhancer(0) created (enabled=$enabled, hasControl=$hasControl). Grant RECORD_AUDIO for Visualizer(0) RMS measurement, or listen manually.",
                    matrixRowTemplate = tpl,
                )
            }

            // 2. Measure baseline RMS via Visualizer(0) with enhancer OFF
            visualizer = Visualizer(0).apply {
                captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
                scalingMode = Visualizer.SCALING_MODE_AS_PLAYED
                measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
                enabled = true
            }
            enhancer.enabled = false
            Thread.sleep(200)
            val baseDb = measureVisualizerRmsDbfs(visualizer)

            // 3. Apply +3 dB then +6 dB (requestedDb)
            enhancer.setTargetGain(300)
            enhancer.enabled = true
            Thread.sleep(150)
            enhancer.setTargetGain((requestedDb * 100).toInt())
            Thread.sleep(250)
            val isEnabled = enhancer.enabled
            val boostDb = measureVisualizerRmsDbfs(visualizer)

            if (baseDb == null || boostDb == null) {
                HorusLog.log(tag, "Visualizer(0) returned no waveform samples (base=$baseDb, boost=$boostDb)")
                return BoostPocResult(
                    verdict = PocVerdict.UNKNOWN,
                    created = true,
                    enabled = isEnabled,
                    hasControl = hasControl,
                    requestedDb = requestedDb,
                    details = "Visualizer(0) unavailable/silent on this ROM. Listen manually while toggling +${requestedDb} dB.",
                    matrixRowTemplate = buildMatrixRow(requestedDb, null, "UNKNOWN (Visualizer unavailable)"),
                )
            }

            val delta = boostDb - baseDb
            val passed = isEnabled && delta >= (requestedDb - 1.5f)
            val verdict = if (passed) PocVerdict.PASS else PocVerdict.FAIL
            HorusLog.log(tag, "POC $verdict: base=${"%.1f".format(baseDb)} dBFS, boost=${"%.1f".format(boostDb)} dBFS, delta=${"%.1f".format(delta)} dB")
            return BoostPocResult(
                verdict = verdict,
                created = true,
                enabled = isEnabled,
                hasControl = hasControl,
                requestedDb = requestedDb,
                baselineRmsDbfs = baseDb,
                boostedRmsDbfs = boostDb,
                measuredDeltaDb = delta,
                details = "Base=${"%.1f".format(baseDb)} dBFS -> Boost=${"%.1f".format(boostDb)} dBFS (Delta=${"%.1f".format(delta)} dB)",
                matrixRowTemplate = buildMatrixRow(requestedDb, delta, verdict.name),
            )
        } catch (t: Throwable) {
            HorusLog.log(tag, "POC Exception: ${t.javaClass.simpleName}: ${t.message}")
            return BoostPocResult(
                verdict = PocVerdict.FAIL,
                details = "Exception: ${t.javaClass.simpleName}: ${t.message}",
                matrixRowTemplate = buildMatrixRow(requestedDb, null, "FAIL (${t.javaClass.simpleName})"),
            )
        } finally {
            keepTone.set(false)
            runCatching { toneThread?.join(300) }
            runCatching { testToneTrack?.stop(); testToneTrack?.release() }
            runCatching { visualizer?.enabled = false; visualizer?.release() }
            runCatching { enhancer?.enabled = false; enhancer?.release() }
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
            Thread.sleep(30)
        }
        if (mbCount > 0) return (sumMb / mbCount).toFloat()
        if (samples == 0) return null
        val rms = sqrt(sumSq / samples).toFloat()
        return if (rms > 1e-5f) 20f * log10(rms) else -100f
    }

    private fun buildMatrixRow(requestedDb: Float, measuredDeltaDb: Float?, result: String): String {
        val meas = measuredDeltaDb?.let { "%.1f dB".format(it) } ?: ""
        return "| Android ${Build.VERSION.RELEASE} | ${Build.MANUFACTURER} | ${Build.MODEL} | <route> | <package> | +${"%.1f".format(requestedDb)} dB | $meas | LoudnessEnhancer(0) | $result |"
    }
}
