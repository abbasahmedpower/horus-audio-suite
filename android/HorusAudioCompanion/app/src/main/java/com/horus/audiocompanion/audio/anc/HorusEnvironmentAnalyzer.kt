package com.horus.audiocompanion.audio.anc

import com.horus.audiocompanion.audio.SpscFloatRingBuffer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.LockSupport
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin

/**
 * Deterministic spectral band-energy profile from FFT power distribution.
 * Explicitly NOT speech recognition and NOT AI scene classification.
 */
enum class BandEnergyProfile(val honestLabel: String) {
    QUIET_OR_IDLE("Quiet / Idle (Band-Energy Profile)"),
    LOW_BAND_DOMINANT("Low-Band Dominant 20–250 Hz (Rumble/Hum — Band-Energy Profile)"),
    MID_SPEECH_BAND_DOMINANT("Mid-Band Dominant 250–2000 Hz (Speech-Band Energy — NOT Speech Recognition)"),
    HIGH_BAND_DOMINANT("High-Band Dominant 2000–8000 Hz (Presence/Hiss — Band-Energy Profile)"),
    ULTRA_HIGH_BAND_DOMINANT("Ultra-High-Band Dominant 8000–20000 Hz (Ultra-High Hiss/Air — Band-Energy Profile)"),
    BROADBAND_BALANCED("Broadband Balanced Spectrum (Band-Energy Profile)"),
}

/**
 * Immutable snapshot published by [EnvironmentBandAnalyzer] / [OffThreadEnvironmentAnalyzer].
 * All levels are digital `dBFS` (`0 dBFS` = full-scale digital); absolute acoustic `dB SPL`
 * is explicitly `UNVERIFIED` without a calibrated microphone/coupler.
 */
data class EnvironmentBandSnapshot(
    val sampleRateHz: Int = 48_000,
    val fftSize: Int = EnvironmentBandAnalyzer.FFT_SIZE,
    val hopSize: Int = EnvironmentBandAnalyzer.HOP_SIZE,
    val lowBandDbfs: Float = EnvironmentBandAnalyzer.FLOOR_DBFS,
    val midBandDbfs: Float = EnvironmentBandAnalyzer.FLOOR_DBFS,
    val highBandDbfs: Float = EnvironmentBandAnalyzer.FLOOR_DBFS,
    val ultraHighBandDbfs: Float = EnvironmentBandAnalyzer.FLOOR_DBFS,
    val totalDbfs: Float = EnvironmentBandAnalyzer.FLOOR_DBFS,
    val estimatedNoiseFloorDbfs: Float = EnvironmentBandAnalyzer.FLOOR_DBFS,
    val dominantBinHz: Float = 0.0f,
    val profile: BandEnergyProfile = BandEnergyProfile.QUIET_OR_IDLE,
    val framesProcessed: Long = 0L,
    val droppedSamplesFromAudioThread: Long = 0L,
    val clippedSampleCount: Int = 0,
    val clippingDetected: Boolean = false,
    val absoluteSplStatus: String = "UNVERIFIED",
)

/**
 * P1 — Deterministic FFT Band-Energy Environment Analyzer.
 *
 * Explicit DSP Specification:
 * - FFT size: `N = 1024` (power-of-2 in-place iterative radix-2 Cooley-Tukey FFT)
 * - Hop / Overlap: `hopSize = 512` (`50%` overlap)
 * - Window: Periodic Hann `w[n] = 0.5 * (1 - cos(2*pi*n / N))`, energy sum `S2 = sum(w[n]^2)`
 * - One-sided power spectrum: `P[k] = scale * (re[k]^2 + im[k]^2) / (N * S2)` where `scale = 1.0`
 *   for DC (`k=0`) and Nyquist (`k=N/2`), and `2.0` for `1 <= k < N/2`.
 *   A full-scale sine (`peak = 1.0`, RMS `= 1/sqrt(2)`) integrates to `-3.01 dBFS`.
 * - Band boundaries (clamped strictly to Nyquist `sampleRateHz / 2`):
 *   - Low:  `20 Hz .. 250 Hz`
 *   - Mid:  `250 Hz .. 2000 Hz`
 *   - High: `2000 Hz .. min(8000 Hz, Nyquist)`
 * - Noise floor estimator: asymmetric exponential tracker (`alphaDown = 0.15`, `alphaUp = 0.015`)
 *   on digital `totalDbfs`.
 * - Allocation behavior: all FFT, window, and twiddle buffers are preallocated in `init`;
 *   only the final immutable [EnvironmentBandSnapshot] data class is instantiated per hop on the
 *   non-real-time worker thread.
 */
