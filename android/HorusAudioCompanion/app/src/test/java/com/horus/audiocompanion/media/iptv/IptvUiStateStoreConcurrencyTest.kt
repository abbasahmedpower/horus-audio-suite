package com.horus.audiocompanion.media.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Targeted H4 regression tests proving [IptvUiStateStore] has zero lost updates under concurrent
 * background parser progress ticks and UI thread edits, and discards stale cancelled/superseded loads.
 */
class IptvUiStateStoreConcurrencyTest {

    @Test
    fun concurrentParsedCountAndUiEdits_haveZeroLostUpdates() {
        val store = IptvUiStateStore()
        val gen = store.beginM3uLoad()

        val pool = Executors.newFixedThreadPool(6)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(6)

        try {
            // 3 background parser threads emitting high-frequency parsedCount ticks up to 5000
            repeat(3) { workerIdx ->
                pool.execute {
                    startGate.await(5, TimeUnit.SECONDS)
                    for (i in 1..5000) {
                        if (i % 3 == workerIdx) {
                            store.reportParsedCount(gen, i)
                        }
                    }
                    doneGate.countDown()
                }
            }
            // Concurrent UI mutations on distinct state fields (none may be lost by parsedCount writes)
            pool.execute {
                startGate.await(5, TimeUnit.SECONDS)
                repeat(2001) { store.update { it.copy(favoritesOnly = !it.favoritesOnly) } } // odd -> true
                doneGate.countDown()
            }
            pool.execute {
                startGate.await(5, TimeUnit.SECONDS)
                repeat(2001) { store.update { it.copy(gridMode = !it.gridMode) } } // odd -> true
                doneGate.countDown()
            }
            pool.execute {
                startGate.await(5, TimeUnit.SECONDS)
                for (i in 1..2000) {
                    store.update { it.copy(searchQuery = "q-$i") }
                }
                store.update { it.copy(parentalControlEnabled = true) }
                doneGate.countDown()
            }

            startGate.countDown()
            assertTrue(doneGate.await(15, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        val finalState = store.current
        assertEquals(5000, finalState.parsedCount)
        assertTrue("favoritesOnly update must not be lost", finalState.favoritesOnly)
        assertTrue("gridMode update must not be lost", finalState.gridMode)
        assertTrue("parentalControlEnabled update must not be lost", finalState.parentalControlEnabled)
        assertEquals("q-2000", finalState.searchQuery)
        assertTrue(finalState.isLoading)
    }

    @Test
    fun cancelledLoad_ignoresStaleProgressAndCompletionCallbacks() {
        val store = IptvUiStateStore()
        val gen1 = store.beginM3uLoad()
        store.reportParsedCount(gen1, 250)
        assertEquals(250, store.current.parsedCount)

        store.cancelLoad()
        assertFalse(store.current.isLoading)

        // Late ticks and completion from cancelled generation must be ignored
        store.reportParsedCount(gen1, 900)
        assertEquals(250, store.current.parsedCount)
        assertFalse(store.completeM3uLoad(gen1, 900))
        assertNull(store.current.statusDetail)
        assertFalse(store.failLoad(gen1, "stale error"))
        assertNull(store.current.errorMessage)
    }

    @Test
    fun supersededLoad_rejectsOldGenerationAndAppliesNewGenerationCleanly() {
        val store = IptvUiStateStore()
        val gen1 = store.beginM3uLoad()
        store.reportParsedCount(gen1, 400)

        val gen2 = store.beginM3uLoad()
        assertEquals(0, store.current.parsedCount)

        // Old generation ticks must not pollute new load
        store.reportParsedCount(gen1, 999)
        assertEquals(0, store.current.parsedCount)

        // New generation ticks and completion apply cleanly
        store.reportParsedCount(gen2, 120)
        store.reportParsedCount(gen2, 80) // out-of-order smaller tick does not regress count
        assertEquals(120, store.current.parsedCount)

        assertTrue(store.completeM3uLoad(gen2, 120))
        assertFalse(store.current.isLoading)
        assertEquals("120", store.current.statusDetail)
    }
}
