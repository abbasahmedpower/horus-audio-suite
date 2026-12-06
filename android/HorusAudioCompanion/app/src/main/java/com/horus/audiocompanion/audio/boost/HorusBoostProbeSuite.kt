package com.horus.audiocompanion.audio.boost

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.os.Build

enum class ProbeTierStatus {
    SUPPORTED,
    REFUSED,
    NO_EFFECT,
    PARTIAL,
    NEEDS_DEVICE,
}

data class BoostProbeTierResult(
    val tierId: String,
    val title: String,
    val status: ProbeTierStatus,
    val hasControl: Boolean,
    val measuredDeltaDb: Float?,
    val notes: String,
)

/**
 * M1 Boost Probe (T0..T5) for DiagnosticsScreen and BOOST_DEVICE_MATRIX.md.
 * Probes real OS capabilities without fabricating RMS deltas or hardware support.
 */
object HorusBoostProbeSuite {
    fun runProbe(context: Context): List<BoostProbeTierResult> {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val results = mutableListOf<BoostProbeTierResult>()

        // T0: STREAM_MUSIC volume range & fixed-volume check
        val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val isFixed = audioManager.isVolumeFixed
        results += BoostProbeTierResult(
            tierId = "T0",
            title = "AudioManager.STREAM_MUSIC",
            status = if (isFixed) ProbeTierStatus.REFUSED else ProbeTierStatus.SUPPORTED,
            hasControl = !isFixed,
            measuredDeltaDb = null,
            notes = "step=$currentVol/$maxVol, isVolumeFixed=$isFixed",
        )

        // T1: Global session-0 LoudnessEnhancer(0)
        results += probeLoudnessEnhancerZero()

        // T2: Global session-0 DynamicsProcessing (API 28+)
        results += probeDynamicsProcessingZero()

        // T3: Global session-0 Equalizer(0)
        results += probeEqualizerZero()

        // T4: Active playback configurations & session broadcast capability
        val activeConfigs = runCatching { audioManager.activePlaybackConfigurations.size }.getOrDefault(0)
        results += BoostProbeTierResult(
            tierId = "T4",
            title = "AudioPlaybackConfigurations + Session Broadcasts",
            status = ProbeTierStatus.PARTIAL,
            hasControl = true,
            measuredDeltaDb = null,
            notes = "activePlaybackConfigurations=$activeConfigs (session IDs only available for apps broadcasting ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)",
        )

        // T5: MediaProjection + AudioPlaybackCapture (API 29+)
        results += BoostProbeTierResult(
            tierId = "T5",
            title = "MediaProjection + AudioPlaybackCapture",
            status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ProbeTierStatus.PARTIAL else ProbeTierStatus.REFUSED,
            hasControl = false,
            measuredDeltaDb = null,
            notes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                "Opt-in only: requires user MediaProjection consent; DRM/opt-out apps are excluded."
            } else {
                "Requires Android 10 (API 29+)."
            },
        )

        return results
    }

    private fun probeLoudnessEnhancerZero(): BoostProbeTierResult {
        var le: LoudnessEnhancer? = null
        return try {
            le = LoudnessEnhancer(0)
            val ctrl = le.hasControl()
            le.setTargetGain(600)
            le.enabled = true
            BoostProbeTierResult(
                tierId = "T1",
                title = "LoudnessEnhancer(0) Global Mix",
                status = if (ctrl) ProbeTierStatus.SUPPORTED else ProbeTierStatus.REFUSED,
                hasControl = ctrl,
                measuredDeltaDb = null,
                notes = "Created LoudnessEnhancer(0), hasControl=$ctrl (run acoustic RMS check on device for dB delta).",
            )
        } catch (t: Throwable) {
            BoostProbeTierResult(
                tierId = "T1",
                title = "LoudnessEnhancer(0) Global Mix",
                status = ProbeTierStatus.REFUSED,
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
                title = "DynamicsProcessing(0, 0)",
                status = ProbeTierStatus.REFUSED,
                hasControl = false,
                measuredDeltaDb = null,
                notes = "Requires API 28+.",
            )
        }
        var dp: DynamicsProcessing? = null
        return try {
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
            val ctrl = dp.hasControl()
            BoostProbeTierResult(
                tierId = "T2",
                title = "DynamicsProcessing(0, 0) Limiter",
                status = if (ctrl) ProbeTierStatus.SUPPORTED else ProbeTierStatus.REFUSED,
                hasControl = ctrl,
                measuredDeltaDb = null,
                notes = "Created DynamicsProcessing(0, 0), hasControl=$ctrl.",
            )
        } catch (t: Throwable) {
            BoostProbeTierResult(
                tierId = "T2",
                title = "DynamicsProcessing(0, 0) Limiter",
                status = ProbeTierStatus.REFUSED,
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
                title = "Equalizer(0, 0)",
                status = if (ctrl) ProbeTierStatus.SUPPORTED else ProbeTierStatus.REFUSED,
                hasControl = ctrl,
                measuredDeltaDb = null,
                notes = "bands=${eq.numberOfBands}, hasControl=$ctrl.",
            )
        } catch (t: Throwable) {
            BoostProbeTierResult(
                tierId = "T3",
                title = "Equalizer(0, 0)",
                status = ProbeTierStatus.REFUSED,
                hasControl = false,
                measuredDeltaDb = null,
                notes = "${t.javaClass.simpleName}: ${t.message}",
            )
        } finally {
            runCatching { eq?.release() }
        }
    }

    fun toMarkdownMatrix(results: List<BoostProbeTierResult>): String = buildString {
        appendLine("| Tier | Mechanism | Status | hasControl | Measured Delta (dB) | Notes |")
        appendLine("|---|---|---|:---:|---:|---|")
        results.forEach { r ->
            val delta = r.measuredDeltaDb?.let { "${"%.1f".format(it)} dB" } ?: "NEEDS_DEVICE"
            appendLine("| ${r.tierId} | ${r.title} | ${r.status} | ${r.hasControl} | $delta | ${r.notes} |")
        }
    }
}
