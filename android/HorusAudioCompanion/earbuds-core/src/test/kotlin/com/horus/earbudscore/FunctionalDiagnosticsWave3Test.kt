package com.horus.earbudscore

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.pow

/**
 * R11 Wave 3 (WP06) Layer A Unit Tests — Safe Level 0 & Level 1 Functional Diagnostics.
 */
class FunctionalDiagnosticsWave3Test {

    @Test
    fun safeTestToneSynthesizer_enforcesAmplitudeCeiling_clickFreeFade_channelIsolation_andCancel() {
        // Default amplitude is -18 dBFS
        val defaultCfg = SafeTestToneConfig()
        assertEquals(-18.0, defaultCfg.effectiveAmplitudeDbfs, 0.001)

        // Attempting full-scale (0 dBFS) or +6 dBFS MUST clamp strictly to <= -12 dBFS
        val loudCfg = SafeTestToneConfig(
            channel = AudioTestChannel.LEFT_ONLY,
            frequencyHz = 440.0,
            requestedAmplitudeDbfs = 6.0,
            durationMs = 20_000, // exceeds 5s cap -> clamped to 5000 ms
            sampleRateHz = 48_000,
            fadeMs = 20,
        )
        assertEquals(SafeTestToneConfig.MAX_SAFE_AMPLITUDE_DBFS, loudCfg.effectiveAmplitudeDbfs, 0.001)
        assertEquals(SafeTestToneConfig.MAX_DURATION_MS, loudCfg.effectiveDurationMs)

        // Short render test for LEFT_ONLY channel isolation + Hann fade envelope + ceiling
        val shortLeft = SafeTestToneConfig(
            channel = AudioTestChannel.LEFT_ONLY,
            frequencyHz = 440.0,
            requestedAmplitudeDbfs = 0.0, // clamped to -12 dBFS
            durationMs = 100,
            sampleRateHz = 48_000,
            fadeMs = 10,
        )
        val synth = SafeAudioTestToneSynthesizer(shortLeft)
        val buffer = FloatArray(shortLeft.totalFrames * 2)
        val rendered = synth.renderInterleavedStereoInto(buffer, shortLeft.totalFrames)
        assertEquals(shortLeft.totalFrames, rendered)
        assertTrue(synth.isFinished())

        val maxAllowedPeak = 10.0.pow(SafeTestToneConfig.MAX_SAFE_AMPLITUDE_DBFS / 20.0).toFloat() + 1e-4f
        var maxLeft = 0.0f
        var maxRight = 0.0f
        for (f in 0 until rendered) {
            val l = abs(buffer[f * 2])
            val r = abs(buffer[f * 2 + 1])
            if (l > maxLeft) maxLeft = l
            if (r > maxRight) maxRight = r
        }
        assertTrue("Left channel must have audible low-level signal", maxLeft > 0.05f)
        assertTrue("Left channel must never exceed -12 dBFS ceiling ($maxLeft > $maxAllowedPeak)", maxLeft <= maxAllowedPeak)
        assertEquals("Opposite channel (Right) must be strictly silent", 0.0f, maxRight, 0.0f)
        // Fade-in starts at 0 and fade-out ends at 0 (click-free)
        assertEquals(0.0f, buffer[0], 1e-5f)
        assertEquals(0.0f, buffer[(rendered - 1) * 2], 1e-5f)

        // RIGHT_ONLY isolation
        val rightSynth = SafeAudioTestToneSynthesizer(shortLeft.copy(channel = AudioTestChannel.RIGHT_ONLY))
        val rightBuf = FloatArray(512 * 2)
        val rightRendered = rightSynth.renderInterleavedStereoInto(rightBuf, 512)
        assertEquals(512, rightRendered)
        for (f in 0 until rightRendered) {
            assertEquals("Opposite channel (Left) must be silent", 0.0f, rightBuf[f * 2], 0.0f)
        }

        // Instant cancel zeroes output and stops rendering
        rightSynth.cancel()
        assertTrue(rightSynth.isCancelled())
        assertEquals(0, rightSynth.renderInterleavedStereoInto(rightBuf, 512))
        assertTrue(rightBuf.all { it == 0.0f })
    }

    @Test
    fun microphoneContract_andLevel01Bridge_preservePrivacyAndNeverClaimPhysicalHardwareFault() {
        // Microphone metering forbids automatic recording or upload
        val badRec = runCatching {
            MicrophoneMeteringContract(permissionGranted = true, activeInputAvailable = true, audioRecordedToDisk = true)
        }.exceptionOrNull()
        assertTrue(badRec is IllegalArgumentException)

        val badUpload = runCatching {
            MicrophoneMeteringContract(permissionGranted = true, activeInputAvailable = true, audioUploaded = true)
        }.exceptionOrNull()
        assertTrue(badUpload is IllegalArgumentException)

        // Level 0 + Level 1 bridge -> DiagnosticHypothesisEngine never emits PHYSICALLY_VERIFIED_HARDWARE_FAULT
        val caseEngine = ChargingCaseIntelligenceEngine()
        val caseSnap = caseEngine.evaluate(
            ChargingCaseObservationInput(
                leftPresence = EarbudSeatingPresence.IN_CASE,
                leftCharging = EarbudChargingState.NOT_CHARGING,
                observedAtEpochMs = 100_000L,
            ),
            nowEpochMs = 101_000L,
        )
        val level0 = Level0DiagnosticSnapshot(
            capturedAtEpochMs = 101_000L,
            connectivityState = DeviceConnectionState.DISCONNECTED,
            earbudDetected = false,
            speakerRouteAvailable = false,
            microphoneAvailable = false,
            activeCodecName = null,
            caseSnapshot = caseSnap,
        )
        val level1 = listOf(
            FunctionalTestRecord(
                kind = FunctionalTestKind.LR_AUDIO_BALANCE,
                outcome = FunctionalTestOutcome.FAILED,
                summary = "User reported left channel quieter during -18 dBFS test tone",
                observedAtEpochMs = 101_500L,
            ),
            FunctionalTestRecord(
                kind = FunctionalTestKind.RECONNECT_STABILITY,
                outcome = FunctionalTestOutcome.INCONCLUSIVE,
                summary = "Observed 2 disconnects in 5 minutes",
                observedAtEpochMs = 102_000L,
                disconnectCount = 2,
                reconnectCount = 2,
            ),
        )
        val hypotheses = Level01DiagnosticBridge.evaluateHypotheses(level0, level1)
        assertTrue("Expected non-empty hypotheses for failed checks", hypotheses.size >= 4)
        hypotheses.forEach { h ->
            assertFalse(
                "Software/Level0-1 diagnostics must NEVER emit PHYSICALLY_VERIFIED_HARDWARE_FAULT",
                h.observationDomain == ObservationDomain.PHYSICALLY_VERIFIED_HARDWARE_FAULT,
            )
            assertTrue("Alternative explanations must be preserved", h.alternativeExplanations.isNotEmpty())
        }
    }
}
