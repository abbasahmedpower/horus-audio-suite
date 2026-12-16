package com.horus.audiocompanion.audio.anc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

/**
 * Phase 3 Commit 2 (P1) deterministic JVM unit tests for [EnvironmentBandAnalyzer] and
 * [OffThreadEnvironmentAnalyzer]:
 * - Full-scale sine dBFS power normalization (-3.01 dBFS)
 * - Band discrimination: low rumble (80 Hz), mid speech-band (1000 Hz), high hiss (5000 Hz),
 *   broadband noise, and quiet/idle
 * - Nyquist upper-bound clamping at low sample rates (8 kHz)
 * - Asymmetric noise-floor estimation
 * - Real-time safe bounded off-thread handoff and idempotent teardown
 */
class HorusEnvironmentAnalyzerP1Test {

    private fun sineFrame(freqHz: Double, sr: Int, peak: Float = 0.5f, n: Int = EnvironmentBandAnalyzer.FFT_SIZE): FloatArray =
        FloatArray(n) { i -> (peak * sin(2.0 * PI * freqHz * i.toDouble() / sr.toDouble())).toFloat() }

    @Test
    fun fullScaleSine_measuresMinus3Point01DbfsWithHannEnergyNormalization() {
        val sr = 48_000
        val analyzer = EnvironmentBandAnalyzer(sampleRateHz = sr)
        // Use bin-aligned frequency (22 * 48000 / 1024 = 1031.25 Hz) to minimize leakage
        val frame = sineFrame(freqHz = 22.0 * sr / 1024.0, sr = sr, peak = 1.0f)
        val snap = analyzer.analyzeFrame(frame)

        // Full-scale sine RMS = 1/sqrt(2) => -3.0103 dBFS
        assertEquals(-3.01f, snap.totalDbfs, 0.25f)
        assertEquals(-3.01f, snap.midBandDbfs, 0.35f)
        assertEquals(BandEnergyProfile.MID_SPEECH_BAND_DOMINANT, snap.profile)
        assertEquals("UNVERIFIED", snap.absoluteSplStatus)
    }

    @Test
    fun syntheticSignals_separateLowRumble_midSpeechBand_highHiss_broadband_andQuiet() {
        val sr = 48_000
        val analyzer = EnvironmentBandAnalyzer(sampleRateHz = sr)

        // 1. Low rumble (93.75 Hz = bin 2)
        val low = analyzer.analyzeFrame(sineFrame(93.75, sr, peak = 0.4f))
        assertEquals(BandEnergyProfile.LOW_BAND_DOMINANT, low.profile)
        assertTrue("Expected low > mid + 15 dB", low.lowBandDbfs > low.midBandDbfs + 15.0f)
        assertTrue("Expected low > high + 15 dB", low.lowBandDbfs > low.highBandDbfs + 15.0f)

        // 2. Mid speech-band (1031.25 Hz = bin 22)
        analyzer.reset()
        val mid = analyzer.analyzeFrame(sineFrame(1031.25, sr, peak = 0.4f))
        assertEquals(BandEnergyProfile.MID_SPEECH_BAND_DOMINANT, mid.profile)
        assertTrue("Expected mid > low + 15 dB", mid.midBandDbfs > mid.lowBandDbfs + 15.0f)
        assertTrue("Expected mid > high + 15 dB", mid.midBandDbfs > mid.highBandDbfs + 15.0f)

        // 3. High hiss (4968.75 Hz = bin 106)
        analyzer.reset()
        val high = analyzer.analyzeFrame(sineFrame(4968.75, sr, peak = 0.4f))
        assertEquals(BandEnergyProfile.HIGH_BAND_DOMINANT, high.profile)
        assertTrue("Expected high > mid + 15 dB", high.highBandDbfs > high.midBandDbfs + 15.0f)
        assertTrue("Expected high > low + 15 dB", high.highBandDbfs > high.lowBandDbfs + 15.0f)

        // 4. Quiet / silence
        analyzer.reset()
        val quiet = analyzer.analyzeFrame(FloatArray(EnvironmentBandAnalyzer.FFT_SIZE))
        assertEquals(BandEnergyProfile.QUIET_OR_IDLE, quiet.profile)
        assertEquals(EnvironmentBandAnalyzer.FLOOR_DBFS, quiet.totalDbfs, 0.01f)
    }

