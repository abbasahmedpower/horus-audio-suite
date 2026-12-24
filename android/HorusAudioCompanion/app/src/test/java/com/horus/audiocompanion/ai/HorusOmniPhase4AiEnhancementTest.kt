package com.horus.audiocompanion.ai

import com.horus.audiocompanion.audio.dsp.TruePeakDetector
import com.horus.audiocompanion.audio.inspector.OutputDeviceClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * HORUS OMNI Phase 4 — Capability-Aware 7-Mode AI Enhancement Contract &
 * Deterministic Offline DSP A/B Benchmarks (Section 1.4 & Section 1.7).
 *
 * FFT Spectral Band Measurement Configuration:
 * - Sample rate: 48,000 Hz
 * - FFT size: 1024 (radix-2), Hann window, 50% hop (512 samples)
 * - Low band: 20–250 Hz
 * - Vocal-mid band: 250–4000 Hz
 * - High band: 4000 Hz–Nyquist (24,000 Hz)
 * - Crest factor: Peak (dBFS) - RMS (dBFS) in dB
 */
class HorusOmniPhase4AiEnhancementTest {

    @Test
    fun canonicalNineStates_andSevenModeSpecs_areCompleteAndTruthful() {
        val stateNames = HorusAiEnhancementRuntimeState.entries.map { it.name }.toSet()
        assertEquals(9, stateNames.size)
        assertFalse("INFERENCE_ACTIVE must NOT exist as an alias", "INFERENCE_ACTIVE" in stateNames)
        assertTrue("INFERENCE_RUNNING" in stateNames)

        assertEquals(7, HorusAudioEnhancementMode.entries.size)
        HorusAudioEnhancementMode.entries.forEach { mode ->
            val spec = HorusAiAudioEnhancementController.specFor(mode)
            assertTrue(spec.inputRequirements.isNotBlank())
            assertTrue(spec.outputBehavior.isNotBlank())
            assertTrue(spec.requiredBackendOrDsp.isNotBlank())
            assertTrue(spec.latencyBudgetMs > 0.0f)
            assertTrue(spec.memoryBudgetMb > 0)
            assertTrue(spec.routeRestrictions.isNotBlank())
        }
    }

    @Test
    fun enhancementController_truthfullyDistinguishesDisabledFallbackControlAndNeuralPcm() {
        val hub = HorusAiRuntimeHub(
            initialAdapters = listOf(DspHybridNativeBackendAdapter(), OnnxRuntimeAiBackend(), LiteRtAiBackend()),
        )
        val ctrl = HorusAiAudioEnhancementController(hub)

        // Default STANDARD_DSP
        assertEquals(HorusAiEnhancementRuntimeState.STANDARD_DSP_ACTIVE, ctrl.state.value.runtimeState)

        // Selecting AI_ENHANCED while AI runtime is OFF -> DISABLED_BY_USER (never claims AI active)
        ctrl.selectMode(HorusAudioEnhancementMode.AI_ENHANCED)
        assertEquals(HorusAiEnhancementRuntimeState.DISABLED_BY_USER, ctrl.state.value.runtimeState)
        assertTrue(ctrl.state.value.fallbackActive)
        assertFalse(ctrl.state.value.aiProcessesPcm)

        // Turning AI runtime ON with NO model loaded -> DSP_FALLBACK
        hub.setUserRuntimeEnabled(true)
        ctrl.refreshFromRuntimeHub()
        assertEquals(HorusAiEnhancementRuntimeState.DSP_FALLBACK, ctrl.state.value.runtimeState)
        assertTrue(ctrl.state.value.fallbackActive)
        assertFalse(ctrl.state.value.aiProcessesPcm)

        // Model loaded & device-verified without live PCM path -> AI_CONTROL_ACTIVE (NOT AI_AUDIO_PROCESSING_ACTIVE)
        ctrl.updateProductionModelStatus(
            loaded = true,
            deviceVerified = true,
            isWaveformEnhancer = true,
            livePcmPathVerified = false,
        )
        assertEquals(HorusAiEnhancementRuntimeState.AI_CONTROL_ACTIVE, ctrl.state.value.runtimeState)
        assertTrue(ctrl.state.value.aiControlsDsp)
        assertFalse(ctrl.state.value.aiProcessesPcm)

        // Only when live owned PCM neural path is verified -> AI_AUDIO_PROCESSING_ACTIVE
        ctrl.updateProductionModelStatus(
            loaded = true,
            deviceVerified = true,
            isWaveformEnhancer = true,
            livePcmPathVerified = true,
        )
        assertEquals(HorusAiEnhancementRuntimeState.AI_AUDIO_PROCESSING_ACTIVE, ctrl.state.value.runtimeState)
        assertTrue(ctrl.state.value.aiProcessesPcm)

        // Route update preserved cleanly
        ctrl.updateRoute("Bluetooth A2DP", OutputDeviceClass.PERSONAL)
        assertEquals("Bluetooth A2DP", ctrl.state.value.activeRouteLabel)
        assertEquals(OutputDeviceClass.PERSONAL, ctrl.state.value.outputDeviceClass)

        hub.shutdown()
    }

