package com.horus.audiocompanion.audio.dsp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.content.ContextCompat
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Three professional digital bass-shaping profiles (Section 6.2):
 * - DEEP_SUB: Extended sub-bass contour + 25-30 Hz subsonic protection.
 * - PUNCHY_KICK: Fast kick-transient attack (12-14 ms) + tight upper-bass focus.
 * - CLEAN_WARM: Smooth low-end warmth + stronger 250-400 Hz anti-mud dip preserving vocal clarity.
 */
enum class HorusBassMode(
    val shelfFreqHz: Float,
    val attackMs: Float,
    val antiMudMultiplier: Float,
    val bassLiftMultiplier: Float,
) {
    DEEP_SUB(85.0f, 16.0f, 0.9f, 1.05f),
    PUNCHY_KICK(115.0f, 12.0f, 1.0f, 1.00f),
    CLEAN_WARM(105.0f, 18.0f, 1.35f, 0.80f),
}

data class BassProcessingConfig(
    val enabled: Boolean = false,
    val mode: HorusBassMode = HorusBassMode.DEEP_SUB,
    val requestedStrength: Int = 0,
    val smartLimiterEnabled: Boolean = true,
) {
    val resolvedStrength: Int get() = if (enabled) requestedStrength.coerceIn(0, 1000) else 0
}

/**
 * Dedicated low-band Smart Bass Limiter (Section 6.3):
 * Controls excessive low-frequency peaks before the final 4x True-Peak Limiter so heavy bass
 * never starves headroom or causes harsh vocal ducking. Zero allocations per sample.
 */
class HorusSmartBassLimiter(
    private val sampleRateHz: Int = 48_000,
    private val thresholdLin: Float = 0.72f,
) {
    private var lowEnv = 0.0f
    private var lpL = 0.0f
    private var lpR = 0.0f

    @Volatile var lastGainReductionDb: Float = 0.0f
        private set

    fun reset() {
        lowEnv = 0.0f
        lpL = 0.0f
        lpR = 0.0f
        lastGainReductionDb = 0.0f
    }

    fun processStereoInterleavedInPlace(
        buffer: FloatArray,
        length: Int = buffer.size,
        enabled: Boolean = true,
    ) {
        if (!enabled || length < 2) {
            lastGainReductionDb = 0.0f
            return
        }
        val sr = sampleRateHz.coerceIn(16_000, 192_000).toDouble()
        val lpAlpha = (1.0 - exp(-2.0 * PI * 140.0 / sr)).toFloat()
        val atk = (1.0 - exp(-1.0 / (sr * 0.005))).toFloat()
        val rel = (1.0 - exp(-1.0 / (sr * 0.065))).toFloat()
        var maxGrDb = 0.0f
        var i = 0
        while (i + 1 < length) {
            val sL = if (buffer[i].isFinite()) buffer[i] else 0.0f
            val sR = if (buffer[i + 1].isFinite()) buffer[i + 1] else 0.0f

            // Split low-band (<140 Hz) from mid/high so vocals are never unnecessarily ducked
            lpL += (sL - lpL) * lpAlpha
            lpR += (sR - lpR) * lpAlpha
            val hiL = sL - lpL
            val hiR = sR - lpR

            val lowPeak = max(abs(lpL), abs(lpR))
            lowEnv += (lowPeak - lowEnv) * (if (lowPeak > lowEnv) atk else rel)

            var lowGain = 1.0f
            if (lowEnv > thresholdLin) {
                val excess = lowEnv / thresholdLin
                lowGain = (1.0f / (1.0f + (excess - 1.0f) * 2.5f)).coerceIn(0.25f, 1.0f)
                val grDb = (20.0 * kotlin.math.log10(lowGain.toDouble())).toFloat()
                if (grDb < maxGrDb) maxGrDb = grDb
            }
            buffer[i] = lpL * lowGain + hiL
            buffer[i + 1] = lpR * lowGain + hiR
            i += 2
        }
        lastGainReductionDb = maxGrDb
    }
}

