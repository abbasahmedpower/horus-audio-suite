package com.horus.audiocompanion.engine

import java.util.concurrent.atomic.AtomicLong

/**
 * Lock-free SPSC ring buffer for fixed-size PCM16 audio frames.
 * Validates input/output lengths strictly to prevent malformed frames from corrupting state.
 */
class LockFreeAudioRingBuffer(
    capacity: Int,
    private val frameSizeBytes: Int,
) {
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

    fun write(src: ByteArray, len: Int, timestampUs: Long = 0L): Boolean {
        if (len <= 0 || len > src.size || len > frameSizeBytes) return false
        val t = tail.get()
        val h = head.get()
        if (t - h > mask) return false

        val idx = (t and mask).toInt()
        System.arraycopy(src, 0, slots[idx], 0, len)
        slotLen[idx] = len
        slotTimestampUs[idx] = timestampUs
        tail.lazySet(t + 1)
        return true
    }

    fun read(out: ByteArray): Int {
        val h = head.get()
        val t = tail.get()
        if (h == t) return -1

        val idx = (h and mask).toInt()
        val len = slotLen[idx]
        if (len <= 0 || len > out.size) return -1
        System.arraycopy(slots[idx], 0, out, 0, len)
        head.lazySet(h + 1)
        return len
    }

    fun availableFrames(): Int = (tail.get() - head.get()).toInt().coerceAtLeast(0)

    fun clear() {
        head.set(tail.get())
    }
}
