package com.horus.audiocompanion.audio

import android.media.AudioTrack
import java.util.concurrent.atomic.AtomicBoolean

data class PcmWriteTelemetry(
    val framesRequested: Long = 0L,
    val framesWritten: Long = 0L,
    val droppedFrames: Long = 0L,
    val zeroWriteRetries: Long = 0L,
    val writeErrors: Long = 0L,
    val lastErrorCode: Int = 0,
)

fun interface PcmSampleSink {
    fun write(buffer: FloatArray, offset: Int, count: Int): Int
}

sealed class PcmWriteOutcome {
    data class Completed(val samplesWritten: Int) : PcmWriteOutcome()
    data object Cancelled : PcmWriteOutcome()
    data class Failed(val errorCode: Int, val reason: String) : PcmWriteOutcome()
}

/**
 * Shared bounded PCM output writer handling partial writes, zero writes,
 * AudioTrack error codes, and cancellation without infinite retry loops.
 */
class PcmOutputWriter(
    private val channels: Int = 2,
    private val maxConsecutiveZeroWrites: Int = 8,
) {
    var framesRequested: Long = 0L
        private set
    var framesWritten: Long = 0L
        private set
    var droppedFrames: Long = 0L
        private set
    var zeroWriteRetries: Long = 0L
        private set
    var writeErrors: Long = 0L
        private set
    var lastErrorCode: Int = 0
        private set

    fun writeAll(
        sink: PcmSampleSink,
        buffer: FloatArray,
        sampleCount: Int,
        cancelFlag: AtomicBoolean,
    ): PcmWriteOutcome {
        val safeCount = sampleCount.coerceIn(0, buffer.size)
        val ch = channels.coerceAtLeast(1)
        framesRequested += safeCount / ch

        var offset = 0
        var consecutiveZeros = 0
        while (offset < safeCount) {
            if (cancelFlag.get()) {
                droppedFrames += (safeCount - offset) / ch
                return PcmWriteOutcome.Cancelled
            }
            val remaining = safeCount - offset
            val res = sink.write(buffer, offset, remaining)
            when {
                res > 0 -> {
                    val accepted = res.coerceAtMost(remaining)
                    offset += accepted
                    framesWritten += accepted / ch
                    consecutiveZeros = 0
                }
                res == 0 -> {
                    consecutiveZeros++
                    zeroWriteRetries++
                    if (consecutiveZeros >= maxConsecutiveZeroWrites) {
                        droppedFrames += (safeCount - offset) / ch
                        writeErrors++
                        lastErrorCode = -1001
                        return PcmWriteOutcome.Failed(
                            errorCode = -1001,
                            reason = "Audio sink stalled after $maxConsecutiveZeroWrites consecutive zero writes",
                        )
                    }
                }
                else -> {
                    droppedFrames += (safeCount - offset) / ch
                    writeErrors++
                    lastErrorCode = res
                    val label = when (res) {
                        AudioTrack.ERROR_DEAD_OBJECT -> "ERROR_DEAD_OBJECT"
                        AudioTrack.ERROR_INVALID_OPERATION -> "ERROR_INVALID_OPERATION"
                        AudioTrack.ERROR_BAD_VALUE -> "ERROR_BAD_VALUE"
                        else -> "AUDIO_WRITE_ERROR($res)"
                    }
                    return PcmWriteOutcome.Failed(errorCode = res, reason = label)
                }
            }
        }
        return PcmWriteOutcome.Completed(offset)
    }

    fun snapshot(): PcmWriteTelemetry = PcmWriteTelemetry(
        framesRequested = framesRequested,
        framesWritten = framesWritten,
        droppedFrames = droppedFrames,
        zeroWriteRetries = zeroWriteRetries,
        writeErrors = writeErrors,
        lastErrorCode = lastErrorCode,
    )
}
