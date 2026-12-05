package com.horus.audiocompanion.audio

import android.media.AudioTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class PcmOutputWriterTest {
    @Test
    fun writeAll_handlesPartialWritesWithoutDroppingFrames() {
        val writer = PcmOutputWriter(channels = 2)
        val buf = FloatArray(100) { 0.1f }
        val sink = PcmSampleSink { _, _, count -> minOf(count, 30) }
        val outcome = writer.writeAll(sink, buf, buf.size, AtomicBoolean(false))
        assertEquals(PcmWriteOutcome.Completed(100), outcome)
        val snap = writer.snapshot()
        assertEquals(50L, snap.framesRequested)
        assertEquals(50L, snap.framesWritten)
        assertEquals(0L, snap.droppedFrames)
        assertEquals(0L, snap.writeErrors)
    }

    @Test
    fun writeAll_boundsZeroWriteRetriesAndReportsFailure() {
        val writer = PcmOutputWriter(channels = 2, maxConsecutiveZeroWrites = 4)
        val buf = FloatArray(20)
        val sink = PcmSampleSink { _, _, _ -> 0 }
        val outcome = writer.writeAll(sink, buf, buf.size, AtomicBoolean(false))
        assertTrue(outcome is PcmWriteOutcome.Failed)
        val snap = writer.snapshot()
        assertEquals(4L, snap.zeroWriteRetries)
        assertEquals(10L, snap.droppedFrames)
        assertEquals(1L, snap.writeErrors)
    }

    @Test
    fun writeAll_reportsDeadObjectAndBadValue() {
        for (err in listOf(AudioTrack.ERROR_DEAD_OBJECT, AudioTrack.ERROR_INVALID_OPERATION, AudioTrack.ERROR_BAD_VALUE)) {
            val writer = PcmOutputWriter(channels = 2)
            val outcome = writer.writeAll(PcmSampleSink { _, _, _ -> err }, FloatArray(16), 16, AtomicBoolean(false))
            assertTrue(outcome is PcmWriteOutcome.Failed)
            assertEquals(err, (outcome as PcmWriteOutcome.Failed).errorCode)
        }
    }

    @Test
    fun writeAll_stopsPromptlyOnCancellation() {
        val writer = PcmOutputWriter(channels = 2)
        val cancel = AtomicBoolean(true)
        val outcome = writer.writeAll(PcmSampleSink { _, _, count -> count }, FloatArray(16), 16, cancel)
        assertEquals(PcmWriteOutcome.Cancelled, outcome)
        assertEquals(8L, writer.snapshot().droppedFrames)
    }
}