class EnvironmentBandAnalyzer(
    private val sampleRateHz: Int = 48_000,
) {
    companion object {
        const val FFT_SIZE = 1024
        const val HOP_SIZE = 512
        const val LOW_MIN_HZ = 20.0
        const val LOW_MAX_HZ = 250.0
        const val MID_MAX_HZ = 2_000.0
        const val HIGH_MAX_HZ = 8_000.0
        const val ULTRA_HIGH_MAX_HZ = 20_000.0
        const val FLOOR_DBFS = -120.0f
        const val QUIET_THRESHOLD_DBFS = -65.0f
        const val DOMINANCE_MARGIN_DB = 6.0f
        private const val NOISE_FLOOR_ALPHA_DOWN = 0.15f
        private const val NOISE_FLOOR_ALPHA_UP = 0.015f
    }

    private val sr = sampleRateHz.coerceAtLeast(8_000)
    private val hann = FloatArray(FFT_SIZE)
    private val windowEnergySum: Double
    private val fftRe = FloatArray(FFT_SIZE)
    private val fftIm = FloatArray(FFT_SIZE)
    private val cosTable = FloatArray(FFT_SIZE / 2)
    private val sinTable = FloatArray(FFT_SIZE / 2)

    private var noiseFloorDbfs: Float = FLOOR_DBFS
    private var noiseFloorInitialized = false
    private var framesProcessed = 0L

    init {
        var s2 = 0.0
        for (i in 0 until FFT_SIZE) {
            val w = 0.5 * (1.0 - cos(2.0 * PI * i.toDouble() / FFT_SIZE.toDouble()))
            hann[i] = w.toFloat()
            s2 += w * w
        }
        windowEnergySum = s2.coerceAtLeast(1.0)
        for (i in 0 until FFT_SIZE / 2) {
            val angle = -2.0 * PI * i.toDouble() / FFT_SIZE.toDouble()
            cosTable[i] = cos(angle).toFloat()
            sinTable[i] = sin(angle).toFloat()
        }
    }

    fun reset() {
        noiseFloorDbfs = FLOOR_DBFS
        noiseFloorInitialized = false
        framesProcessed = 0L
        fftRe.fill(0.0f)
        fftIm.fill(0.0f)
    }

    /**
     * Analyzes exactly [FFT_SIZE] mono float samples (`frame.size >= FFT_SIZE`).
     * Runs strictly off the real-time audio thread.
     */
    fun analyzeFrame(
        frame: FloatArray,
        droppedSamples: Long = 0L,
    ): EnvironmentBandSnapshot {
        val n = FFT_SIZE
        val copyLen = minOf(frame.size, n)
        var clippedCount = 0
        for (i in 0 until copyLen) {
            val s = frame[i]
            if (s.isFinite()) {
                if (kotlin.math.abs(s) >= 0.99f) clippedCount++
                fftRe[i] = s * hann[i]
            } else {
                clippedCount++
                fftRe[i] = 0.0f
            }
            fftIm[i] = 0.0f
        }
        for (i in copyLen until n) {
            fftRe[i] = 0.0f
            fftIm[i] = 0.0f
        }

        fftInPlace(fftRe, fftIm)

        val nyquistHz = sr.toDouble() * 0.5
        val binHz = sr.toDouble() / n.toDouble()
        val half = n / 2
        val normDenom = n.toDouble() * windowEnergySum
        val highUpperHz = minOf(HIGH_MAX_HZ, nyquistHz)
        val ultraHighUpperHz = minOf(ULTRA_HIGH_MAX_HZ, nyquistHz)

        var lowPower = 0.0
        var midPower = 0.0
        var highPower = 0.0
        var ultraHighPower = 0.0
        var totalPower = 0.0
        var peakBin = 0
        var peakPower = 0.0

        for (k in 0..half) {
            val re = fftRe[k].toDouble()
            val im = fftIm[k].toDouble()
            val scale = if (k == 0 || k == half) 1.0 else 2.0
            val p = (scale * (re * re + im * im)) / normDenom
            totalPower += p
            val freq = k.toDouble() * binHz
            if (k > 0 && p > peakPower) {
                peakPower = p
                peakBin = k
            }
            when {
                freq >= LOW_MIN_HZ && freq < LOW_MAX_HZ -> lowPower += p
                freq >= LOW_MAX_HZ && freq < MID_MAX_HZ -> midPower += p
                freq >= MID_MAX_HZ && freq < highUpperHz -> highPower += p
                freq >= HIGH_MAX_HZ && freq <= ultraHighUpperHz -> ultraHighPower += p
            }
        }

        val lowDb = powerToDbfs(lowPower)
        val midDb = powerToDbfs(midPower)
        val highDb = powerToDbfs(highPower)
        val ultraHighDb = powerToDbfs(ultraHighPower)
        val totalDb = powerToDbfs(totalPower)

        if (!noiseFloorInitialized) {
            noiseFloorDbfs = totalDb
            noiseFloorInitialized = true
        } else {
            val alpha = if (totalDb < noiseFloorDbfs) NOISE_FLOOR_ALPHA_DOWN else NOISE_FLOOR_ALPHA_UP
            noiseFloorDbfs = (noiseFloorDbfs + alpha * (totalDb - noiseFloorDbfs)).coerceIn(FLOOR_DBFS, 0.0f)
        }
        framesProcessed++

        val profile = when {
            totalDb < QUIET_THRESHOLD_DBFS -> BandEnergyProfile.QUIET_OR_IDLE
            lowDb >= midDb + DOMINANCE_MARGIN_DB &&
                lowDb >= highDb + DOMINANCE_MARGIN_DB &&
                lowDb >= ultraHighDb + DOMINANCE_MARGIN_DB ->
                BandEnergyProfile.LOW_BAND_DOMINANT
            midDb >= lowDb + DOMINANCE_MARGIN_DB &&
                midDb >= highDb + DOMINANCE_MARGIN_DB &&
                midDb >= ultraHighDb + DOMINANCE_MARGIN_DB ->
                BandEnergyProfile.MID_SPEECH_BAND_DOMINANT
            highDb >= lowDb + DOMINANCE_MARGIN_DB &&
                highDb >= midDb + DOMINANCE_MARGIN_DB &&
                highDb >= ultraHighDb + DOMINANCE_MARGIN_DB ->
                BandEnergyProfile.HIGH_BAND_DOMINANT
            ultraHighDb >= lowDb + DOMINANCE_MARGIN_DB &&
                ultraHighDb >= midDb + DOMINANCE_MARGIN_DB &&
                ultraHighDb >= highDb + DOMINANCE_MARGIN_DB ->
                BandEnergyProfile.ULTRA_HIGH_BAND_DOMINANT
            else -> BandEnergyProfile.BROADBAND_BALANCED
        }

        return EnvironmentBandSnapshot(
            sampleRateHz = sr,
            fftSize = FFT_SIZE,
            hopSize = HOP_SIZE,
            lowBandDbfs = lowDb,
            midBandDbfs = midDb,
            highBandDbfs = highDb,
            ultraHighBandDbfs = ultraHighDb,
            totalDbfs = totalDb,
            estimatedNoiseFloorDbfs = noiseFloorDbfs,
            dominantBinHz = (peakBin.toDouble() * binHz).toFloat(),
            profile = profile,
            framesProcessed = framesProcessed,
            droppedSamplesFromAudioThread = droppedSamples,
            clippedSampleCount = clippedCount,
            clippingDetected = clippedCount > 0,
            absoluteSplStatus = "UNVERIFIED",
        )
    }

    private fun powerToDbfs(power: Double): Float {
        if (!power.isFinite() || power <= 1e-12) return FLOOR_DBFS
        return (10.0 * log10(power)).toFloat().coerceIn(FLOOR_DBFS, 0.0f)
    }

    private fun fftInPlace(re: FloatArray, im: FloatArray) {
        val n = re.size
        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }

        // Iterative Cooley-Tukey butterflies using precomputed twiddle tables (zero allocations)
        var len = 2
        while (len <= n) {
            val halfLen = len shr 1
            val step = n / len
            var start = 0
            while (start < n) {
                var twIdx = 0
                for (k in 0 until halfLen) {
                    val wr = cosTable[twIdx]
                    val wi = sinTable[twIdx]
                    val u = start + k
                    val v = u + halfLen
                    val vr = re[v] * wr - im[v] * wi
                    val vi = re[v] * wi + im[v] * wr
                    re[v] = re[u] - vr
                    im[v] = im[u] - vi
                    re[u] = re[u] + vr
                    im[u] = im[u] + vi
                    twIdx += step
                }
                start += len
            }
            len = len shl 1
        }
    }
}

