package com.horus.audiocompanion.audio.boost

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WP-02.01D — Focused deterministic JVM tests for Enhanced External Session Tracking.
 * All dump strings below are explicitly SYNTHETIC test fixtures and do NOT represent
 * captured Vivo or OnePlus device output.
 */
class HorusEnhancedSessionTrackerTest {

    private class FakeDumpRunner(
        var dumpGranted: Boolean = true,
        var notifGranted: Boolean = false,
        var dumpResult: Result<String> = Result.success(""),
        var uidMap: Map<Int, String> = emptyMap(),
    ) : DumpsysAudioRunner {
        override fun hasDumpPermission(): Boolean = dumpGranted
        override fun hasNotificationListenerAccess(): Boolean = notifGranted
        override fun isBatteryOptimizationIgnored(): Boolean? = true
        override fun resolvePackageForUid(uid: Int): String? = uidMap[uid]
        override fun executeDumpsysAudio(): Result<String> = dumpResult
    }

    @Test
    fun dumpsysParser_parsesSyntheticMediaSessions_excludesCallsAlarmsOwnPkg_andRejectsUnknownFormat() {
        val syntheticDump = """
            AudioPlaybackMonitor:
              AudioPlaybackConfiguration piid:11 type:android.media.AudioTrack u/pid:10201/3400 state:started attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC sessionId:8101
              AudioPlaybackConfiguration piid:12 type:android.media.AudioTrack u/pid:10202/3401 state:started attr:AudioAttributes: usage=USAGE_VOICE_COMMUNICATION content=CONTENT_TYPE_SPEECH sessionId:8102
              AudioPlaybackConfiguration piid:13 type:android.media.AudioTrack u/pid:10203/3402 state:started attr:AudioAttributes: usage=USAGE_ALARM content=CONTENT_TYPE_SONIFICATION sessionId:8103
              AudioPlaybackConfiguration piid:14 type:android.media.AudioTrack u/pid:10204/3403 state:started pkg=com.horus.audiocompanion usage=USAGE_MEDIA sessionId:8104
              AudioPlaybackConfiguration piid:15 type:android.media.AudioTrack u/pid:10205/3404 state:paused usage=USAGE_MEDIA sessionId:8105
        """.trimIndent()

        val parsed = HorusBoundedDumpsysParser.parse(
            rawDump = syntheticDump,
            ownPackageName = "com.horus.audiocompanion",
            uidToPackage = { uid -> if (uid == 10201) "com.google.android.youtube" else null },
            currentOutputRoute = "Phone Speaker",
            nowMs = 10_000L,
        )
        assertEquals(DumpParseStatus.OK, parsed.status)
        assertEquals(1, parsed.sessions.size)
        assertEquals(8101, parsed.sessions.first().sessionId)
        assertEquals("com.google.android.youtube", parsed.sessions.first().packageName)
        assertEquals(SessionIdentityConfidence.VERIFIED_UID_AND_PACKAGE, parsed.sessions.first().identityConfidence)

        val unknown = HorusBoundedDumpsysParser.parse("SYNTHETIC_RANDOM_GARBAGE_WITHOUT_AUDIO_HEADERS")
        assertEquals(DumpParseStatus.UNSUPPORTED_DUMP_FORMAT, unknown.status)
        assertTrue(unknown.sessions.isEmpty())
    }

    @Test
    fun dumpsysParser_detectsSelinuxAndPermissionDenialWithoutCrashing() {
        val deniedDump = "Permission Denial: can't dump audio from from pid=1234, uid=10100 due to missing android.permission.DUMP permission"
        val res = HorusBoundedDumpsysParser.parse(deniedDump)
        assertEquals(DumpParseStatus.SELINUX_OR_DUMP_DENIED, res.status)
        assertTrue(res.sessions.isEmpty())
    }

