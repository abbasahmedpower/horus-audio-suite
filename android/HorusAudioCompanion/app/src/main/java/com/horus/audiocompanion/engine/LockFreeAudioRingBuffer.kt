package com.horus.audiocompanion.engine

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Lock-free SPSC ring buffer for fixed-size PCM16 audio frames.
 * - Producer thread calls [write] and optionally [requestClear].
 * - Consumer thread calls [read] (and [clear] only when playback is stopped or exclusively from consumer).
 */
class LockFreeAudioRingBuffer(
    val capacity: Int,
    val frameSizeBytes: Int,
) {
    companion object {
        const val READ_EMPTY = -1
        const val READ_BUFFER_TOO_SMALL = -2
    }

    init {
        require(capacity > 0 && (capacity and (capacity - 1)) == 0) { "Capacity must be power of 2" }
        require(frameSizeBytes > 0) { "Frame size must be positive" }
    }

    private val mask = (capacity - 1).toLong()
    private val slots: Array<ByteArray> = Array(capacity) { ByteArray(frameSizeBytes) }
    private val slotLen = IntArray(capacity)
    private val slotTimestampUs = LongArray(capacity)

    private val head = AtomicLong(0)
    private val tail = AtomicLong(0)
    private val droppedFrames = AtomicLong(0)
    private val clearPending = AtomicBoolean(false)

    fun write(src: ByteArray, len: Int, timestampUs: Long = 0L): Boolean {
        if (len <= 0 || len > src.size || len > frameSizeBytes) return false
        val t = tail.get()
        val h = head.get()
        if (t - h > mask) {
            droppedFrames.incrementAndGet()
            return false
        }

        val idx = (t and mask).toInt()
        System.arraycopy(src, 0, slots[idx], 0, len)
        slotLen[idx] = len
        slotTimestampUs[idx] = timestampUs
        tail.lazySet(t + 1)
        return true
    }

    /**
     * Reads next audio frame into [out].
     * Optionally writes the frame timestamp into [outTimestampUs][0] without heap allocation.
     * Returns byte count (> 0), [READ_EMPTY] (-1), or [READ_BUFFER_TOO_SMALL] (-2).
     */
    fun read(out: ByteArray, outTimestampUs: LongArray? = null): Int {
        if (clearPending.compareAndSet(true, false)) {
            head.lazySet(tail.get())
            return READ_EMPTY
        }

        val h = head.get()
        val t = tail.get()
        if (h == t) return READ_EMPTY

        val idx = (h and mask).toInt()
        val len = slotLen[idx]
        if (len <= 0) {
            head.lazySet(h + 1)
            return READ_EMPTY
        }
        if (len > out.size) return READ_BUFFER_TOO_SMALL

        System.arraycopy(slots[idx], 0, out, 0, len)
        if (outTimestampUs != null && outTimestampUs.isNotEmpty()) {
            outTimestampUs[0] = slotTimestampUs[idx]
        }
        head.lazySet(h + 1)
        return len
    }

    fun availableFrames(): Int = (tail.get() - head.get()).toInt().coerceAtLeast(0)

    fun droppedFrameCount(): Long = droppedFrames.get()

    /** Thread-safe clear request from producer or UI thread during active playback. */
    fun requestClear() {
        clearPending.set(true)
    }

    /** Direct clear: call ONLY from the consumer thread or when producer/consumer are stopped. */
    fun clear() {
        clearPending.set(false)
        head.set(tail.get())
    }
}
