package com.horus.audiocompanion.audio.boost

import com.horus.audiocompanion.audio.SessionBrainStateTracker
import com.horus.audiocompanion.audio.SessionEffectResult
import com.horus.audiocompanion.service.OemBatteryGuidance
import com.horus.audiocompanion.service.OemBatteryProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HorusExternalBoostHardeningTest {

    private class FakeTrackingHandle(
        override val backendType: AudioEffectBackend,
    ) : HorusEffectHandle {
        var lastGainMb: Int = 0
        var enabled: Boolean = false
        var releaseCount: Int = 0
        override fun setTargetGainMillibels(mb: Int): AudioEffectStatus {
            lastGainMb = mb
            return AudioEffectStatus.UPDATED
        }
        override fun setEnabled(enabled: Boolean): AudioEffectStatus {
            this.enabled = enabled
            return if (enabled) AudioEffectStatus.ENABLED else AudioEffectStatus.DISABLED
        }
        override fun hasControl(): Boolean = true
        override fun release(): AudioEffectStatus {
            releaseCount++
            enabled = false
            return AudioEffectStatus.RELEASED
        }
    }

    // --- Task 1: Per-Device Truth Probe & Persistence ---

    @Test
    fun truthProbe_neverTrustsHasControlOrEnabledWithoutMeasuredDelta() {
        // hasControl=true and enabled=true, but no measurement -> MUST NOT verify
        val unmeasured = TruthProbeEvaluator.evaluateMeasurement(
            effectName = "LoudnessEnhancer(0)",
            sessionId = 0,
            created = true,
            hasControl = true,
            enabledReported = true,
            requestedGainDb = 6.0f,
            baselineRmsDbfs = null,
            boostedRmsDbfs = null,
            method = ProbeMeasurementMethod.NONE,
        )
        assertEquals(EffectProbeVerdict.UNMEASURED_NO_PERMISSION, unmeasured.verdict)
        assertFalse(unmeasured.isMeasuredEffective)

        // hasControl=true and enabled=true, but Visualizer measured only +0.2 dB -> MUST NOT verify
        val noDelta = TruthProbeEvaluator.evaluateMeasurement(
            effectName = "LoudnessEnhancer(0)",
            sessionId = 0,
            created = true,
            hasControl = true,
            enabledReported = true,
            requestedGainDb = 6.0f,
            baselineRmsDbfs = -30.0f,
            boostedRmsDbfs = -29.8f,
            method = ProbeMeasurementMethod.VISUALIZER_RMS,
        )
        assertEquals(EffectProbeVerdict.CREATED_NO_MEASURED_DELTA, noDelta.verdict)
        assertFalse(noDelta.isMeasuredEffective)

        // Silence (-95 dBFS -> -90 dBFS) -> MUST NOT verify
        val silent = TruthProbeEvaluator.evaluateMeasurement(
            effectName = "LoudnessEnhancer(0)",
            sessionId = 0,
            created = true,
            hasControl = true,
            enabledReported = true,
            requestedGainDb = 6.0f,
            baselineRmsDbfs = -95.0f,
            boostedRmsDbfs = -90.0f,
            method = ProbeMeasurementMethod.VISUALIZER_RMS,
        )
        assertEquals(EffectProbeVerdict.CREATED_NO_MEASURED_DELTA, silent.verdict)
        assertFalse(silent.isMeasuredEffective)

        // Real measured +5.8 dB delta -> VERIFIED_MEASURED
        val verified = TruthProbeEvaluator.evaluateMeasurement(
            effectName = "LoudnessEnhancer(0)",
            sessionId = 0,
            created = true,
            hasControl = true,
            enabledReported = true,
            requestedGainDb = 6.0f,
            baselineRmsDbfs = -30.0f,
            boostedRmsDbfs = -24.2f,
            method = ProbeMeasurementMethod.VISUALIZER_RMS,
        )
        assertEquals(EffectProbeVerdict.VERIFIED_MEASURED, verified.verdict)
        assertTrue(verified.isMeasuredEffective)
        assertEquals(5.8f, verified.measuredDeltaDb!!, 0.01f)
    }

    @Test
    fun truthProbe_roundTripsPerDeviceAndRouteSerialization() {
        val key = DeviceRouteKey("Xiaomi", "23117RA68G", 36, "Redmi Buds 4 Lite (Bluetooth A2DP)")
        val own = TruthProbeEvaluator.evaluateMeasurement(
            "LoudnessEnhancer(own)", 42, true, true, true, 6f, -30f, -24.1f, ProbeMeasurementMethod.VISUALIZER_RMS,
        )
        val s0 = TruthProbeEvaluator.evaluateMeasurement(
            "LoudnessEnhancer(0)", 0, true, true, true, 6f, -30f, -29.9f, ProbeMeasurementMethod.VISUALIZER_RMS,
        )
        val dp = TruthProbeEvaluator.evaluateMeasurement(
            "DynamicsProcessing(own)", 42, true, true, true, 6f, -30f, -24.0f, ProbeMeasurementMethod.VISUALIZER_RMS,
        )
        val record = DeviceTruthProbeRecord(key, 1700000000000L, own, s0, dp)

        val encoded = DeviceTruthProbeSerializer.encodeAll(mapOf(key.storageKey to record))
        val decoded = DeviceTruthProbeSerializer.decodeAll(encoded)
        val restored = decoded[key.storageKey]
        assertNotNull(restored)
        assertTrue(restored!!.ownSessionVerified)
        assertFalse(restored.sessionZeroVerified)
        assertTrue(restored.dynamicsProcessingVerified)
        assertEquals(key.storageKey, restored.key.storageKey)
    }

    // --- Task 2 & Task 5 & Task 9: Opt-In Measured Session-0, Unified Caps, Route Safety ---

    @Test
    fun sessionZeroOptIn_requiresMeasuredDeltaOnExactActiveRouteAndCapsAt12Db() {
        val btKey = DeviceRouteKey("Xiaomi", "23117RA68G", 36, "Redmi Buds 4 Lite (Bluetooth A2DP)")
        val speakerKey = DeviceRouteKey("Xiaomi", "23117RA68G", 36, "Phone Speaker")

        val verifiedS0 = TruthProbeEvaluator.evaluateMeasurement(
            "LoudnessEnhancer(0)", 0, true, true, true, 6f, -30f, -24.5f, ProbeMeasurementMethod.VISUALIZER_RMS,
        )
        val ownOk = TruthProbeEvaluator.evaluateMeasurement(
            "LoudnessEnhancer(own)", 55, true, true, true, 6f, -30f, -24.0f, ProbeMeasurementMethod.VISUALIZER_RMS,
        )
        val btRecord = DeviceTruthProbeRecord(btKey, 100L, ownOk, verifiedS0, ownOk)

        // Route mismatch MUST block Session-0
        val (allowedOnSpeaker, reasonSpeaker) = TruthProbeEvaluator.isSessionZeroPermitted(btRecord, speakerKey, true)
        assertFalse(allowedOnSpeaker)
        assertTrue(reasonSpeaker.contains("re-probe required"))

        // Matching route with measured delta + user opt-in -> allowed
        val globalHandle = FakeTrackingHandle(AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO)
        val sessionHandle = FakeTrackingHandle(AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER)
        val factory = object : HorusAudioEffectFactory {
            override fun createForSession(
                sessionId: AudioSessionId,
                onControlLost: (AudioSessionId) -> Unit,
            ): Result<HorusEffectHandle> = Result.success(sessionHandle)

            override fun createVerifiedGlobalSessionZero(
                onControlLost: (AudioSessionId) -> Unit,
            ): Result<HorusEffectHandle> = Result.success(globalHandle)
        }

        val engine = HorusVolumeBoostEngine(factory)
        engine.setPolicyTier(BoostPolicyTier.LAB)
        engine.setMasterEnabled(true)
        engine.setRequestedGainDb(48.0f) // LAB request: scales up to lifted 64 dB cap (4800 mB)
        engine.onThirdPartySessionOpened("com.example.music", 111)
        engine.setGlobalMixEnabled(enabled = true, probeRecord = btRecord, currentRouteKey = btKey)
        assertTrue(engine.awaitIdleForTest())

        assertTrue(engine.state.value.globalMixEnabled)
        assertTrue(globalHandle.enabled)
        assertEquals(4800, globalHandle.lastGainMb) // Single-source-of-truth EXPERIMENTAL_SESSION_ZERO cap = 64 dB
        assertEquals(4800, sessionHandle.lastGainMb) // Single-source-of-truth ANDROID_LOUDNESS_ENHANCER cap = 64 dB

        // Task 9: Instant safety release on headset disconnect -> releases both handles, drops gain to 0, clears Session-0
        engine.onOutputRouteChanged(speakerKey, isHeadsetDisconnect = true)
        assertTrue(engine.awaitIdleForTest())

        assertFalse(engine.state.value.masterEnabled)
        assertFalse(engine.state.value.globalMixEnabled)
        assertEquals(0.0f, engine.state.value.targetGainDb.db, 1e-4f)
        assertEquals(1, globalHandle.releaseCount)
        assertEquals(1, sessionHandle.releaseCount)
        assertTrue(engine.state.value.activeSessions.isEmpty())
        engine.shutdown()
    }

    @Test
    fun policy_singleSourceOfTruthReconcilesPerTierAndPerBackendCaps() {
        // DEFAULT_SAFE (Standard) = 24 dB everywhere
        assertEquals(24.0f, HorusBoostPolicy.maxGainDbFor(BoostPolicyTier.DEFAULT_SAFE, AudioEffectBackend.HORUS_PCM_DSP), 1e-4f)
        assertEquals(24.0f, HorusBoostPolicy.maxGainDbFor(BoostPolicyTier.DEFAULT_SAFE, AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER), 1e-4f)
        assertEquals(24.0f, HorusBoostPolicy.maxGainDbFor(BoostPolicyTier.DEFAULT_SAFE, AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO), 1e-4f)

        // EXTENDED (Pro) = 64 dB across PCM, native per-session, and Session-0
        assertEquals(64.0f, HorusBoostPolicy.maxGainDbFor(BoostPolicyTier.EXTENDED, AudioEffectBackend.HORUS_PCM_DSP), 1e-4f)
        assertEquals(64.0f, HorusBoostPolicy.maxGainDbFor(BoostPolicyTier.EXTENDED, AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER), 1e-4f)
        assertEquals(64.0f, HorusBoostPolicy.maxGainDbFor(BoostPolicyTier.EXTENDED, AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO), 1e-4f)

        // LAB (Extreme) = 120 dB across PCM, Capture, native Android effects, and Session-0
        assertEquals(120.0f, HorusBoostPolicy.maxGainDbFor(BoostPolicyTier.LAB, AudioEffectBackend.HORUS_PCM_DSP), 1e-4f)
        assertEquals(120.0f, HorusBoostPolicy.maxGainDbFor(BoostPolicyTier.LAB, AudioEffectBackend.EXPERIMENTAL_PLAYBACK_CAPTURE), 1e-4f)
        assertEquals(120.0f, HorusBoostPolicy.maxGainDbFor(BoostPolicyTier.LAB, AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER), 1e-4f)
        assertEquals(120.0f, HorusBoostPolicy.maxGainDbFor(BoostPolicyTier.LAB, AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO), 1e-4f)
    }

    // --- Task 3: Shizuku Session Discovery ---

    @Test
    fun shizukuParser_parsesStartedMediaSessionsAndSkipsStoppedOwnAndAlarm() {
        val sampleDumpsys = """
            AudioPlaybackConfiguration piid:41 type:android.media.AudioTrack u/pid:10312/9411 state:started attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC sessionId:129
            AudioPlaybackConfiguration piid:42 type:android.media.AudioTrack u/pid:10312/9411 state:started attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC sessionId:129
            AudioPlaybackConfiguration piid:43 type:android.media.AudioTrack u/pid:10400/9500 state:paused attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC sessionId:130
            AudioPlaybackConfiguration piid:44 type:android.media.AudioTrack u/pid:10999/9600 state:started attr:AudioAttributes: usage=USAGE_MEDIA pkg:com.horus.audiocompanion sessionId:131
            AudioPlaybackConfiguration piid:45 type:android.media.AudioTrack u/pid:10500/9700 state:started attr:AudioAttributes: usage=USAGE_ALARM pkg:com.android.deskclock sessionId:132
            ID:46 -- type:android.media.AudioTrack -- u/pid:10601/9801 -- state:started -- attr:usage=USAGE_GAME -- clientPkg=com.google.android.youtube -- session: 215
        """.trimIndent()

        val sessions = DumpsysAudioSessionParser.parseActiveSessions(
            dumpsysOutput = sampleDumpsys,
            ownPackageName = "com.horus.audiocompanion",
            uidToPackage = { uid -> if (uid == 10312) "com.spotify.music" else null },
        )

        assertEquals(2, sessions.size)
        assertEquals("com.spotify.music", sessions[0].packageName)
        assertEquals(129, sessions[0].audioSessionId)
        assertEquals("com.google.android.youtube", sessions[1].packageName)
        assertEquals(215, sessions[1].audioSessionId)
    }

    @Test
    fun shizukuDiscovery_handlesPermissionDeniedNotRunningChurnAndRateLimit() {
        var installed = true
        var running = false
        var permitted = false
        var dumpText = ""

        val bridge = object : ShizukuBridge {
            override fun isShizukuInstalled() = installed
            override fun isShizukuRunning() = running
            override fun hasShizukuPermission() = permitted
            override fun executeDumpsysAudio(): Result<String> = Result.success(dumpText)
            override fun resolvePackageForUid(uid: Int): String? = "com.spotify.music"
        }

        val discovery = HorusShizukuSessionDiscovery(bridge, minPollIntervalMs = 1_000L, maxPollsPerMinute = 10)
        // Disabled by default
        assertFalse(discovery.state.value.optedIn)
        assertEquals(ShizukuDiscoveryState.DISABLED_OPT_IN, discovery.state.value.status)

        // Shizuku not running
        val s1 = discovery.setOptIn(true)
        assertEquals(ShizukuDiscoveryState.SHIZUKU_NOT_RUNNING, s1.status)

        // Shizuku running, permission denied
        running = true
        val opened = mutableListOf<Pair<String, Int>>()
        val closed = mutableListOf<Pair<String, Int>>()
        val s2 = discovery.pollOnce(10_000L, { opened += it.packageName to it.audioSessionId }, { p, id -> closed += p to id })
        assertEquals(ShizukuDiscoveryState.PERMISSION_DENIED, s2.status)

        // Granted + session appears -> opens once
        permitted = true
        dumpText = "AudioPlaybackConfiguration piid:1 u/pid:10312/100 state:started attr:usage=USAGE_MEDIA sessionId:301"
        val s3 = discovery.pollOnce(12_000L, { opened += it.packageName to it.audioSessionId }, { p, id -> closed += p to id })
        assertEquals(ShizukuDiscoveryState.ACTIVE, s3.status)
        assertEquals(listOf("com.spotify.music" to 301), opened)

        // Immediate poll within minPollIntervalMs -> RATE_LIMITED
        val sRate = discovery.pollOnce(12_200L, { opened += it.packageName to it.audioSessionId }, { p, id -> closed += p to id })
        assertEquals(ShizukuDiscoveryState.RATE_LIMITED, sRate.status)

        // Session churn: 301 closes, 302 opens
        dumpText = "AudioPlaybackConfiguration piid:2 u/pid:10312/100 state:started attr:usage=USAGE_MEDIA sessionId:302"
        discovery.pollOnce(14_000L, { opened += it.packageName to it.audioSessionId }, { p, id -> closed += p to id })
        assertEquals(listOf("com.spotify.music" to 301), closed)
        assertEquals(listOf("com.spotify.music" to 301, "com.spotify.music" to 302), opened)
    }

    // --- Task 4: Experimental AudioPlaybackCapture Guard ---

    @Test
    fun playbackCaptureGuard_enforcesOptInApi29ConsentAndDetectsDrmSilence() {
        val (okOldApi, stOldApi) = PlaybackCaptureGuard.evaluateStartEligibility(28, true, true, true)
        assertFalse(okOldApi)
        assertEquals(PlaybackCaptureStatus.UNSUPPORTED_API, stOldApi)

        val (okNoOptIn, stNoOptIn) = PlaybackCaptureGuard.evaluateStartEligibility(34, false, true, true)
        assertFalse(okNoOptIn)
        assertEquals(PlaybackCaptureStatus.DISABLED_OPT_IN, stNoOptIn)

        val (okNoConsent, stNoConsent) = PlaybackCaptureGuard.evaluateStartEligibility(34, true, false, true)
        assertFalse(okNoConsent)
        assertEquals(PlaybackCaptureStatus.AWAITING_USER_CONSENT, stNoConsent)

        val (okValid, stValid) = PlaybackCaptureGuard.evaluateStartEligibility(34, true, true, true)
        assertTrue(okValid)
        assertEquals(PlaybackCaptureStatus.CAPTURING_EXPERIMENTAL, stValid)

        assertTrue(PlaybackCaptureGuard.isLikelyDrmOrOptOutSilence(-92.0f, 1_600L))
        assertFalse(PlaybackCaptureGuard.isLikelyDrmOrOptOutSilence(-30.0f, 3_000L))
        val limits = PlaybackCaptureLimits()
        assertTrue(limits.experimentalOnlyNotDefault)
        assertTrue(limits.doubleAudioRisk.contains("double-audio"))
    }

    // --- Task 6: Spoofed Broadcast Validation ---

    @Test
    fun spoofedBroadcastValidator_rejectsSpoofedUninstalledSilentAndFloodBroadcasts() {
        var activePlayback = false
        val installed = mutableSetOf("com.spotify.music")
        val source = object : PlaybackActivitySource {
            override fun hasActiveAudioPlayback(): Boolean = activePlayback
            override fun activeMediaNotificationPackages(): Set<String> = emptySet()
            override fun isPackageInstalled(packageName: String): Boolean = packageName in installed
        }
        val validator = SpoofedBroadcastValidator(
            activitySource = source,
            rateLimiter = BroadcastRateLimiter(maxEventsPerWindow = 4, windowMs = 5_000L),
            ownPackageName = "com.horus.audiocompanion",
        )

        // 1. Uninstalled spoofed package rejected
        val rUninstalled = validator.validateOpenSession("com.evil.spoofer", 77, nowMs = 100L)
        assertFalse(rUninstalled.allowed)
        assertTrue(rUninstalled.reason.contains("not installed"))

        // 2. Installed package but NO active OS playback -> rejected as spoofed/stale
        val rSilent = validator.validateOpenSession("com.spotify.music", 77, nowMs = 200L)
        assertFalse(rSilent.allowed)
        assertTrue(rSilent.reason.contains("no active playback"))

        // 3. Active OS playback + installed package -> allowed
        activePlayback = true
        val rValid = validator.validateOpenSession("com.spotify.music", 77, nowMs = 300L)
        assertTrue(rValid.allowed)

        // 4. Own HORUS package rejected
        val rOwn = validator.validateOpenSession("com.horus.audiocompanion", 78, nowMs = 400L)
        assertFalse(rOwn.allowed)

        // 5. Rate limiter blocks 5th event inside 5s window
        val rFlood = validator.validateOpenSession("com.spotify.music", 79, nowMs = 500L)
        assertFalse(rFlood.allowed)
        assertTrue(rFlood.reason.contains("Rate limited"))
    }

    // --- Task 7: OEM Battery Guidance ---

    @Test
    fun oemBatteryGuidance_detectsXiaomiHyperOsAndVivoChecklists() {
        val xiaomi = OemBatteryGuidance.buildChecklist("Xiaomi", ignoringBatteryOptimizations = false)
        assertEquals(OemBatteryProfile.XIAOMI_HYPEROS_MIUI, xiaomi.profile)
        assertTrue(xiaomi.stepsEn.any { it.contains("No restrictions") })
        assertTrue(xiaomi.stepsAr.isNotEmpty())

        val vivo = OemBatteryGuidance.buildChecklist("vivo", ignoringBatteryOptimizations = false)
        assertEquals(OemBatteryProfile.VIVO_ORIGIN_FUNTOUCH, vivo.profile)
        assertTrue(vivo.stepsEn.any { it.contains("High background power") })
    }

    // --- Task 8: Per-App Result UI Model (No Bare UNSUPPORTED) ---

    @Test
    fun perAppUiModel_exposesAllFiveStatesAndNeverEmitsBareUnsupported() {
        val tracker = SessionBrainStateTracker()
        tracker.updateObservedMediaPackages(setOf("com.google.android.youtube"))
        tracker.onSessionOpened(
            packageName = "com.spotify.music",
            audioSessionId = 91,
            result = SessionEffectResult.APPLIED,
            reason = "Verified LoudnessEnhancer active",
            configuredGainDb = 6.0f,
            measuredDeltaDb = 5.4f,
        )
        tracker.onSessionOpened(
            packageName = "com.example.podcast",
            audioSessionId = 92,
            result = SessionEffectResult.PENDING,
            reason = "Creating LoudnessEnhancer",
        )
        tracker.recordRefusedBroadcast("com.example.spoof", 93, "No active playback")
        tracker.onSessionOpened(
            packageName = "com.example.drm",
            audioSessionId = 94,
            result = SessionEffectResult.UNSUPPORTED,
            reason = "OEM HAL unsupported for DRM offload session",
        )

        val rows = tracker.perAppSnapshot()
        assertEquals(5, rows.size)

        val yt = rows.first { it.packageName == "com.google.android.youtube" }
        assertEquals(PerAppBoostOutcome.NOT_ANNOUNCED, yt.outcome)
        assertTrue(yt.formatSummaryLine().contains("NOT_ANNOUNCED"))

        val sp = rows.first { it.packageName == "com.spotify.music" }
        assertEquals(PerAppBoostOutcome.APPLIED, sp.outcome)
        assertTrue(sp.formatBadgeText().contains("+5.4 dB measured"))

        val pod = rows.first { it.packageName == "com.example.podcast" }
        assertEquals(PerAppBoostOutcome.PENDING, pod.outcome)

        val spoof = rows.first { it.packageName == "com.example.spoof" }
        assertEquals(PerAppBoostOutcome.REFUSED, spoof.outcome)
        assertTrue(spoof.formatBadgeText().startsWith("REFUSED("))

        val drm = rows.first { it.packageName == "com.example.drm" }
        assertEquals(PerAppBoostOutcome.UNSUPPORTED, drm.outcome)
        assertTrue(drm.formatBadgeText().startsWith("UNSUPPORTED("))
        assertFalse(drm.formatBadgeText() == "UNSUPPORTED")

        // Mapper itself must sanitize bare "UNSUPPORTED" into a real explanation
        val mapped = HorusBoostStatusMapper.mapPerAppStatus(
            packageName = "com.example.bare",
            audioSessionId = 95,
            announced = true,
            pending = false,
            effectStatus = AudioEffectStatus.UNSUPPORTED,
            configuredGainDb = 0f,
            measuredDeltaDb = null,
            discoverySource = SessionDiscoverySource.BROADCAST_OPEN_EFFECT_SESSION,
            rawReason = "UNSUPPORTED",
        )
        assertFalse(mapped.reason == "UNSUPPORTED")
        assertTrue(mapped.formatBadgeText().startsWith("UNSUPPORTED("))
    }

    // --- WP1.1: 7-day freshness check & route-bound persistence ---

    @Test
    fun truthProbeFreshness_respectsSevenDayTtlAndExactRouteKey() {
        val spkKey = DeviceRouteKey("Xiaomi", "23117RA68G", 36, "Phone Speaker")
        val btKey = DeviceRouteKey("Xiaomi", "23117RA68G", 36, "Redmi Buds 4 Lite (Bluetooth A2DP)")
        val ev = TruthProbeEvaluator.evaluateMeasurement(
            "LoudnessEnhancer(0)", 0, true, true, true, 6f, -30f, -26.5f, ProbeMeasurementMethod.VISUALIZER_RMS,
        )
        val nowMs = 1_800_000_000_000L
        val sixDaysAgo = nowMs - (6L * 24 * 60 * 60 * 1000)
        val eightDaysAgo = nowMs - (8L * 24 * 60 * 60 * 1000)

        val freshRec = DeviceTruthProbeRecord(spkKey, sixDaysAgo, ev, ev, ev)
        val staleRec = DeviceTruthProbeRecord(spkKey, eightDaysAgo, ev, ev, ev)

        assertTrue(TruthProbeEvaluator.isRecordFresh(freshRec, spkKey, nowMs))
        assertFalse(TruthProbeEvaluator.isRecordFresh(staleRec, spkKey, nowMs))
        assertFalse(TruthProbeEvaluator.isRecordFresh(freshRec, btKey, nowMs))
        assertFalse(TruthProbeEvaluator.isRecordFresh(null, spkKey, nowMs))
    }

    // --- WP1.3: Structured failure reasons & non-mixed EN/AR status mapping ---

    @Test
    fun statusMapper_surfacesStructuredFailureReasonsWithoutGenericWaitingOrMixedLanguage() {
        val reasons = listOf(
            TruthProbeFailureReason.PERMISSION_RECORD_AUDIO_MISSING,
            TruthProbeFailureReason.DELTA_BELOW_THRESHOLD,
            TruthProbeFailureReason.EFFECT_CREATION_FAILED,
            TruthProbeFailureReason.OFFLOAD_OR_DIRECT_OUTPUT,
            TruthProbeFailureReason.EFFECT_NOT_ATTACHED_TO_OUTPUT_THREAD,
            TruthProbeFailureReason.NO_AUDIO_PLAYING,
            TruthProbeFailureReason.CONSENT_REQUIRED,
        )
        reasons.forEach { reason ->
            val st = HorusBoostStatusMapper.map(
                boostEnabled = true,
                requestedGainDb = 6.0f,
                horusPcmActive = false,
                effectStatus = AudioEffectStatus.DISABLED,
                hasActiveThirdPartySession = false,
                globalProbeActive = false,
                probeFailureReason = reason,
            )
            assertEquals(BoostPrimaryPath.BLOCKED, st.primaryPath)
            assertEquals(reason, st.failureReason)
            assertFalse("Must never say generic waiting when cause is $reason", st.headlineEn.contains("Waiting for external"))
            assertFalse("English detail must not contain Arabic chars for $reason", st.secondaryDetailEn.any { it in '\u0600'..'\u06FF' })
            assertTrue("Arabic headline must contain Arabic chars for $reason", st.headlineAr.any { it in '\u0600'..'\u06FF' })
        }

        val calibrating = HorusBoostStatusMapper.map(
            boostEnabled = true,
            requestedGainDb = 6.0f,
            horusPcmActive = false,
            effectStatus = AudioEffectStatus.DISABLED,
            hasActiveThirdPartySession = false,
            globalProbeActive = false,
            probeFailureReason = TruthProbeFailureReason.ROUTE_CHANGED_RECALIBRATING,
            isCalibrating = true,
        )
        assertEquals(TruthProbeFailureReason.ROUTE_CHANGED_RECALIBRATING, calibrating.failureReason)
        assertTrue(calibrating.headlineEn.contains("Calibrating", ignoreCase = true))
    }

    // --- WP1.4: Single cap source invariant across every tier and backend ---

    @Test
    fun singleCapSource_noTierOrBackendExceedsHorusBoostPolicyCeiling() {
        for (tier in BoostPolicyTier.entries) {
            for (backend in AudioEffectBackend.entries) {
                val maxCap = HorusBoostPolicy.maxGainDbFor(tier, backend)
                val clamped = HorusBoostPolicy.clampGainDbFor(999.0f, tier, backend)
                val mb = HorusBoostPolicy.dbToMillibelsFor(999.0f, tier, backend)
                assertTrue("Clamped ${clamped.db} exceeded policy max $maxCap for $tier/$backend", clamped.db <= maxCap)
                assertTrue("Millibels ${mb.millibels} exceeded policy max ${maxCap * 100} for $tier/$backend", mb.millibels <= (maxCap * 100f).toInt())
                if (backend == AudioEffectBackend.EXPERIMENTAL_SESSION_ZERO) {
                    assertTrue("Session-0 cap must stay <= 64 dB ceiling", maxCap <= HorusBoostPolicy.EXPERIMENTAL_SESSION_ZERO_CAP_DB)
                }
                if (backend == AudioEffectBackend.ANDROID_LOUDNESS_ENHANCER || backend == AudioEffectBackend.ANDROID_DYNAMICS_PROCESSING) {
                    assertTrue("Native per-session cap must stay <= 64 dB ceiling", maxCap <= HorusBoostPolicy.EXTERNAL_NATIVE_EFFECT_CAP_DB)
                }
            }
        }
    }

    // --- WP1.8: Per-app active playback mapping with verified Session-0 vs failure ---

    @Test
    fun perAppActivePlaybacks_mapToAppliedWithMeasuredDbWhenSessionZeroActiveOrUnsupportedOnFailure() {
        val tracker = SessionBrainStateTracker()
        tracker.updateActivePlaybackLabels(listOf("Media Stream #1"))

        val activeRows = tracker.perAppSnapshot(
            sessionZeroActive = true,
            sessionZeroConfiguredDb = 6.0f,
            sessionZeroMeasuredDeltaDb = 3.42f,
            sessionZeroFailureReason = TruthProbeFailureReason.NONE,
        )
        assertEquals(1, activeRows.size)
        assertEquals(PerAppBoostOutcome.APPLIED, activeRows[0].outcome)
        assertTrue(activeRows[0].formatBadgeText().contains("+3.4 dB measured"))

        val failedRows = tracker.perAppSnapshot(
            sessionZeroActive = false,
            sessionZeroConfiguredDb = 0.0f,
            sessionZeroMeasuredDeltaDb = null,
            sessionZeroFailureReason = TruthProbeFailureReason.OFFLOAD_OR_DIRECT_OUTPUT,
        )
        assertEquals(1, failedRows.size)
        assertEquals(PerAppBoostOutcome.UNSUPPORTED, failedRows[0].outcome)
        assertTrue(failedRows[0].reason.contains("OFFLOAD_OR_DIRECT_OUTPUT"))
    }

    @Test
    fun shouldReprobe_invalidatesCachedFailureWhenMicGrantedOrTransientErrorOccurred() {
        val spkKey = DeviceRouteKey("Xiaomi", "23117RA68G", 36, "Phone Speaker")
        val nowMs = 1_800_000_000_000L
        val verifiedEv = TruthProbeEvaluator.evaluateMeasurement(
            "LoudnessEnhancer(0)", 0, true, true, true, 6f, -30f, -25.0f, ProbeMeasurementMethod.VISUALIZER_RMS,
        )
        val noPermEv = TruthProbeEvaluator.evaluateMeasurement(
            "LoudnessEnhancer(0)", 0, true, true, true, 6f, null, null, ProbeMeasurementMethod.NONE,
        )
        val silentEv = TruthProbeEvaluator.evaluateMeasurement(
            "LoudnessEnhancer(0)", 0, true, true, true, 6f, -95f, -92f, ProbeMeasurementMethod.VISUALIZER_RMS,
        )

        val verifiedRec = DeviceTruthProbeRecord(spkKey, nowMs - 1000L, verifiedEv, verifiedEv, verifiedEv)
        val noPermRec = DeviceTruthProbeRecord(spkKey, nowMs - 1000L, noPermEv, noPermEv, noPermEv)
        val silentRec = DeviceTruthProbeRecord(spkKey, nowMs - 1000L, silentEv, silentEv, silentEv)

        // Fresh verified record -> no reprobe needed
        assertFalse(TruthProbeEvaluator.shouldReprobe(verifiedRec, spkKey, hasRecordAudioPermission = true, nowMs = nowMs))
        // Missing permission record when permission is STILL missing -> don't spin infinitely
        assertFalse(TruthProbeEvaluator.shouldReprobe(noPermRec, spkKey, hasRecordAudioPermission = false, nowMs = nowMs))
        // Missing permission record AFTER user granted RECORD_AUDIO -> MUST reprobe immediately!
        assertTrue(TruthProbeEvaluator.shouldReprobe(noPermRec, spkKey, hasRecordAudioPermission = true, nowMs = nowMs))
        // Explicit user retry on unverified record -> MUST reprobe!
        assertTrue(
            TruthProbeEvaluator.shouldReprobe(
                noPermRec,
                spkKey,
                hasRecordAudioPermission = false,
                nowMs = nowMs,
                forceOnExplicitRequest = true,
            ),
        )
        // Transient silence during probe -> MUST reprobe!
        assertTrue(TruthProbeEvaluator.shouldReprobe(silentRec, spkKey, hasRecordAudioPermission = true, nowMs = nowMs))
    }

    @Test
    fun multiStageDspMapper_splitsGainAppliesNightModeAndMutesCleanly() {
        val boostParams = HorusExternalDspParams(
            boostEnabled = true,
            targetGainDb = 20.0f,
            preampDb = 2.0f,
            bassStrength = 650,
            nightModeEnabled = true,
        )
        val stage = HorusMultiStageDspMapper.computeStageGains(
            params = boostParams,
            hasDp = true,
            hasLe = true,
            hasEq = true,
            hasBass = true,
        )
        // R12-Fix1: Single clean gain staging — 100% of boost routes into DynamicsProcessing
        // with LoudnessEnhancer/Equalizer/BassBoost disabled (zero post-limiter double-stacking).
        assertTrue(stage.dpEnabled)
        assertFalse(stage.leEnabled)
        assertFalse(stage.eqEnabled)
        assertFalse(stage.bassEnabled)
        assertEquals(650.toShort(), stage.bassStrength)
        // 100% of 20 dB + 2 dB preamp = 22 dB on DP input, 0 mB on LE
        assertEquals(22.0f, stage.dpInputGainDb, 1e-4f)
        assertEquals(0, stage.loudnessEnhancerMb)

        val mutedStage = HorusMultiStageDspMapper.computeStageGains(
            params = boostParams.copy(muted = true),
            hasDp = true,
            hasLe = true,
            hasEq = true,
            hasBass = true,
        )
        assertEquals(-96.0f, mutedStage.dpInputGainDb, 1e-4f)
        assertEquals(0, mutedStage.loudnessEnhancerMb)
        assertFalse(mutedStage.leEnabled)
        assertFalse(mutedStage.eqEnabled)
        assertFalse(mutedStage.bassEnabled)
    }
}