/**
 * Real-time-safe bounded off-thread host wrapper for [EnvironmentBandAnalyzer].
 *
 * Hot-path contract for [submitFromAudioThread]:
 * - ZERO locks / `synchronized`
 * - ZERO FFT execution
 * - ZERO disk I/O
 * - ZERO heap allocations (copies directly into preallocated [SpscFloatRingBuffer])
 * - Non-blocking drop-on-full accounting (`droppedSamples`) so the audio callback can NEVER stall.
 */
class OffThreadEnvironmentAnalyzer(
    sampleRateHz: Int = 48_000,
    ringCapacitySamples: Int = EnvironmentBandAnalyzer.FFT_SIZE * 8,
) {
    private val ring = SpscFloatRingBuffer(ringCapacitySamples.coerceAtLeast(EnvironmentBandAnalyzer.FFT_SIZE * 2))
    private val analyzer = EnvironmentBandAnalyzer(sampleRateHz)
    private val running = AtomicBoolean(false)
    private val droppedSamples = AtomicLong(0L)
    private val lifecycleLock = Any()

    @Volatile
    private var workerThread: Thread? = null

    private val _snapshot = MutableStateFlow(EnvironmentBandSnapshot(sampleRateHz = sampleRateHz))
    val snapshot: StateFlow<EnvironmentBandSnapshot> = _snapshot.asStateFlow()

    val isRunning: Boolean
        get() = running.get()

    fun start() = synchronized(lifecycleLock) {
        if (running.get()) return
        ring.clear()
        analyzer.reset()
        droppedSamples.set(0L)
        running.set(true)
        val t = Thread(::workerLoop, "HorusEnvAnalyzerWorker").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
        workerThread = t
        t.start()
    }

    /**
     * Real-time audio callback entry point.
     * Writes into lock-free SPSC ring buffer without allocating, blocking, or acquiring locks.
     */
    fun submitFromAudioThread(samples: FloatArray, count: Int = samples.size): Boolean {
        if (!running.get()) return false
        val safeCount = count.coerceIn(0, samples.size)
        if (safeCount == 0) return true
        val written = ring.write(samples, safeCount)
        val dropped = safeCount - written
        if (dropped > 0) {
            droppedSamples.addAndGet(dropped.toLong())
        }
        val wt = workerThread
        if (wt != null && ring.availableToRead() >= EnvironmentBandAnalyzer.HOP_SIZE) {
            LockSupport.unpark(wt)
        }
        return dropped == 0
    }

    /**
     * Thread-safe, idempotent shutdown that stops the worker, joins cleanly, and scrubs volatile RAM buffers.
     */
    fun stopAndRelease() = synchronized(lifecycleLock) {
        if (!running.compareAndSet(true, false)) {
            ring.clear()
            return
        }
        val wt = workerThread
        workerThread = null
        if (wt != null) {
            LockSupport.unpark(wt)
            runCatching { wt.join(500L) }
        }
        ring.clear()
        analyzer.reset()
    }

    private fun workerLoop() {
        val rolling = FloatArray(EnvironmentBandAnalyzer.FFT_SIZE)
        val hopBuf = FloatArray(EnvironmentBandAnalyzer.HOP_SIZE)
        var filled = 0
        try {
            while (running.get()) {
                if (ring.availableToRead() < EnvironmentBandAnalyzer.HOP_SIZE) {
                    LockSupport.parkNanos(10_000_000L) // 10 ms bounded idle wait
                    continue
                }
                val read = ring.read(hopBuf, EnvironmentBandAnalyzer.HOP_SIZE)
                if (read < EnvironmentBandAnalyzer.HOP_SIZE) continue

                if (filled < EnvironmentBandAnalyzer.FFT_SIZE) {
                    val copy = minOf(read, EnvironmentBandAnalyzer.FFT_SIZE - filled)
                    hopBuf.copyInto(rolling, destinationOffset = filled, startIndex = 0, endIndex = copy)
                    filled += copy
                } else {
                    // 50% overlap shift
                    rolling.copyInto(
                        destination = rolling,
                        destinationOffset = 0,
                        startIndex = EnvironmentBandAnalyzer.HOP_SIZE,
                        endIndex = EnvironmentBandAnalyzer.FFT_SIZE,
                    )
                    hopBuf.copyInto(
                        destination = rolling,
                        destinationOffset = EnvironmentBandAnalyzer.FFT_SIZE - EnvironmentBandAnalyzer.HOP_SIZE,
                        startIndex = 0,
                        endIndex = EnvironmentBandAnalyzer.HOP_SIZE,
                    )
                }

                if (filled >= EnvironmentBandAnalyzer.FFT_SIZE) {
                    _snapshot.value = analyzer.analyzeFrame(rolling, droppedSamples.get())
                }
            }
        } finally {
            // Scrub volatile PCM buffers in RAM on teardown (zero persistence)
            rolling.fill(0.0f)
            hopBuf.fill(0.0f)
        }
    }
}