enum class HorusHapticIntensity(val amplitudeScale: Float, val minCooldownMs: Long) {
    OFF(0.0f, 1000L),
    SOFT(0.35f, 180L),
    CLUB(0.65f, 130L),
    MAX(0.95f, 100L),
}

enum class HorusHapticRuntimeStatus {
    DISABLED,
    ACTIVE,
    UNAVAILABLE_PERMISSION_NOT_DECLARED,
    UNAVAILABLE_NO_VIBRATOR,
}

data class HapticKickEvent(
    val timestampMs: Long,
    val amplitude: Int,
    val durationMs: Long,
)

/**
 * Injectable haptic gateway so deterministic JVM unit tests can verify kick detection,
 * continuous-sine rejection, cooldown, and cancellation without Android Vibrator hardware.
 */
interface HapticEventGateway {
    val isPermissionDeclared: Boolean
    val hasVibratorHardware: Boolean
    fun emitPulse(event: HapticKickEvent): Boolean
    fun cancelAll()
}

/**
 * AndroidManifest-truthful gateway: because `android.permission.VIBRATE` is NOT declared in the
 * protected AndroidManifest.xml, this gateway honestly reports `UNAVAILABLE_PERMISSION_NOT_DECLARED`
 * and never calls `VibrationEffect` without permission.
 */
class ManifestTruthfulHapticGateway(
    override val isPermissionDeclared: Boolean = false,
    override val hasVibratorHardware: Boolean = false,
) : HapticEventGateway {
    override fun emitPulse(event: HapticKickEvent): Boolean = false
    override fun cancelAll() = Unit
}

/**
 * Safe Android VibratorManager / Vibrator gateway (API 28-36).
 * Only emits pulses when Manifest VIBRATE permission is granted and hardware vibrator exists.
 */
class AndroidHapticEventGateway(private val context: Context) : HapticEventGateway {
    private val vibrator: Vibrator? by lazy {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
        }.getOrNull()
    }

    override val isPermissionDeclared: Boolean
        get() = runCatching {
            ContextCompat.checkSelfPermission(context, Manifest.permission.VIBRATE) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

    override val hasVibratorHardware: Boolean
        get() = runCatching { vibrator?.hasVibrator() == true }.getOrDefault(false)

    override fun emitPulse(event: HapticKickEvent): Boolean {
        if (!isPermissionDeclared || !hasVibratorHardware) return false
        val vib = vibrator ?: return false
        return runCatching {
            val amp = if (vib.hasAmplitudeControl()) {
                event.amplitude.coerceIn(1, 255)
            } else {
                VibrationEffect.DEFAULT_AMPLITUDE
            }
            vib.vibrate(VibrationEffect.createOneShot(event.durationMs.coerceIn(10L, 60L), amp))
            true
        }.getOrDefault(false)
    }

    override fun cancelAll() {
        runCatching { vibrator?.cancel() }
    }
}

/**
 * HORUS Haptic Bass Sync Engine (Section 8):
 * - Band-passes 25-95 Hz low-end energy with zero per-sample allocations.
 * - Detects sharp kick-like transients via fast-vs-slow envelope onset ratio + hysteresis.
 * - Rejects continuous 60 Hz sine tones, silence, and vocal-only (>300 Hz) signals.
 * - Enforces bounded cooldown, defaults to OFF, cancels immediately on disable/stop.
 */
