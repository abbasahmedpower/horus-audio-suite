package com.horus.audiocompanion.audio

import com.horus.audiocompanion.audio.boost.AudioEffectBackend
import com.horus.audiocompanion.audio.boost.AudioEffectStatus
import com.horus.audiocompanion.audio.boost.HorusAudioEffectFactory
import com.horus.audiocompanion.audio.boost.HorusEffectHandle
import com.horus.audiocompanion.audio.boost.HorusVolumeBoostEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class HorusSessionBrainTest {
    @Test
    fun stateTracker_rejectsInvalidSessionsAndTracksOpenCloseLifecycle() {
        val tracker = SessionBrainStateTracker()
        assertEquals(0, tracker.onSessionOpened("com.spotify.music", 0, SessionEffectResult.APPLIED, "ok").size)
        assertEquals(0, tracker.onSessionOpened("", 42, SessionEffectResult.APPLIED, "ok").size)

        val opened = tracker.onSessionOpened(
            packageName = "com.spotify.music",
            audioSessionId = 104,
            result = SessionEffectResult.APPLIED,
            reason = "Attached LoudnessEnhancer",
            nowMs = 1000L,
        )
        assertEquals(1, opened.size)
        assertEquals(SessionEffectResult.APPLIED, opened[0].result)
        assertEquals(SessionEffectTier.TIER_2_ANNOUNCED_SESSION, opened[0].tier)

        val closed = tracker.onSessionClosed("com.spotify.music", 104, nowMs = 2000L)
        assertEquals(1, closed.size)
        assertEquals(SessionEffectResult.CLOSED, closed[0].result)
    }

    @Test
    fun openSessionAsync_reportsPendingFirstThenAppliedOnlyAfterVerifiedEnable() {
        val allowCreateLatch = CountDownLatch(1)
        val createdEnteredLatch = CountDownLatch(1)
        val observedTransitions = CopyOnWriteArrayList<SessionEffectResult>()

        val gatedFactory = HorusAudioEffectFactory { _, _ ->
            createdEnteredLatch.countDown()
            allowCreateLatch.await(2, TimeUnit.SECONDS)
            Result.success(
                object : HorusEffectHandle {
                    override val backendType: AudioEffectBackend = AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER
                    private var enabled = false
                    override fun setTargetGainMillibels(mb: Int): AudioEffectStatus = AudioEffectStatus.UPDATED
                    override fun setEnabled(enabled: Boolean): AudioEffectStatus {
                        this.enabled = enabled
                        return if (enabled) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
                    }
                    override fun hasControl(): Boolean = true
                    override fun release(): AudioEffectStatus {
                        enabled = false
                        return AudioEffectStatus.RELEASED
                    }
                },
            )
        }

        val engine = HorusVolumeBoostEngine(effectFactory = gatedFactory, enableGlobalMixByDefault = false)
        engine.setIntensity(50)
        engine.setMasterEnabled(true)
        assertTrue(engine.awaitIdleForTest())

        val tracker = SessionBrainStateTracker()
        HorusSessionAttachCoordinator.openSessionAsync(
            tracker = tracker,
            boostEngine = engine,
            packageName = "com.example.music",
            sessionId = 77,
            onStateUpdated = { list ->
                list.firstOrNull()?.let { observedTransitions.add(it.result) }
            },
        )

        // Before async creation finishes, state MUST be PENDING — never optimistic APPLIED
        assertTrue(createdEnteredLatch.await(2, TimeUnit.SECONDS))
        assertEquals(listOf(SessionEffectResult.PENDING), observedTransitions.toList())
        assertEquals(SessionEffectResult.PENDING, tracker.snapshot().single().result)

        allowCreateLatch.countDown()
        assertTrue(engine.awaitIdleForTest())

        assertEquals(
            listOf(SessionEffectResult.PENDING, SessionEffectResult.APPLIED),
            observedTransitions.toList(),
        )
        assertEquals(SessionEffectResult.APPLIED, tracker.snapshot().single().result)
        engine.shutdown()
    }

    @Test
    fun openSessionAsync_transitionsPendingToFailedOrUnsupportedWhenEffectFails() {
        val failingFactory = HorusAudioEffectFactory { _, _ ->
            Result.failure(IllegalStateException("OEM HAL rejected attach"))
        }
        val engine = HorusVolumeBoostEngine(effectFactory = failingFactory, enableGlobalMixByDefault = false)
        engine.setIntensity(40)
        engine.setMasterEnabled(true)
        assertTrue(engine.awaitIdleForTest())

        val tracker = SessionBrainStateTracker()
        val transitions = CopyOnWriteArrayList<SessionEffectResult>()
        HorusSessionAttachCoordinator.openSessionAsync(
            tracker = tracker,
            boostEngine = engine,
            packageName = "com.example.player",
            sessionId = 88,
            onStateUpdated = { list -> list.firstOrNull()?.let { transitions.add(it.result) } },
        )
        assertTrue(engine.awaitIdleForTest())

        assertEquals(listOf(SessionEffectResult.PENDING, SessionEffectResult.FAILED), transitions.toList())
        val finalEntry = tracker.snapshot().single()
        assertEquals(SessionEffectResult.FAILED, finalEntry.result)
        assertTrue(finalEntry.reason.contains("OEM HAL rejected attach"))
        engine.shutdown()

        val unsupportedFactory = HorusAudioEffectFactory { _, _ ->
            Result.failure(UnsupportedOperationException("Effect unsupported"))
        }
        val engine2 = HorusVolumeBoostEngine(effectFactory = unsupportedFactory, enableGlobalMixByDefault = false)
        engine2.setIntensity(40)
        engine2.setMasterEnabled(true)
        assertTrue(engine2.awaitIdleForTest())

        val tracker2 = SessionBrainStateTracker()
        HorusSessionAttachCoordinator.openSessionAsync(
            tracker = tracker2,
            boostEngine = engine2,
            packageName = "com.example.video",
            sessionId = 99,
            onStateUpdated = {},
        )
        assertTrue(engine2.awaitIdleForTest())
        assertEquals(SessionEffectResult.UNSUPPORTED, tracker2.snapshot().single().result)
        engine2.shutdown()
    }

    @Test
    fun threeTierLifecycle_ownPackageSkipped_standbyToAppliedOnBoostToggle_sliderNoRecreate_controlLossAndClose() {
        var creations = 0
        var lastGainMb = 0
        var enabledFlag = false
        var releaseCount = 0
        var capturedOnControlLost: ((com.horus.audiocompanion.audio.boost.AudioSessionId) -> Unit)? = null

        val factory = HorusAudioEffectFactory { _, onControlLost ->
            creations++
            capturedOnControlLost = onControlLost
            Result.success(
                object : HorusEffectHandle {
                    override val backendType: AudioEffectBackend = AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER
                    override fun setTargetGainMillibels(mb: Int): AudioEffectStatus {
                        lastGainMb = mb
                        return AudioEffectStatus.UPDATED
                    }
                    override fun setEnabled(enabled: Boolean): AudioEffectStatus {
                        enabledFlag = enabled
                        return if (enabled) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
                    }
                    override fun hasControl(): Boolean = true
                    override fun release(): AudioEffectStatus {
                        releaseCount++
                        enabledFlag = false
                        return AudioEffectStatus.RELEASED
                    }
                },
            )
        }

        val engine = HorusVolumeBoostEngine(
            effectFactory = factory,
            ownPackageName = "com.horus.audiocompanion",
            enableGlobalMixByDefault = false,
        )
        val tracker = SessionBrainStateTracker()

        // Tier 1 guard: HORUS own package must NEVER get a Tier 2 native effect (prevents double DSP)
        HorusSessionAttachCoordinator.openSessionAsync(
            tracker = tracker,
            boostEngine = engine,
            packageName = "com.horus.audiocompanion",
            sessionId = 55,
            ownPackageName = "com.horus.audiocompanion",
            onStateUpdated = {},
        )
        assertTrue(engine.awaitIdleForTest())
        assertEquals(0, creations)
        assertTrue(tracker.snapshot().isEmpty())

        // Tier 2: Spotify announces session while master boost is OFF -> PENDING -> STANDBY (never FAILED/APPLIED)
        val openStates = CopyOnWriteArrayList<SessionEffectResult>()
        HorusSessionAttachCoordinator.openSessionAsync(
            tracker = tracker,
            boostEngine = engine,
            packageName = "com.spotify.music",
            sessionId = 202,
            onStateUpdated = { list -> list.firstOrNull()?.let { openStates.add(it.result) } },
        )
        assertTrue(engine.awaitIdleForTest())
        assertEquals(listOf(SessionEffectResult.PENDING, SessionEffectResult.STANDBY), openStates.toList())
        assertEquals(1, creations)
        assertEquals(0, lastGainMb)

        // User enables MaxBoost at 50% -> Tier 2 session transitions STANDBY -> APPLIED without recreating handle
        HorusSessionAttachCoordinator.syncBoostParameters(engine, enabled = true, percent = 50)
        assertTrue(engine.awaitIdleForTest())
        val syncedActive = tracker.syncFromEngineSessions(engine.state.value.activeSessions)
        assertEquals(1, creations)
        assertTrue(enabledFlag)
        assertEquals(1200, lastGainMb)
        assertEquals(SessionEffectResult.APPLIED, syncedActive.single().result)
        assertTrue(syncedActive.single().reason.contains("+12.0 dB"))

        // User drags slider to 100% -> gain updates to +24.0 dB without recreating handle
        HorusSessionAttachCoordinator.syncBoostParameters(engine, enabled = true, percent = 100)
        assertTrue(engine.awaitIdleForTest())
        val syncedMax = tracker.syncFromEngineSessions(engine.state.value.activeSessions)
        assertEquals(1, creations)
        assertEquals(2400, lastGainMb)
        assertEquals(SessionEffectResult.APPLIED, syncedMax.single().result)
        assertTrue(syncedMax.single().reason.contains("+24.0 dB"))

        // Control loss callback from OEM HAL -> session honestly transitions to REFUSED
        capturedOnControlLost?.invoke(com.horus.audiocompanion.audio.boost.AudioSessionId(202))
        assertTrue(engine.awaitIdleForTest())
        val syncedLost = tracker.syncFromEngineSessions(engine.state.value.activeSessions)
        assertEquals(SessionEffectResult.REFUSED, syncedLost.single().result)

        // User turns boost OFF -> STANDBY (+0.0 dB)
        HorusSessionAttachCoordinator.syncBoostParameters(engine, enabled = false, percent = 100)
        assertTrue(engine.awaitIdleForTest())
        val syncedOff = tracker.syncFromEngineSessions(engine.state.value.activeSessions)
        assertEquals(SessionEffectResult.STANDBY, syncedOff.single().result)
        assertEquals(0, lastGainMb)

        // ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> releases handle and marks CLOSED
        var closedSnapshot: List<ExternalAppSessionStatus> = emptyList()
        HorusSessionAttachCoordinator.closeSession(
            tracker = tracker,
            boostEngine = engine,
            packageName = "com.spotify.music",
            sessionId = 202,
            onStateUpdated = { closedSnapshot = it },
        )
        assertTrue(engine.awaitIdleForTest())
        assertEquals(1, releaseCount)
        assertEquals(SessionEffectResult.CLOSED, closedSnapshot.single().result)
        engine.shutdown()
    }
}
