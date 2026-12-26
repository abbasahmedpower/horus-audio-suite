package com.horus.audiocompanion.bluetooth

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class Slice3BleAndNanoHardeningTest {

    @Test
    fun singleShotGuard_preventsDoubleResumeOnRacingDisconnectAndDiscovery() {
        val guard = SingleShotGattGate()
        val resumeCount = AtomicInteger(0)

        assertTrue(guard.tryClaim { resumeCount.incrementAndGet() })
        assertFalse(guard.tryClaim { resumeCount.incrementAndGet() })
        assertFalse(guard.tryClaim { resumeCount.incrementAndGet() })
        assertEquals(1, resumeCount.get())
    }

    @Test
    fun readSerializer_serializesConcurrentReadsAndIgnoresDuplicateCallbacks() = runBlocking {
        val serializer = BleCharacteristicReadSerializer()
        val firstPayload = byteArrayOf(0x01, 0x02)
        val secondPayload = byteArrayOf(0x03, 0x04)

        val d1 = async {
            serializer.executeRead {
                // Simulate async BLE callback completing read #1 plus a duplicate callback
                launch {
                    delay(15L)
                    serializer.complete(status = 0, value = firstPayload)
                    // Duplicate callback must be safely ignored
                    serializer.complete(status = 0, value = byteArrayOf(0x7F))
                }
                true
            }
        }
        val d2 = async {
            delay(5L)
            serializer.executeRead {
                launch {
                    delay(15L)
                    serializer.complete(status = 0, value = secondPayload)
                }
                true
            }
        }

        assertArrayEquals(firstPayload, d1.await())
        assertArrayEquals(secondPayload, d2.await())
    }

    @Test
    fun readSerializer_propagatesCancellationAndClearsPendingSlot() = runBlocking {
        val serializer = BleCharacteristicReadSerializer()
        val timedOut = withTimeoutOrNull(30L) {
            serializer.executeRead { true }
        }
        assertNull("Uncompleted read should time out cleanly", timedOut)
        assertFalse("Pending slot must be cleared after cancellation", serializer.hasPendingRead())

        // Subsequent read after cancellation must still work cleanly
        val payload = byteArrayOf(0x42)
        val recovered = async {
            serializer.executeRead {
                launch {
                    delay(10L)
                    serializer.complete(status = 0, value = payload)
                }
                true
            }
        }.await()
        assertArrayEquals(payload, recovered)
    }

    @Test
    fun lifecycleScopeHolder_supportsIdempotentStartStopStartWithoutLeak() {
        val holder = BleLifecycleScopeHolder()
        assertFalse(holder.isActive())

        val s1 = holder.startIfNeeded()
        assertNotNull(s1)
        assertTrue(s1.isActive)
        assertTrue(holder.isActive())

        // Idempotent second start returns same active scope
        val s1Again = holder.startIfNeeded()
        assertEquals(s1, s1Again)

        // Stop cancels scope cleanly; double stop is a no-op
        holder.stop()
        assertFalse(s1.isActive)
        assertFalse(holder.isActive())
        holder.stop()

        // Restart creates a fresh active scope
        val s2 = holder.startIfNeeded()
        assertNotSame(s1, s2)
        assertTrue(s2.isActive)
        assertTrue(holder.isActive())
        holder.stop()
        assertFalse(s2.isActive)
    }

    @Test
    fun readSerializer_rethrowsCancellationWhenCallerCancelledDirectly() = runBlocking {
        val serializer = BleCharacteristicReadSerializer()
        var caughtCancellation = false
        val job = launch {
            try {
                serializer.executeRead { true }
            } catch (ce: CancellationException) {
                caughtCancellation = true
                throw ce
            }
        }
        delay(15L)
        job.cancel()
        job.join()
        assertTrue("CancellationException must propagate", caughtCancellation)
        assertFalse(serializer.hasPendingRead())
    }
}