class HorusHapticBassSyncEngine(
    private val gateway: HapticEventGateway = ManifestTruthfulHapticGateway(),
    private val sampleRateHz: Int = 48_000,
) {
    @Volatile var intensity: HorusHapticIntensity = HorusHapticIntensity.OFF
        private set

    private var lp95State = 0.0f
    private var hp25State = 0.0f
    private var prevRaw = 0.0f
    private var fastEnv = 0.0f
    private var slowEnv = 0.0f
    private var armedForNextKick = true
    private var lastTriggerMs = -10_000L

    val runtimeStatus: HorusHapticRuntimeStatus
        get() = when {
            intensity == HorusHapticIntensity.OFF -> HorusHapticRuntimeStatus.DISABLED
            !gateway.isPermissionDeclared -> HorusHapticRuntimeStatus.UNAVAILABLE_PERMISSION_NOT_DECLARED
            !gateway.hasVibratorHardware -> HorusHapticRuntimeStatus.UNAVAILABLE_NO_VIBRATOR
            else -> HorusHapticRuntimeStatus.ACTIVE
        }

    fun setIntensity(newIntensity: HorusHapticIntensity): HorusHapticRuntimeStatus {
        intensity = newIntensity
        if (newIntensity == HorusHapticIntensity.OFF) {
            stopAndCancel()
        }
        return runtimeStatus
    }

    fun stopAndCancel() {
        gateway.cancelAll()
        fastEnv = 0.0f
        slowEnv = 0.0f
        armedForNextKick = true
    }

    /**
     * Analyzes a stereo interleaved PCM buffer for kick transients (25-95 Hz) and emits at most
     * one rate-limited haptic kick event when `runtimeStatus == ACTIVE`.
     */
    fun analyzeBuffer(
        stereoPcm: FloatArray,
        length: Int = stereoPcm.size,
        nowMs: Long,
    ): HapticKickEvent? {
        if (runtimeStatus != HorusHapticRuntimeStatus.ACTIVE || length < 2) return null

        val sr = sampleRateHz.coerceIn(16_000, 192_000).toDouble()
        val lpAlpha = (1.0 - exp(-2.0 * PI * 95.0 / sr)).toFloat()
        val hpAlpha = (1.0 / (1.0 + 2.0 * PI * 25.0 / sr)).toFloat()
        val fastAtk = (1.0 - exp(-1.0 / (sr * 0.004))).toFloat()
        val fastRel = (1.0 - exp(-1.0 / (sr * 0.035))).toFloat()
        val slowAtk = (1.0 - exp(-1.0 / (sr * 0.080))).toFloat()
        val slowRel = (1.0 - exp(-1.0 / (sr * 0.200))).toFloat()

        var peakOnsetDelta = 0.0f
        var i = 0
        while (i + 1 < length) {
            val sL = if (stereoPcm[i].isFinite()) stereoPcm[i] else 0.0f
            val sR = if (stereoPcm[i + 1].isFinite()) stereoPcm[i + 1] else 0.0f
            val mono = 0.5f * (sL + sR)

            // 25 Hz high-pass followed by 95 Hz low-pass (band-pass 25..95 Hz)
            hp25State = hpAlpha * (hp25State + mono - prevRaw)
            prevRaw = mono
            lp95State += (hp25State - lp95State) * lpAlpha

            val mag = abs(lp95State)
            fastEnv += (mag - fastEnv) * (if (mag > fastEnv) fastAtk else fastRel)
            slowEnv += (mag - slowEnv) * (if (mag > slowEnv) slowAtk else slowRel)

            val delta = fastEnv - slowEnv
            if (delta > peakOnsetDelta) peakOnsetDelta = delta
            i += 2
        }

        // Hysteresis: re-arm only when transient settles (rejects continuous 60 Hz sine tones!)
        if (peakOnsetDelta < 0.025f) {
            armedForNextKick = true
            return null
        }

        val minOnset = 0.08f
        val cooldown = intensity.minCooldownMs
        if (armedForNextKick && peakOnsetDelta >= minOnset && (nowMs - lastTriggerMs) >= cooldown) {
            armedForNextKick = false
            lastTriggerMs = nowMs
            val amp = ((peakOnsetDelta * 4.0f).coerceIn(0.25f, 1.0f) * intensity.amplitudeScale * 255.0f).toInt().coerceIn(20, 255)
            val evt = HapticKickEvent(timestampMs = nowMs, amplitude = amp, durationMs = 24L)
            return if (gateway.emitPulse(evt)) evt else null
        }
        return null
    }
}
