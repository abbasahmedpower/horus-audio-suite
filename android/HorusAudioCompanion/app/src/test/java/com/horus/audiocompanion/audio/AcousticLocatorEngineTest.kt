package com.horus.audiocompanion.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs

class AcousticLocatorEngineTest {
    @Test
    fun stateMachine_enforcesClosedTransitionGraphForAllPairs() {
        val allStates = LocatorLifecycleState.entries
        for (from in allStates) {
            val legal = LocatorStateMachine.LEGAL_TRANSITIONS[from].orEmpty()
            for (to in allStates) {
                val sm = LocatorStateMachine()
                // Drive sm into `from` via valid path
                when (from) {
                    LocatorLifecycleState.IDLE -> Unit
                    LocatorLifecycleState.CHECKING_ROUTE -> sm.transition(LocatorLifecycleState.CHECKING_ROUTE)
                    LocatorLifecycleState.REQUESTING_FOCUS -> {
                        sm.transition(LocatorLifecycleState.CHECKING_ROUTE)
                        sm.transition(LocatorLifecycleState.REQUESTING_FOCUS)
                    }
                    LocatorLifecycleState.STARTING -> {
                        sm.transition(LocatorLifecycleState.CHECKING_ROUTE)
                        sm.transition(LocatorLifecycleState.REQUESTING_FOCUS)
                        sm.transition(LocatorLifecycleState.STARTING)
                    }
                    LocatorLifecycleState.PLAYING -> {
                        sm.transition(LocatorLifecycleState.CHECKING_ROUTE)
                        sm.transition(LocatorLifecycleState.REQUESTING_FOCUS)
                        sm.transition(LocatorLifecycleState.STARTING)
                        sm.transition(LocatorLifecycleState.PLAYING)
                    }
                    LocatorLifecycleState.STOPPING -> {
                        sm.transition(LocatorLifecycleState.CHECKING_ROUTE)
                        sm.transition(LocatorLifecycleState.STOPPING)
                    }
                    LocatorLifecycleState.COMPLETED -> {
                        sm.transition(LocatorLifecycleState.CHECKING_ROUTE)
                        sm.transition(LocatorLifecycleState.REQUESTING_FOCUS)
                        sm.transition(LocatorLifecycleState.STARTING)
                        sm.transition(LocatorLifecycleState.PLAYING)
                        sm.transition(LocatorLifecycleState.COMPLETED)
                    }
                    LocatorLifecycleState.BLOCKED -> sm.transition(LocatorLifecycleState.BLOCKED)
                    LocatorLifecycleState.ERROR -> sm.transition(LocatorLifecycleState.ERROR)
                    LocatorLifecycleState.RELEASED -> sm.markReleased()
                }

                val ok = sm.transition(to)
                assertEquals("Transition $from -> $to mismatch", to in legal, ok)
                if (!ok) {
                    assertTrue(
                        sm.lastError == LocatorErrorCode.INVALID_STATE_TRANSITION ||
                            sm.lastError == LocatorErrorCode.ALREADY_RELEASED,
                    )
                }
            }
        }
    }

    @Test
    fun stateMachine_survives1000RandomizedLifecycleSequences() {
        val rng = Random(42L)
        val sm = LocatorStateMachine()
        val states = LocatorLifecycleState.entries.filter { it != LocatorLifecycleState.RELEASED }
        for (step in 0 until 1000) {
            val target = states[rng.nextInt(states.size)]
            val before = sm.state
            val ok = sm.transition(target)
            if (ok) {
                assertEquals(target, sm.state)
            } else {
                assertEquals(before, sm.state)
            }
        }
        sm.markReleased()
        assertFalse(sm.canStart())
        assertFalse(sm.transition(LocatorLifecycleState.CHECKING_ROUTE))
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