    @Test
    fun lowSampleRateNyquistClamp_andAsymmetricNoiseFloorTracker_behaveDeterministically() {
        // At 8 kHz, Nyquist is 4000 Hz (< 8000 Hz HIGH_MAX_HZ); must clamp cleanly without error
        val analyzer8k = EnvironmentBandAnalyzer(sampleRateHz = 8_000)
        val high3k = analyzer8k.analyzeFrame(sineFrame(3000.0, 8_000, peak = 0.3f))
        assertEquals(BandEnergyProfile.HIGH_BAND_DOMINANT, high3k.profile)

        // Noise-floor tracker resists a brief loud burst while tracking steady low floor
        val rng = Random(7L)
        val analyzer = EnvironmentBandAnalyzer(sampleRateHz = 48_000)
        val quietNoise = FloatArray(EnvironmentBandAnalyzer.FFT_SIZE) { (rng.nextFloat() * 2f - 1f) * 0.01f }
        var steadyFloor = -120f
        repeat(10) {
            steadyFloor = analyzer.analyzeFrame(quietNoise).estimatedNoiseFloorDbfs
        }
        val loudBurst = sineFrame(1000.0, 48_000, peak = 0.8f)
        val afterBurst = analyzer.analyzeFrame(loudBurst)
        assertTrue(
            "Single loud burst must not jump noise floor by more than 2 dB (steady=$steadyFloor, after=${afterBurst.estimatedNoiseFloorDbfs})",
            afterBurst.estimatedNoiseFloorDbfs - steadyFloor < 2.0f,
        )
    }

    @Test
    fun offThreadAnalyzer_processesSubmittedAudio_andTearsDownThreadSafely() {
        val host = OffThreadEnvironmentAnalyzer(sampleRateHz = 48_000)
        assertFalse(host.isRunning)

        host.start()
        assertTrue(host.isRunning)

        // Submit 4096 samples (8 hops) of 1031.25 Hz mid-band sine
        val chunk = sineFrame(1031.25, 48_000, peak = 0.4f, n = 512)
        repeat(8) {
            host.submitFromAudioThread(chunk, chunk.size)
        }

        // Wait up to 1.5 s for worker to publish snapshot
        val deadline = System.currentTimeMillis() + 1500L
        while (host.snapshot.value.framesProcessed < 2L && System.currentTimeMillis() < deadline) {
            Thread.sleep(15L)
        }

        val snap = host.snapshot.value
        assertTrue("Expected off-thread worker to process frames, got ${snap.framesProcessed}", snap.framesProcessed >= 2L)
        assertEquals(BandEnergyProfile.MID_SPEECH_BAND_DOMINANT, snap.profile)

        // Idempotent teardown (safe when called multiple times)
        host.stopAndRelease()
        host.stopAndRelease()
        assertFalse(host.isRunning)
        assertFalse("Submitting after stopAndRelease must return false without throwing", host.submitFromAudioThread(chunk, chunk.size))
    }