    @Test
    fun deterministicAbBenchmarks_allSevenModesAcrossFourFixtures() {
        val sr = 48_000
        val n = 4096
        val fixtures = linkedMapOf(
            "speech_1k_2k" to FloatArray(n) { i ->
                (0.22 * sin(2.0 * PI * 400.0 * i / sr) +
                    0.18 * sin(2.0 * PI * 1400.0 * i / sr) +
                    0.12 * sin(2.0 * PI * 2600.0 * i / sr)).toFloat()
            },
            "music_fullband" to FloatArray(n) { i ->
                (0.18 * sin(2.0 * PI * 80.0 * i / sr) +
                    0.20 * sin(2.0 * PI * 1000.0 * i / sr) +
                    0.14 * sin(2.0 * PI * 6500.0 * i / sr)).toFloat()
            },
            "bass_heavy" to FloatArray(n) { i ->
                (0.35 * sin(2.0 * PI * 60.0 * i / sr) +
                    0.25 * sin(2.0 * PI * 110.0 * i / sr) +
                    0.08 * sin(2.0 * PI * 1000.0 * i / sr)).toFloat()
            },
            "near_full_scale" to FloatArray(n) { i ->
                (0.92 * sin(2.0 * PI * 997.0 * i / sr)).toFloat()
            },
        )

        val hub = HorusAiRuntimeHub(initialAdapters = listOf(DspHybridNativeBackendAdapter()))
        val ctrl = HorusAiAudioEnhancementController(hub)

        for ((fixName, pcm) in fixtures) {
            val (baseOut, baseGr) = ctrl.processOfflinePcmForMode(HorusAudioEnhancementMode.STANDARD_DSP, pcm, sr)
            val baseBands = computeBandEnergiesDb(baseOut, sr)

            for (mode in HorusAudioEnhancementMode.entries) {
                val (out, grDb) = ctrl.processOfflinePcmForMode(mode, pcm, sr)
                val metrics = measureFixture(mode, fixName, out, grDb, baseBands, sr)
                println(
                    "BENCHMARK fixture=${metrics.fixtureName} mode=${metrics.mode.name} " +
                        "rms=${"%.2f".format(metrics.rmsDbfs)}dBFS peak=${"%.2f".format(metrics.samplePeakDbfs)}dBFS " +
                        "tp4x=${"%.2f".format(metrics.truePeak4xDbtp)}dBTP crest=${"%.2f".format(metrics.crestFactorDb)}dB " +
                        "dLow=${"%.2f".format(metrics.lowBandDeltaDb)}dB dMid=${"%.2f".format(metrics.vocalMidBandDeltaDb)}dB " +
                        "dHigh=${"%.2f".format(metrics.highBandDeltaDb)}dB gr=${"%.2f".format(metrics.maxGainReductionDb)}dB " +
                        "finite=${metrics.allSamplesFinite} clips=${metrics.clippingCount}",
                )
                assertTrue("All samples must be finite for $fixName/$mode", metrics.allSamplesFinite)
                assertEquals("Zero unauthorized clipping for $fixName/$mode", 0, metrics.clippingCount)
                assertTrue("True peak must stay <= -0.5 dBTP for $fixName/$mode, got ${metrics.truePeak4xDbtp}", metrics.truePeak4xDbtp <= -0.5f)
            }
        }
        hub.shutdown()
    }

