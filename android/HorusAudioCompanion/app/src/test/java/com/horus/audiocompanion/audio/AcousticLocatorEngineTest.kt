package com.horus.audiocompanion.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class AcousticLocatorEngineTest {
    @Test
    fun stateMachine_enforcesLifecycleAndReleaseGuard() {
        val sm = LocatorStateMachine()
        assertEquals(LocatorLifecycleState.IDLE, sm.state)
        assertTrue(sm.canStart())

        assertTrue(sm.transition(LocatorLifecycleState.CHECKING_ROUTE))
        assertFalse(sm.canStart())

        assertTrue(sm.transition(LocatorLifecycleState.PLAYING))
        assertFalse(sm.canStart())

        assertTrue(sm.transition(LocatorLifecycleState.COMPLETED))
        assertTrue(sm.canStart())

        sm.markReleased()
        assertFalse(sm.canStart())
        assertFalse(sm.transition(LocatorLifecycleState.PLAYING))
    }

    @Test
    fun generator_isolatesChannelsRespectsCeilingAndHasZeroNan() {
        for (sr in listOf(44100, 48000)) {
            val leftBuf = FloatArray(1024)
            AcousticLocatorGenerator.fillStereoChirpBlock(leftBuf, sr, 0L, LocatorChannel.LEFT, amplitude = 2.0f)
            var leftPeak = 0f
            var rightPeak = 0f
            for (i in leftBuf.indices step 2) {
                assertTrue(leftBuf[i].isFinite() && leftBuf[i + 1].isFinite())
                leftPeak = maxOf(leftPeak, abs(leftBuf[i]))
                rightPeak = maxOf(rightPeak, abs(leftBuf[i + 1]))
            }
            assertTrue("Expected left peak > 0.05", leftPeak > 0.05f)
            assertTrue("Expected hard ceiling <= 0.50, got $leftPeak", leftPeak <= AcousticLocatorGenerator.HARD_CEILING_AMPLITUDE + 1e-5f)
            assertEquals("Expected right channel silent in LEFT mode", 0.0f, rightPeak, 1e-6f)
        }
    }

    @Test
    fun generator_startsAtZeroForClickFreeFadeIn() {
        val buf = FloatArray(256)
        AcousticLocatorGenerator.fillStereoChirpBlock(buf, 48000, 0L, LocatorChannel.BOTH)
        assertEquals(0.0f, buf[0], 1e-6f)
        assertEquals(0.0f, buf[1], 1e-6f)
    }
}
