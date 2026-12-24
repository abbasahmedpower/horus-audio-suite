package com.horus.audiocompanion.ai

import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * HORUS OMNI Phase 3 — Bounded Single-Producer / Single-Consumer (SPSC) Audio Ring Buffer.
 * - Pre-allocated fixed-capacity FloatArray (power-of-two capacity).
 * - Non-blocking audio producer with explicit drop-newest overflow policy.
 * - Sanitizes NaN / ±Inf samples to 0.0f and tracks overflow, underflow, dropped, and invalid counts.
 * - Zero heap allocations during [offer] and [poll].
 */
class HorusSpscAudioRingBuffer(capacityPowerOfTwo: Int = 4096) {
    init {
        require(capacityPowerOfTwo > 0 && (capacityPowerOfTwo and (capacityPowerOfTwo - 1)) == 0) {
            "Capacity must be a positive power of two, got $capacityPowerOfTwo"
        }
    }

    val capacity: Int = capacityPowerOfTwo
    private val mask: Int = capacity - 1
    private val buffer = FloatArray(capacity)

    private val writeIndex = AtomicLong(0L)
    private val readIndex = AtomicLong(0L)
    private val overflowCountAtomic = AtomicLong(0L)
    private val underflowCountAtomic = AtomicLong(0L)
    private val droppedSamplesAtomic = AtomicLong(0L)
    private val invalidSamplesAtomic = AtomicLong(0L)

    val overflowCount: Long get() = overflowCountAtomic.get()
    val underflowCount: Long get() = underflowCountAtomic.get()
    val droppedSamples: Long get() = droppedSamplesAtomic.get()
    val invalidSamples: Long get() = invalidSamplesAtomic.get()

    fun availableToRead(): Int = (writeIndex.get() - readIndex.get()).toInt().coerceIn(0, capacity)

    fun availableToWrite(): Int = (capacity - availableToRead()).coerceIn(0, capacity)

    /**
     * Producer-side non-blocking write. Drops excess tail samples cleanly on overflow.
     * Returns number of samples written.
     */
    fun offer(src: FloatArray, offset: Int = 0, length: Int = src.size - offset): Int {
        if (length <= 0 || offset < 0 || offset + length > src.size) return 0
        val r = readIndex.get()
        val w = writeIndex.get()
        val free = (capacity - (w - r).toInt()).coerceIn(0, capacity)
        val toWrite = minOf(length, free)
        if (toWrite < length) {
            overflowCountAtomic.incrementAndGet()
            droppedSamplesAtomic.addAndGet((length - toWrite).toLong())
        }
        var curW = w
        for (i in 0 until toWrite) {
            val raw = src[offset + i]
            val clean = if (raw.isFinite()) raw else {
                invalidSamplesAtomic.incrementAndGet()
                0.0f
            }
            buffer[(curW and mask.toLong()).toInt()] = clean
            curW++
        }
        writeIndex.lazySet(curW)
        return toWrite
    }

    /**
     * Consumer-side non-blocking read. Returns number of samples read.
     */
    fun poll(dst: FloatArray, offset: Int = 0, length: Int = dst.size - offset): Int {
        if (length <= 0 || offset < 0 || offset + length > dst.size) return 0
        val w = writeIndex.get()
        val r = readIndex.get()
        val avail = (w - r).toInt().coerceIn(0, capacity)
        val toRead = minOf(length, avail)
        if (toRead < length) {
            underflowCountAtomic.incrementAndGet()
        }
        var curR = r
        for (i in 0 until toRead) {
            dst[offset + i] = buffer[(curR and mask.toLong()).toInt()]
            curR++
        }
        readIndex.lazySet(curR)
        return toRead
    }

    fun reset() {
        readIndex.set(0L)
        writeIndex.set(0L)
        buffer.fill(0.0f)
    }
}

/**
 * Stateful anti-aliased 48 kHz -> 16 kHz (3:1) decimator for 16 kHz AI audio models.
 * - Uses a 15-tap Hann-windowed sinc low-pass FIR (normalized cutoff fc = 6.8 kHz < 8 kHz Nyquist).
 * - Maintains FIR history and decimation phase across arbitrary block boundaries.
 * - Sanitizes NaN/±Inf inputs and counts invalid samples.
 */
class Horus48kTo16kResampler {
    private val taps = 15
    private val coeffs: FloatArray = designLowPassFir(taps = taps, cutoffHz = 6800.0, sampleRateHz = 48000.0)
    private val history = FloatArray(taps)
    private var historyIdx = 0
    private var phase = 0
    private var sanitizedCount = 0L

    val invalidSampleCount: Long get() = sanitizedCount

    fun reset() {
        history.fill(0.0f)
        historyIdx = 0
        phase = 0
    }

    /**
     * Decimates mono 48 kHz [input] into [output] (capacity >= (length + 2) / 3).
     * Returns exact number of 16 kHz output samples written.
     */
    fun processBlock(input: FloatArray, length: Int = input.size, output: FloatArray): Int {
        val n = length.coerceIn(0, input.size)
        var outIdx = 0
        for (i in 0 until n) {
            val raw = input[i]
            val sample = if (raw.isFinite()) raw else {
                sanitizedCount++
                0.0f
            }
            history[historyIdx] = sample
            if (phase == 0 && outIdx < output.size) {
                var acc = 0.0f
                var h = historyIdx
                for (k in 0 until taps) {
                    acc += coeffs[k] * history[h]
                    h = if (h == 0) taps - 1 else h - 1
                }
                output[outIdx++] = acc
            }
            historyIdx = (historyIdx + 1) % taps
            phase = (phase + 1) % 3
        }
        return outIdx
    }

    companion object {
        private fun designLowPassFir(taps: Int, cutoffHz: Double, sampleRateHz: Double): FloatArray {
            val mid = (taps - 1) / 2.0
            val fc = cutoffHz / sampleRateHz
            val raw = DoubleArray(taps)
            var sum = 0.0
            for (i in 0 until taps) {
                val x = i - mid
                val sinc = if (kotlin.math.abs(x) < 1e-12) 2.0 * fc else sin(2.0 * PI * fc * x) / (PI * x)
                val w = 0.5 - 0.5 * cos(2.0 * PI * i / (taps - 1))
                val c = sinc * w
                raw[i] = c
                sum += c
            }
            return FloatArray(taps) { i -> (raw[i] / sum).toFloat() }
        }
    }
}