    private fun measureFixture(
        mode: HorusAudioEnhancementMode,
        fixtureName: String,
        samples: FloatArray,
        gainReductionDb: Float,
        baselineBands: Triple<Float, Float, Float>,
        sr: Int,
    ): OfflineDspBenchmarkMetrics {
        var sumSq = 0.0
        var peak = 0.0f
        var allFinite = true
        var clips = 0
        for (s in samples) {
            if (!s.isFinite()) {
                allFinite = false
                continue
            }
            val a = abs(s)
            if (a > peak) peak = a
            if (a > 1.0f) clips++
            sumSq += (s * s).toDouble()
        }
        val rmsLin = sqrt(sumSq / max(1, samples.size)).toFloat()
        val rmsDb = linToDb(rmsLin)
        val peakDb = linToDb(peak)
        val tpDet = TruePeakDetector(sr)
        val tpDb = tpDet.measureMonoDbTp(samples)
        val crestDb = peakDb - rmsDb
        val bands = computeBandEnergiesDb(samples, sr)
        return OfflineDspBenchmarkMetrics(
            mode = mode,
            fixtureName = fixtureName,
            sampleRateHz = sr,
            rmsDbfs = rmsDb,
            samplePeakDbfs = peakDb,
            truePeak4xDbtp = tpDb,
            crestFactorDb = crestDb,
            lowBandDeltaDb = bands.first - baselineBands.first,
            vocalMidBandDeltaDb = bands.second - baselineBands.second,
            highBandDeltaDb = bands.third - baselineBands.third,
            maxGainReductionDb = gainReductionDb,
            allSamplesFinite = allFinite,
            clippingCount = clips,
        )
    }

    private fun linToDb(v: Float): Float = if (v > 1e-6f) 20.0f * log10(v) else -120.0f

    private fun computeBandEnergiesDb(samples: FloatArray, sr: Int): Triple<Float, Float, Float> {
        val fftSize = 1024
        val hop = 512
        var lowE = 0.0
        var midE = 0.0
        var highE = 0.0
        var frames = 0
        val re = DoubleArray(fftSize)
        val im = DoubleArray(fftSize)
        var pos = 0
        while (pos + fftSize <= samples.size) {
            for (i in 0 until fftSize) {
                val w = 0.5 * (1.0 - cos(2.0 * PI * i / (fftSize - 1)))
                re[i] = samples[pos + i].toDouble() * w
                im[i] = 0.0
            }
            fftRadix2(re, im)
            for (k in 1 until fftSize / 2) {
                val freq = k * sr.toDouble() / fftSize.toDouble()
                val mag2 = re[k] * re[k] + im[k] * im[k]
                when {
                    freq in 20.0..250.0 -> lowE += mag2
                    freq > 250.0 && freq <= 4000.0 -> midE += mag2
                    freq > 4000.0 -> highE += mag2
                }
            }
            frames++
            pos += hop
        }
        val denom = max(1, frames).toDouble()
        fun eDb(e: Double): Float = (10.0 * log10((e / denom).coerceAtLeast(1e-12))).toFloat()
        return Triple(eDb(lowE), eDb(midE), eDb(highE))
    }

    private fun fftRadix2(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wLenRe = cos(ang)
            val wLenIm = sin(ang)
            var i = 0
            while (i < n) {
                var wRe = 1.0
                var wIm = 0.0
                for (k in 0 until len / 2) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + len / 2] * wRe - im[i + k + len / 2] * wIm
                    val vIm = re[i + k + len / 2] * wIm + im[i + k + len / 2] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + len / 2] = uRe - vRe
                    im[i + k + len / 2] = uIm - vIm
                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
    }
}
