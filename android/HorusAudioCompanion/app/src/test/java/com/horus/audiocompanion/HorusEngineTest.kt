package com.horus.audiocompanion

import com.horus.audiocompanion.audio.AudioContentType
import com.horus.audiocompanion.audio.HorusDspMath
import com.horus.audiocompanion.audio.HorusDspPreset
import com.horus.audiocompanion.audio.SoftwarePcmProcessor
import com.horus.audiocompanion.engine.BatteryPredictor
import com.horus.audiocompanion.engine.FuzzyConnectionPredictor
import com.horus.audiocompanion.engine.LatencyHistogram
import com.horus.audiocompanion.engine.LockFreeAudioRingBuffer
import com.horus.audiocompanion.engine.MicroLatencyProfiler
import com.horus.audiocompanion.engine.RssiSample
import com.horus.audiocompanion.engine.TrendPredictor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin

class HorusEngineTest {
    @Test
    fun summedPreampAccountsForEqAndDigitalGainAndRejectsNaN() {
        val bands = HorusDspPreset.OPEN_FIT_BALANCED.bandsDb
        val (summedPeak, preamp) = HorusDspMath.computeSafePreampDb(bands, requestedDigitalGainDb = 6.0f, headroomDb = 1.0f)
        assertTrue(summedPeak > 1.5f)
        assertEquals(-(summedPeak + 6.0f + 1.0f), preamp, 0.01f)
        assertEquals(25.0f, HorusDspMath.clampDigitalGainDb(25.0f), 0.001f)
        assertEquals(80.0f, HorusDspMath.clampDigitalGainDb(80.0f), 0.001f)
        assertEquals(120.0f, HorusDspMath.clampDigitalGainDb(150.0f), 0.001f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNaNDigitalGain() {
        HorusDspMath.clampDigitalGainDb(Float.NaN)
    }

    @Test
    fun softwarePcmProcessorLimitsPeaksWithoutClipping() {
        val processor = SoftwarePcmProcessor(sampleRate = 48000, limiterCeilingDb = -1.0f)
        processor.updateFilters(HorusDspPreset.DIGITAL_GAIN_HIGH.bandsDb, preampDb = 0.0f, digitalGainDb = 8.0f)
        val pcm = FloatArray(1024)
        for (f in 0 until 512) {
            val s = (0.9 * sin(2.0 * PI * 1000.0 * f / 48000.0)).toFloat()
            pcm[f * 2] = s
            pcm[f * 2 + 1] = s
        }
        val snap = processor.processStereoInterleaved(pcm, bypass = false)
        assertFalse(snap.clippingDetected)
        assertTrue(snap.gainReductionDb > 0.5f)
        assertTrue(snap.outputPeakDbfs <= 0.01f)
    }

    @Test
    fun ruleBasedAdaptiveAdjustsSpeechAndHighRms() {
        val base = HorusDspPreset.OPEN_FIT_BALANCED.bandsDb
        val speech = HorusDspMath.computeRuleBasedAdaptiveBands(base, AudioContentType.SPEECH, 0.4f)
        assertTrue(speech[5] > base[5])
        val loud = HorusDspMath.computeRuleBasedAdaptiveBands(base, AudioContentType.MUSIC, 0.9f)
        assertTrue(loud[1] < base[1])
    }

    @Test
    fun trendAndFuzzyPredictorRequireSufficientSamples() {
        val few = TrendPredictor.analyzeRssiTrend(listOf(RssiSample(0L, -60), RssiSample(1000L, -62)))
        assertFalse(few.sufficientData)
        val fewRisk = FuzzyConnectionPredictor.evaluate(few)
        assertEquals("INSUFFICIENT_DATA", fewRisk.status)
        assertNull(fewRisk.stabilityScore)

        val jittery = TrendPredictor.analyzeRssiTrend(
            listOf(
                RssiSample(0L, -62),
                RssiSample(1000L, -88),
                RssiSample(2000L, -65),
                RssiSample(3000L, -91),
                RssiSample(4000L, -60),
                RssiSample(5000L, -90),
            ),
        )
        val risk = FuzzyConnectionPredictor.evaluate(jittery)
        assertEquals("HIGH_BLE_VARIABILITY", risk.status)
        assertTrue((risk.stabilityScore ?: 100) < 50)
    }

    @Test
    fun ringBufferProfilersAndBatteryPredictorValidateBoundaries() {
        val rb = LockFreeAudioRingBuffer(capacity = 4, frameSizeBytes = 16)
        assertFalse(rb.write(ByteArray(16), 0))
        assertFalse(rb.write(ByteArray(16), -1))
        assertFalse(rb.write(ByteArray(8), 16))
        assertFalse(rb.write(ByteArray(32), 17))
        assertTrue(rb.write(ByteArray(16) { 7 }, 15))
        assertEquals(LockFreeAudioRingBuffer.READ_BUFFER_TOO_SMALL, rb.read(ByteArray(4)))
        val out = ByteArray(16)
        assertEquals(15, rb.read(out))

        val profiler = MicroLatencyProfiler(10)
        assertNull(profiler.getPercentileMs(50.0))
        profiler.recordSample(System.nanoTime() - 2_000_000L)
        assertTrue((profiler.getPercentileMs(50.0) ?: 0.0) >= 1.0)

        LatencyHistogram.reset()
        assertNull(LatencyHistogram.calculatePercentiles().p50Ms)
        LatencyHistogram.record(12)
        assertEquals(12, LatencyHistogram.calculatePercentiles().p50Ms)

        val bp = BatteryPredictor()
        // Requires >= 5 samples and >= 10 minutes span
        bp.observe(80, false, 0L)
        bp.observe(78, false, 3 * 60_000L)
        assertEquals("NONE", bp.estimate(3 * 60_000L).confidence)
        bp.observe(76, false, 6 * 60_000L)
        bp.observe(74, false, 9 * 60_000L)
        bp.observe(72, false, 12 * 60_000L)
        val est = bp.estimate(12 * 60_000L)
        assertEquals("MEDIUM", est.confidence)
        assertTrue(est.text.startsWith("Est."))
    }

    @Test
    fun dspMathBiquadStabilityRejectsNonFiniteAndComputesAutoPreamp() {
        for (sr in listOf(44100.0, 48000.0, 96000.0)) {
            val cLow = HorusDspMath.peakingBiquad(20.0, 12.0, q = 0.1, sampleRate = sr)
            val cHigh = HorusDspMath.peakingBiquad(sr * 0.475, -24.0, q = 24.0, sampleRate = sr)
            assertTrue(cLow.b0.isFinite() && cLow.a1.isFinite() && cLow.a2.isFinite())
            assertTrue(cHigh.b0.isFinite() && cHigh.a1.isFinite() && cHigh.a2.isFinite())
        }

        assertTrue(
            runCatching { HorusDspMath.peakingBiquad(Double.NaN, 3.0, 1.41, 48000.0) }
                .exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            runCatching { HorusDspMath.peakingBiquad(1000.0, Double.POSITIVE_INFINITY, 1.41, 48000.0) }
                .exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            runCatching { HorusDspMath.peakingBiquad(1000.0, 3.0, Double.NaN, 48000.0) }
                .exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            runCatching { HorusDspMath.peakingBiquad(23500.0, 3.0, 1.41, 48000.0) }
                .exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            runCatching { HorusDspMath.peakingBiquad(1000.0, 3.0, 25.0, 48000.0) }
                .exceptionOrNull() is IllegalArgumentException,
        )

        assertEquals(-3.0f, HorusDspMath.computeAutoPreampDb(HorusDspPreset.GAMING_FPS.bandsDb), 1e-4f)
        assertEquals(0.0f, HorusDspMath.computeAutoPreampDb(FloatArray(10) { -2.0f }), 1e-4f)
        assertTrue(
            runCatching {
                HorusDspMath.computeAutoPreampDb(floatArrayOf(0f, Float.NaN, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f))
            }.exceptionOrNull() is IllegalArgumentException,
        )
    }

    @Test
    fun twoThreadProducerConsumerMaintainsOrderAndAccountingUnderWraparound() {
        val rb = LockFreeAudioRingBuffer(capacity = 16, frameSizeBytes = 16)
        val totalFrames = 5000
        val produced = AtomicInteger(0)
        val consumed = AtomicInteger(0)
        val orderError = AtomicBoolean(false)
        val producerDone = AtomicBoolean(false)
        val latch = CountDownLatch(2)

        val producer = Thread {
            val buf = ByteArray(16)
            for (seq in 1..totalFrames) {
                ByteBuffer.wrap(buf).putInt(0, seq)
                if (rb.write(buf, 16, seq.toLong())) {
                    produced.incrementAndGet()
                }
                if (seq % 64 == 0) Thread.yield()
            }
            producerDone.set(true)
            latch.countDown()
        }

        val consumer = Thread {
            val out = ByteArray(16)
            val ts = LongArray(1)
            var lastSeq = 0
            while (!producerDone.get() || consumed.get() < produced.get()) {
                val n = rb.read(out, ts)
                if (n == 16) {
                    val seq = ByteBuffer.wrap(out).getInt(0)
                    if (seq <= lastSeq || ts[0] != seq.toLong()) {
                        orderError.set(true)
                    }
                    lastSeq = seq
                    consumed.incrementAndGet()
                } else {
                    Thread.yield()
                }
            }
            latch.countDown()
        }

        producer.start()
        consumer.start()
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        assertFalse("Sequence order corrupted in two-thread SPSC ring buffer", orderError.get())
        assertEquals(produced.get(), consumed.get())
        assertEquals(totalFrames.toLong(), produced.get().toLong() + rb.droppedFrameCount())
    }
}