    @Test
    fun ultraHighBand_8to20kHz_detects12kHzToneAndClampsCleanlyAtLowNyquist() {
        val sr = 48_000
        val analyzer = EnvironmentBandAnalyzer(sampleRateHz = sr)
        // 12,000 Hz = exact bin 256 at 48 kHz / 1024 FFT
        val tone12k = sineFrame(freqHz = 12_000.0, sr = sr, peak = 0.4f)
        val snap = analyzer.analyzeFrame(tone12k)

        assertEquals(BandEnergyProfile.ULTRA_HIGH_BAND_DOMINANT, snap.profile)
        assertTrue("Expected ultra-high > high + 15 dB", snap.ultraHighBandDbfs > snap.highBandDbfs + 15.0f)
        assertTrue("Expected ultra-high > mid + 15 dB", snap.ultraHighBandDbfs > snap.midBandDbfs + 15.0f)
        assertTrue("Expected ultra-high > low + 15 dB", snap.ultraHighBandDbfs > snap.lowBandDbfs + 15.0f)
        assertEquals(12_000.0f, snap.dominantBinHz, 50.0f)
        assertEquals("UNVERIFIED", snap.absoluteSplStatus)

        // At 8 kHz (Nyquist 4 kHz < 8 kHz), ultra-high band must stay at FLOOR_DBFS with zero OOB error
        val analyzer8k = EnvironmentBandAnalyzer(sampleRateHz = 8_000)
        val snap8k = analyzer8k.analyzeFrame(sineFrame(3_000.0, 8_000, peak = 0.3f))
        assertEquals(EnvironmentBandAnalyzer.FLOOR_DBFS, snap8k.ultraHighBandDbfs, 0.01f)
    }

    @Test
    fun hotPathSubmitFromAudioThread_allocatesZeroBytesOnWarmedJvmThread() {
        // Access com.sun.management.ThreadMXBean via reflection because android.jar omits java.lang.management at compile time.
        val factoryClass = Class.forName("java.lang.management.ManagementFactory")
        val mxBean = factoryClass.getMethod("getThreadMXBean").invoke(null)
        val sunBeanClass = Class.forName("com.sun.management.ThreadMXBean")
        assertTrue(
            "JVM ThreadMXBean must implement com.sun.management.ThreadMXBean",
            sunBeanClass.isInstance(mxBean),
        )
        val isSupported = sunBeanClass.getMethod("isThreadAllocatedMemorySupported").invoke(mxBean) as Boolean
        assertTrue("JVM ThreadMXBean must support thread allocated memory", isSupported)
        val isEnabled = sunBeanClass.getMethod("isThreadAllocatedMemoryEnabled").invoke(mxBean) as Boolean
        if (!isEnabled) {
            sunBeanClass.getMethod("setThreadAllocatedMemoryEnabled", Boolean::class.javaPrimitiveType)
                .invoke(mxBean, true)
        }
        val getAllocatedBytes = sunBeanClass.getMethod("getThreadAllocatedBytes", Long::class.javaPrimitiveType)

        val host = OffThreadEnvironmentAnalyzer(sampleRateHz = 48_000)
        host.start()
        try {
            val chunk = sineFrame(1031.25, 48_000, peak = 0.25f, n = 512)
            // Warm up JIT (past C2 tiered threshold), class loading, and JDK MethodHandle LambdaForm compilation
            repeat(10_000) {
                host.submitFromAudioThread(chunk, chunk.size)
            }
            @Suppress("DEPRECATION")
            val tidBoxed: Any = java.lang.Long.valueOf(Thread.currentThread().id)
            fun readThreadBytes(): Long = getAllocatedBytes.invoke(mxBean, tidBoxed) as Long

            repeat(500) { readThreadBytes() }
            val emptyBefore = readThreadBytes()
            val emptyAfter = readThreadBytes()
            val harnessOverhead = emptyAfter - emptyBefore

            val before2k = readThreadBytes()
            repeat(2_000) {
                host.submitFromAudioThread(chunk, chunk.size)
            }
            val after2k = readThreadBytes()
            val netBytes2k = (after2k - before2k) - harnessOverhead

            val before10k = readThreadBytes()
            repeat(10_000) {
                host.submitFromAudioThread(chunk, chunk.size)
            }
            val after10k = readThreadBytes()
            val netBytes10k = (after10k - before10k) - harnessOverhead

            assertEquals(
                "Hot-path submitFromAudioThread allocated netBytes2k=$netBytes2k, netBytes10k=$netBytes10k (harnessOverhead=$harnessOverhead)",
                0L,
                netBytes2k,
            )
            assertEquals(
                "Hot-path submitFromAudioThread allocated netBytes2k=$netBytes2k, netBytes10k=$netBytes10k (harnessOverhead=$harnessOverhead)",
                0L,
                netBytes10k,
            )
        } finally {
            host.stopAndRelease()
        }
    }
}