    @Test
    fun dumpsysParser_distinguishesCorrelatedMediaSessionAndUnverifiedIdentity() {
        val syntheticNoUidPkg = """
            Players:
              AudioPlaybackConfiguration piid:21 state:started usage=USAGE_MEDIA sessionId:9201
        """.trimIndent()

        val correlated = HorusBoundedDumpsysParser.parse(
            rawDump = syntheticNoUidPkg,
            correlatedMediaPackages = setOf("com.zhiliaoapp.musically"),
        )
        assertEquals(DumpParseStatus.OK, correlated.status)
        assertEquals("com.zhiliaoapp.musically", correlated.sessions.first().packageName)
        assertEquals(SessionIdentityConfidence.CORRELATED_MEDIA_SESSION, correlated.sessions.first().identityConfidence)

        val unverified = HorusBoundedDumpsysParser.parse(
            rawDump = syntheticNoUidPkg,
            correlatedMediaPackages = emptySet(),
        )
        assertEquals(DumpParseStatus.OK, unverified.status)
        assertEquals(SessionIdentityConfidence.SESSION_IDENTITY_UNVERIFIED, unverified.sessions.first().identityConfidence)
    }

    @Test
    fun tracker_defaultsOff_feedsUnifiedProductionPath_andCleansUpDisappearedSessions() {
        val runner = FakeDumpRunner(
            dumpGranted = true,
            uidMap = mapOf(10301 to "com.google.android.youtube"),
            dumpResult = Result.success(
                """
                AudioPlaybackMonitor:
                  AudioPlaybackConfiguration piid:31 u/pid:10301/5000 state:started usage=USAGE_MEDIA sessionId:7301
                """.trimIndent(),
            ),
        )
        val tracker = HorusEnhancedSessionTracker(runner, minReconcileIntervalMs = 0L)
        assertFalse(tracker.isEnabled())

        val events = mutableListOf<NormalizedExternalSessionEvent>()
        // Disabled by default -> reconcile emits nothing
        tracker.reconcileOnce(onNormalizedEvent = events::add)
        assertTrue(events.isEmpty())

        // Opt-in enabled -> emits OPEN into unified production event stream
        tracker.setEnabled(true, onNormalizedEvent = events::add)
        val st1 = tracker.reconcileOnce(nowMs = 1000L, onNormalizedEvent = events::add)
        assertEquals(1, st1.discoveredSessions.size)
        assertEquals(1, events.size)
        assertEquals(ExternalSessionEventKind.OPEN, events.first().kind)
        assertEquals(7301, events.first().sessionId)

        // Session disappears from subsequent dump -> emits CLOSE cleanup
        runner.dumpResult = Result.success("AudioPlaybackMonitor:\n")
        val st2 = tracker.reconcileOnce(nowMs = 2000L, onNormalizedEvent = events::add)
        assertTrue(st2.discoveredSessions.isEmpty())
        assertEquals(2, events.size)
        assertEquals(ExternalSessionEventKind.CLOSE, events.last().kind)
        assertEquals(7301, events.last().sessionId)
    }

    @Test
    fun tracker_handlesDumpPermissionRevocationSafely() {
        val runner = FakeDumpRunner(
            dumpGranted = true,
            uidMap = mapOf(10401 to "com.spotify.music"),
            dumpResult = Result.success("AudioPlaybackMonitor:\n  piid:41 u/pid:10401/6000 state:started usage=USAGE_MEDIA sessionId:7401"),
        )
        val tracker = HorusEnhancedSessionTracker(runner, minReconcileIntervalMs = 0L)
        val events = mutableListOf<NormalizedExternalSessionEvent>()
        tracker.setEnabled(true, onNormalizedEvent = events::add)
        tracker.reconcileOnce(nowMs = 1000L, onNormalizedEvent = events::add)
        assertEquals(1, events.size)

        // Permission revoked -> clears stale sessions and reports SELINUX_OR_DUMP_DENIED
        runner.dumpGranted = false
        val revokedState = tracker.reconcileOnce(nowMs = 2000L, onNormalizedEvent = events::add)
        assertEquals(DumpParseStatus.SELINUX_OR_DUMP_DENIED, revokedState.lastStatus)
        assertTrue(revokedState.discoveredSessions.isEmpty())
        assertEquals(ExternalSessionEventKind.CLOSE, events.last().kind)
    }
}
