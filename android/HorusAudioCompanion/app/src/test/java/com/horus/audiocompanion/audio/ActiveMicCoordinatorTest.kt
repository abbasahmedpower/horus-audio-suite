package com.horus.audiocompanion.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ActiveMicCoordinatorTest {

    private var fakeNoiseCompRunning = false
    private var fakeTransparencyRunning = false

    private lateinit var coordinator: ActiveMicCoordinator

    @Before
    fun setUp() {
        fakeNoiseCompRunning = false
        fakeTransparencyRunning = false

        coordinator = ActiveMicCoordinator(
            onStopVirtualShield = {
                fakeNoiseCompRunning = false
            },
            onStopTransparency = {
                fakeTransparencyRunning = false
            },
            onStartVirtualShield = {
                fakeNoiseCompRunning = true
            },
            onStartTransparency = {
                fakeTransparencyRunning = true
            },
        )
    }

    @Test
    fun testDefaultStateIsOff() {
        assertEquals(ActiveMicMode.OFF, coordinator.mode.value)
        assertFalse(fakeNoiseCompRunning)
        assertFalse(fakeTransparencyRunning)
    }

    @Test
    fun testSwitchToVirtualNoiseShieldStartsOnlyNoiseComp() {
        coordinator.switchTo(ActiveMicMode.VIRTUAL_NOISE_SHIELD)
        assertEquals(ActiveMicMode.VIRTUAL_NOISE_SHIELD, coordinator.mode.value)
        assertTrue(fakeNoiseCompRunning)
        assertFalse(fakeTransparencyRunning)
    }

    @Test
    fun testSwitchFromNoiseShieldToTransparencyStopsNoiseShieldFirst() {
        coordinator.switchTo(ActiveMicMode.VIRTUAL_NOISE_SHIELD)
        assertTrue(fakeNoiseCompRunning)

        coordinator.switchTo(ActiveMicMode.TRANSPARENCY)
        assertEquals(ActiveMicMode.TRANSPARENCY, coordinator.mode.value)
        assertFalse("Noise Shield must be stopped before or when entering Transparency", fakeNoiseCompRunning)
        assertTrue("Transparency must be running", fakeTransparencyRunning)
    }

    @Test
    fun testSwitchFromTransparencyToNoiseShieldStopsTransparencyFirst() {
        coordinator.switchTo(ActiveMicMode.TRANSPARENCY)
        assertTrue(fakeTransparencyRunning)

        coordinator.switchTo(ActiveMicMode.VIRTUAL_NOISE_SHIELD)
        assertEquals(ActiveMicMode.VIRTUAL_NOISE_SHIELD, coordinator.mode.value)
        assertFalse("Transparency must be stopped before or when entering Noise Shield", fakeTransparencyRunning)
        assertTrue("Noise Shield must be running", fakeNoiseCompRunning)
    }

    @Test
    fun testSwitchToOffReleasesBoth() {
        coordinator.switchTo(ActiveMicMode.TRANSPARENCY)
        coordinator.switchTo(ActiveMicMode.OFF)
        assertEquals(ActiveMicMode.OFF, coordinator.mode.value)
        assertFalse(fakeNoiseCompRunning)
        assertFalse(fakeTransparencyRunning)
    }
}
