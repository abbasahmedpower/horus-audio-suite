package com.horus.audiocompanion.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable

class HorusAudioManagerTest {

    private class FakeVolumePort(private val max: Int = 15) : SystemVolumePort {
        var lastSetIndex: Int = -1
        override fun getStreamMaxVolume(): Int = max
        override fun setStreamVolume(index: Int) {
            lastSetIndex = index
        }
    }

    private class FakeNativeDsp : NativeDspBridge {
        var lastGainDb: Float = 0f
        var lastCeilingDbtp: Float = -1.0f
        var closed: Boolean = false

        override fun configure(gainDb: Float, ceilingDbtp: Float, bypass: Boolean) {
            lastGainDb = gainDb
            lastCeilingDbtp = ceilingDbtp
        }

        override fun processInterleavedF32(
            pcm: FloatArray,
            frameCount: Int,
            outTelemetry: MutableDspTelemetrySink,
        ) {
            outTelemetry.requestedGainDb = lastGainDb
            outTelemetry.actualAppliedGainDb = (lastGainDb - 6.5f).coerceAtLeast(0f)
            outTelemetry.peakOutputDbfs = -1.0f
            outTelemetry.maxGainReductionDb = 6.5f
            outTelemetry.limitedSamples = frameCount.toLong()
            outTelemetry.hardClippedSamples = 0L
            outTelemetry.sanitizedNonFiniteSamples = 1L
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun processInAppPcmPublishesTelemetryLockFreeWithoutMutatingStateFlowOnAudioThread() {
        val dsp = FakeNativeDsp()
        val mgr = HorusAudioManager(
            systemVolumePort = FakeVolumePort(),
            nativeDsp = dsp,
        )

        mgr.setBoostDb(24.0f)
        assertEquals(24.0f, dsp.lastGainDb, 1e-4f)
        assertEquals(-1.0f, dsp.lastCeilingDbtp, 1e-4f)

        val pcm = FloatArray(128) { 0.5f }
        mgr.processInAppPcm(pcm, 64)

        // StateFlow has NOT been touched by the real-time audio thread yet.
        assertEquals(0L, mgr.state.value.latestDspTelemetry.limitedSamples)

        // Lock-free reader already observes updated counters.
        val lockFree = mgr.readLatestTelemetryLockFree()
        assertEquals(24.0f, lockFree.requestedGainDb, 1e-4f)
        assertEquals(17.5f, lockFree.actualAppliedGainDb, 1e-4f)
        assertEquals(6.5f, lockFree.maxGainReductionDb, 1e-4f)
        assertEquals(64L, lockFree.limitedSamples)
        assertEquals(0L, lockFree.hardClippedSamples)
        assertEquals(1L, lockFree.sanitizedNonFiniteSamples)

        // Explicit UI/control-thread refresh updates StateFlow.
        mgr.refreshTelemetrySnapshot()
        assertEquals(64L, mgr.state.value.latestDspTelemetry.limitedSamples)
        mgr.close()
        assertTrue(dsp.closed)
    }

    @Test
    fun externalAudioEffectRejectionDegradesHonestlyToPathC() {
        val failingFactory = object : AudioEffectPlatformFactory {
            override fun createExternalSessionEffects(
                audioSessionId: Int,
                initialGainMb: Int,
            ): ExternalEffectSessionHandle {
                throw UnsupportedOperationException("OEM blocks session 0")
            }

            override fun createUplinkNoiseSuppressor(captureAudioSessionId: Int): Closeable? = null
        }

        val mgr = HorusAudioManager(
            systemVolumePort = FakeVolumePort(),
            nativeDsp = FakeNativeDsp(),
            effectFactory = failingFactory,
        )

        val status = mgr.attachExternalAudioEffect(0)
        assertEquals(EffectAttachStatus.UNSUPPORTED_BY_OEM, status)
        assertEquals(AudioRoutingPath.PATH_C_SYSTEM_STREAM_ONLY, mgr.state.value.activePath)

        val enc = mgr.setUplinkEncSuppression(42, true)
        assertEquals(NoiseControlCapability.HARDWARE_ANC_UNAVAILABLE_BT_LATENCY, enc)
        mgr.close()
    }

    @Test
    fun overlayRequiresPermissionAndVolumeClampsSafely() {
        val vol = FakeVolumePort(max = 20)
        val overlay = object : OverlayQuickAccessPort {
            var granted = false
            var visible = false
            override fun hasOverlayPermission(): Boolean = granted
            override fun showOverlay(): Boolean {
                visible = true
                return true
            }
            override fun hideOverlay() {
                visible = false
            }
        }

        val mgr = HorusAudioManager(
            systemVolumePort = vol,
            nativeDsp = FakeNativeDsp(),
            overlayPort = overlay,
        )

        assertFalse(mgr.setOverlayQuickAccessEnabled(true))
        overlay.granted = true
        assertTrue(mgr.setOverlayQuickAccessEnabled(true))
        assertTrue(overlay.visible)

        mgr.setSystemMusicVolumeRatio(1.5f)
        assertEquals(20, vol.lastSetIndex)
        mgr.close()
        assertFalse(overlay.visible)
    }
}
