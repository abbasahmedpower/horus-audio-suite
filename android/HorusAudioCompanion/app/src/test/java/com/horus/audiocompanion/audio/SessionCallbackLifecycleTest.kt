package com.horus.audiocompanion.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Targeted H3 regression tests proving AudioPlaybackCallback & receiver registration lifecycle
 * is thread-safe, idempotent, non-accumulating across start/stop/restart/route-change cycles,
 * and sealed after permanent release.
 */
class SessionCallbackLifecycleTest {

    private class FakeRegistrarHarness(
        private val failPlaybackRegisterOnce: Boolean = false,
        private val throwOnUnregister: Boolean = false,
    ) {
        val effectRegCount = AtomicInteger(0)
        val effectUnregCount = AtomicInteger(0)
        val noisyRegCount = AtomicInteger(0)
        val noisyUnregCount = AtomicInteger(0)
        val deviceRegCount = AtomicInteger(0)
        val deviceUnregCount = AtomicInteger(0)
        val playbackRegCount = AtomicInteger(0)
        val playbackUnregCount = AtomicInteger(0)
        val activePlaybackRegistrations = AtomicInteger(0)
        val peakActivePlaybackRegistrations = AtomicInteger(0)
        private val failedOnce = AtomicInteger(0)

        val registrar = SessionCallbackRegistrar(
            registerEffectReceiver = { effectRegCount.incrementAndGet() },
            unregisterEffectReceiver = {
                effectUnregCount.incrementAndGet()
                if (throwOnUnregister) throw IllegalArgumentException("Receiver not registered")
            },
            registerNoisyReceiver = { noisyRegCount.incrementAndGet() },
            unregisterNoisyReceiver = {
                noisyUnregCount.incrementAndGet()
                if (throwOnUnregister) throw IllegalArgumentException("Noisy receiver not registered")
            },
            registerDeviceCallback = { deviceRegCount.incrementAndGet() },
            unregisterDeviceCallback = {
                deviceUnregCount.incrementAndGet()
                if (throwOnUnregister) throw IllegalStateException("Device callback error")
            },
            registerPlaybackCallback = {
                if (failPlaybackRegisterOnce && failedOnce.compareAndSet(0, 1)) {
                    throw SecurityException("Transient AudioManager failure")
                }
                playbackRegCount.incrementAndGet()
                val cur = activePlaybackRegistrations.incrementAndGet()
                peakActivePlaybackRegistrations.accumulateAndGet(cur) { prev, next -> maxOf(prev, next) }
            },
            unregisterPlaybackCallback = {
                playbackUnregCount.incrementAndGet()
                activePlaybackRegistrations.decrementAndGet()
                if (throwOnUnregister) throw IllegalStateException("Playback callback already removed")
            },
        )
    }

    @Test
    fun repeatedStartStopCycles_neverAccumulatePlaybackCallbackRegistrations() {
        val h = FakeRegistrarHarness()

        repeat(25) {
            // Simulate multiple idempotent calls per active session (service start + activity recreate + route change)
            assertTrue(h.registrar.ensureRegistered())
            assertTrue(h.registrar.ensureRegistered())
            assertTrue(h.registrar.ensureRegistered())
            assertEquals(1, h.activePlaybackRegistrations.get())
            assertTrue(h.registrar.isPlaybackCallbackRegistered)
            assertTrue(h.registrar.isActive)

            // Repeated unregister calls must be idempotent
            h.registrar.unregisterAll()
            h.registrar.unregisterAll()
            assertEquals(0, h.activePlaybackRegistrations.get())
            assertFalse(h.registrar.isPlaybackCallbackRegistered)
            assertFalse(h.registrar.isActive)
        }

        assertEquals(25, h.playbackRegCount.get())
        assertEquals(25, h.playbackUnregCount.get())
        assertEquals(1, h.peakActivePlaybackRegistrations.get())
        assertEquals(0, h.activePlaybackRegistrations.get())
    }

    @Test
    fun concurrentEnsureRegistered_acrossMultipleThreads_registersExactlyOnce() {
        val h = FakeRegistrarHarness()
        val threads = 12
        val pool = Executors.newFixedThreadPool(threads)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threads)

        try {
            repeat(threads) {
                pool.execute {
                    startGate.await(5, TimeUnit.SECONDS)
                    repeat(50) {
                        h.registrar.ensureRegistered()
                    }
                    doneGate.countDown()
                }
            }
            startGate.countDown()
            assertTrue(doneGate.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        assertEquals(1, h.effectRegCount.get())
        assertEquals(1, h.noisyRegCount.get())
        assertEquals(1, h.deviceRegCount.get())
        assertEquals(1, h.playbackRegCount.get())
        assertEquals(1, h.peakActivePlaybackRegistrations.get())
        assertEquals(1, h.activePlaybackRegistrations.get())
    }

    @Test
    fun release_sealsRegistrarAgainstLateReregistrationAndDuplicateUnregister() {
        val h = FakeRegistrarHarness(throwOnUnregister = true)

        assertTrue(h.registrar.ensureRegistered())
        assertEquals(1, h.activePlaybackRegistrations.get())

        h.registrar.release()
        h.registrar.release()

        assertTrue(h.registrar.isReleased)
        assertFalse(h.registrar.isActive)
        assertEquals(1, h.playbackUnregCount.get())
        assertEquals(0, h.activePlaybackRegistrations.get())

        // Late service/activity call after release must NOT re-register callbacks
        assertFalse(h.registrar.ensureRegistered())
        assertEquals(1, h.playbackRegCount.get())
        assertEquals(0, h.activePlaybackRegistrations.get())
    }

    @Test
    fun transientRegistrationFailure_retriesCleanlyOnNextEnsureRegistered() {
        val h = FakeRegistrarHarness(failPlaybackRegisterOnce = true)

        assertTrue(h.registrar.ensureRegistered())
        assertFalse("Failed playback callback registration must not mark flag true", h.registrar.isPlaybackCallbackRegistered)
        assertEquals(0, h.activePlaybackRegistrations.get())

        // Retry succeeds cleanly without duplicating already-registered receivers
        assertTrue(h.registrar.ensureRegistered())
        assertTrue(h.registrar.isPlaybackCallbackRegistered)
        assertEquals(1, h.effectRegCount.get())
        assertEquals(1, h.noisyRegCount.get())
        assertEquals(1, h.deviceRegCount.get())
        assertEquals(1, h.playbackRegCount.get())
        assertEquals(1, h.activePlaybackRegistrations.get())
    }
}
