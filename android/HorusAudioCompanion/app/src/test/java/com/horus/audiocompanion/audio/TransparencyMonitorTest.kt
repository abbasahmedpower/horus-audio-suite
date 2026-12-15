package com.horus.audiocompanion.audio

import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.horus.audiocompanion.service.ActiveMicOwner
import com.horus.audiocompanion.service.ExclusiveMicOwnerController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.pow

class TransparencyMonitorTest {
    private class FakeTransparencyEnvironment(
        var micPermissionGranted: Boolean = true,
        var headsetLabel: String? = "Redmi Buds 4 Lite",
        var initFailureMessage: String? = null,
        var audioSourceLabel: String = "MIC",
    ) : TransparencyEnvironment {
        var routeCallbackRegistered = false
        var audioFocusAcquired = false
        var focusListener: AudioManager.OnAudioFocusChangeListener? = null
        var pipelineReleasedCount = 0
        var pipelineStoppedCount = 0
        var failFirstReadImmediately = false

        override fun hasMicPermission(): Boolean = micPermissionGranted
        override fun connectedHeadsetLabel(): String? = headsetLabel
        override fun getAudioMode(): Int = AudioManager.MODE_NORMAL
        override fun registerRouteRemovedCallback(onHeadsetRemoved: () -> Unit) {
            routeCallbackRegistered = true
        }

        override fun unregisterRouteRemovedCallback() {
            routeCallbackRegistered = false
        }

        override fun acquireAudioFocus(listener: AudioManager.OnAudioFocusChangeListener) {
            audioFocusAcquired = true
            focusListener = listener
        }

        override fun releaseAudioFocus() {
            audioFocusAcquired = false
            focusListener = null
        }

        override fun createPipeline(sampleRate: Int, noiseSuppressorEnabled: Boolean, aecEnabled: Boolean): TransparencyPipeline {
            initFailureMessage?.let { throw IllegalStateException(it) }
            return object : TransparencyPipeline {
                override val audioSourceUsed: String = audioSourceLabel
                private val stopped = AtomicBoolean(false)

                override fun startOnAudioThread() = Unit

                override fun readBlocking(dst: FloatArray, count: Int): Int {
                    if (stopped.get() || failFirstReadImmediately) return 0
                    Thread.sleep(5)
                    for (i in 0 until count) dst[i] = 0.01f
                    return count
                }

                override fun writeBlocking(src: FloatArray, offset: Int, count: Int): Int = count

                override fun stopStreams() {
                    stopped.set(true)
                    pipelineStoppedCount++
                }

                override fun release() {
                    stopped.set(true)
                    pipelineReleasedCount++
                }
            }
        }
    }

    @Test
    fun spscRingBuffer_concurrentTwoThreadStressPreservesSequenceAndOrder() {
        val ring = SpscFloatRingBuffer(1024)
        val totalFrames = 250_000
        val chunkSize = 64
        val received = AtomicInteger(0)
        var mismatch = false

        val producer = thread(start = true) {
            val buf = FloatArray(chunkSize)
            var sent = 0
            while (sent < totalFrames) {
                val n = minOf(chunkSize, totalFrames - sent)
                for (i in 0 until n) buf[i] = (sent + i).toFloat()
                val w = ring.write(buf, n)
                sent += w
                if (w == 0) Thread.yield()
            }
        }

        val consumer = thread(start = true) {
            val out = FloatArray(chunkSize)
            var expected = 0
            while (expected < totalFrames) {
                val r = ring.read(out, chunkSize)
                for (i in 0 until r) {
                    if (out[i] != expected.toFloat()) {
                        mismatch = true
                        break
                    }
                    expected++
                }
                if (r == 0) Thread.yield()
            }
            received.set(expected)
        }

        producer.join(5000)
        consumer.join(5000)
        assertEquals(totalFrames, received.get())
        assertTrue("Expected zero SPSC data corruption", !mismatch)
    }

    @Test
    fun highPassFilter_attenuatesDcOffset() {
        val hpf = OnePoleHighPassFilter(cutoffHz = 120.0, sampleRate = 48000)
        val dc = FloatArray(2048) { 0.8f }
        hpf.processInPlace(dc, dc.size)
        assertTrue("Expected DC tail near 0, got ${dc.last()}", kotlin.math.abs(dc.last()) < 0.05f)
    }

    @Test
    fun latencyStats_computesMedianP95P99AndClassifiesHonestly() {
        val samples = DoubleArray(20) { (it + 1).toDouble() }
        val (med, p95, p99) = TransparencyLatencyStats.summarizeArray(samples, samples.size)
        assertTrue(med in 9.0..11.0)
        assertTrue(p95 >= med)
        assertTrue(p99 >= p95)
        assertEquals(
            TransparencyLatencyClass.SOFTWARE_PIPELINE_CYCLE_ESTIMATE,
            TransparencyLatencyStats.classifySoftwareCycle(15.0),
        )
        assertEquals(
            TransparencyLatencyClass.HIGH_SOFTWARE_CYCLE,
            TransparencyLatencyStats.classifySoftwareCycle(85.0),
        )
        assertEquals(
            TransparencyLatencyClass.UNVERIFIED,
            TransparencyLatencyStats.classifySoftwareCycle(0.0),
        )
    }

    @Test
    fun antiHowlLimiter_ducksSustainedFeedbackAndRespectsMinusOneDbtpCeiling() {
        val limiter = TransparencyAntiHowlLimiter()
        var lastBlock = FloatArray(256)
        repeat(15) {
            val freshHowl = FloatArray(256) { 0.9f }
            limiter.processBlockInPlace(freshHowl, freshHowl.size)
            lastBlock = freshHowl
        }
        assertTrue("Expected anti-howl ducking below 0.7, got ${limiter.currentDuckGain()}", limiter.currentDuckGain() < 0.7f)
        for (sample in lastBlock) {
            assertTrue("Sample $sample exceeded -1.0 dBTP ceiling (0.89125)", kotlin.math.abs(sample) <= 0.891251f)
        }
    }

    @Test
    fun preampGainClamping_defaultsTo8Db_clamps0To20Db_andRespectsMinusOneDbtpCeiling() {
        val env = FakeTransparencyEnvironment()
        val engine = TransparencyMonitorEngine(env)
        assertEquals(8.0f, engine.state.value.gainDb, 0.001f)

        engine.setGainDb(-10.0f)
        assertEquals(0.0f, engine.state.value.gainDb, 0.001f)

        engine.setGainDb(35.0f)
        assertEquals(20.0f, engine.state.value.gainDb, 0.001f)

        engine.setGainDb(Float.NaN)
        assertEquals(20.0f, engine.state.value.gainDb, 0.001f)

        // +20 dB gain on loud 0.5 input must still be limited below -1.0 dBTP (0.89125)
        val limiter = TransparencyAntiHowlLimiter()
        val gainLinear = 10.0.pow(engine.state.value.gainDb / 20.0).toFloat()
        val block = FloatArray(256) { 0.5f * gainLinear }
        limiter.processBlockInPlace(block, block.size)
        for (sample in block) {
            assertTrue("Sample $sample exceeded -1.0 dBTP ceiling", kotlin.math.abs(sample) <= 0.891251f)
        }
    }

    @Test
    fun refusalReasons_surfacesMicPermissionDenied_speakerOnlyGuard_andInitFailure() {
        // 1) Missing mic permission
        val noMicEnv = FakeTransparencyEnvironment(micPermissionGranted = false, headsetLabel = "Redmi Buds 4 Lite")
        val noMicEngine = TransparencyMonitorEngine(noMicEnv)
        noMicEngine.start(userConsented = true)
        assertFalse(noMicEngine.state.value.isEnabled)
        assertEquals(TransparencyMonitorEngine.REFUSAL_MIC_PERMISSION_DENIED, noMicEngine.state.value.refusalReason)
        assertEquals(TransparencyMonitorEngine.REFUSAL_MIC_PERMISSION_DENIED, noMicEngine.state.value.statusMessage)

        // 2) Speaker-only guard (no connected headset)
        val speakerOnlyEnv = FakeTransparencyEnvironment(micPermissionGranted = true, headsetLabel = null)
        val speakerEngine = TransparencyMonitorEngine(speakerOnlyEnv)
        speakerEngine.start(userConsented = true)
        assertFalse(speakerEngine.state.value.isEnabled)
        assertEquals(TransparencyLatencyClass.ROUTE_UNSUPPORTED, speakerEngine.state.value.latencyClass)
        assertEquals(TransparencyMonitorEngine.REFUSAL_NO_HEADSET_CONNECTED, speakerEngine.state.value.refusalReason)

        // 3) AudioRecord init failure
        val failInitEnv = FakeTransparencyEnvironment(
            micPermissionGranted = true,
            headsetLabel = "Redmi Buds 4 Lite",
            initFailureMessage = TransparencyMonitorEngine.REFUSAL_AUDIORECORD_INIT_FAILED,
        )
        val failInitEngine = TransparencyMonitorEngine(failInitEnv)
        failInitEngine.start(userConsented = true)
        assertFalse(failInitEngine.state.value.isEnabled)
        assertTrue(failInitEngine.state.value.refusalReason?.contains(TransparencyMonitorEngine.REFUSAL_AUDIORECORD_INIT_FAILED) == true)

        // 4) Explicit FGS / service refusal path (never silent)
        val fgsEnv = FakeTransparencyEnvironment(micPermissionGranted = true, headsetLabel = "Redmi Buds 4 Lite")
        val fgsEngine = TransparencyMonitorEngine(fgsEnv)
        fgsEngine.reportStartRefused("Microphone foreground-service type unavailable — keep HORUS visible and retry")
        assertFalse(fgsEngine.state.value.isEnabled)
        assertTrue(fgsEngine.state.value.refusalReason?.contains("foreground-service") == true)

        // 5) Success when headset connected and permission granted; clean stop releases pipeline
        val okEnv = FakeTransparencyEnvironment(micPermissionGranted = true, headsetLabel = "Redmi Buds 4 Lite")
        val okEngine = TransparencyMonitorEngine(okEnv)
        okEngine.start(userConsented = true)
        assertTrue(okEngine.state.value.isEnabled)
        assertNull(okEngine.state.value.refusalReason)
        assertEquals("MIC", okEngine.state.value.audioSourceUsed)
        okEngine.stop("Stopped in test")
        assertFalse(okEngine.state.value.isEnabled)
        assertTrue(okEnv.pipelineReleasedCount >= 1)
    }

    @Test
    fun exclusiveMicOwner_andCoordinator_mutualExclusionWithVirtualNoiseShield() {
        var shieldRunning = false
        var transpRunning = false
        val events = mutableListOf<String>()
        val coordinator = ActiveMicCoordinator(
            onStopTransparency = {
                transpRunning = false
                events.add("stop_t")
            },
            onStartTransparency = {
                assertFalse("Shield AudioRecord must be released before Transparency start", shieldRunning)
                transpRunning = true
                events.add("start_t")
            },
            onStopVirtualShield = {
                shieldRunning = false
                events.add("stop_s")
            },
            onStartVirtualShield = {
                assertFalse("Transparency AudioRecord must be released before Virtual Shield start", transpRunning)
                shieldRunning = true
                events.add("start_s")
            },
            isTransparencyRunning = { transpRunning },
            isVirtualShieldRunning = { shieldRunning },
        )

        assertEquals(ActiveMicMode.VIRTUAL_NOISE_SHIELD, coordinator.switchTo(ActiveMicMode.VIRTUAL_NOISE_SHIELD))
        assertEquals(ActiveMicMode.TRANSPARENCY, coordinator.switchTo(ActiveMicMode.TRANSPARENCY))
        assertTrue(transpRunning)
        assertFalse(shieldRunning)
        assertEquals(ActiveMicMode.OFF, coordinator.switchTo(ActiveMicMode.OFF))
        assertTrue(events.contains("stop_s") && events.contains("start_t"))
    }

    @Test
    fun exclusiveMicOwnerController_neverAllowsSimultaneousOwners_andStopsPreviousBeforeStartingNext() {
        val events = mutableListOf<String>()
        var virtualShieldActive = false
        var transparencyActive = false

        val controller = ExclusiveMicOwnerController(
            stopTransparency = {
                transparencyActive = false
                events.add("stop_transparency")
            },
            startTransparency = {
                assertFalse("Virtual Noise Shield MUST be stopped before starting Transparency", virtualShieldActive)
                transparencyActive = true
                events.add("start_transparency")
                true
            },
            stopVirtualNoiseShield = {
                virtualShieldActive = false
                events.add("stop_virtual_shield")
            },
            startVirtualNoiseShield = {
                assertFalse("Transparency MUST be stopped before starting Virtual Noise Shield", transparencyActive)
                virtualShieldActive = true
                events.add("start_virtual_shield")
                true
            },
        )

        assertEquals(ActiveMicOwner.VIRTUAL_NOISE_SHIELD, controller.switchOwner(ActiveMicOwner.VIRTUAL_NOISE_SHIELD))
        assertTrue(virtualShieldActive)
        assertFalse(transparencyActive)

        assertEquals(ActiveMicOwner.TRANSPARENCY, controller.switchOwner(ActiveMicOwner.TRANSPARENCY))
        assertTrue(transparencyActive)
        assertFalse(virtualShieldActive)

        assertEquals(ActiveMicOwner.VIRTUAL_NOISE_SHIELD, controller.switchOwner(ActiveMicOwner.VIRTUAL_NOISE_SHIELD))
        assertTrue(virtualShieldActive)
        assertFalse(transparencyActive)

        assertEquals(ActiveMicOwner.NONE, controller.switchOwner(ActiveMicOwner.NONE))
        assertFalse(virtualShieldActive)
        assertFalse(transparencyActive)

        assertEquals(
            listOf(
                "stop_transparency",
                "start_virtual_shield",
                "stop_virtual_shield",
                "start_transparency",
                "stop_transparency",
                "start_virtual_shield",
                "stop_transparency",
                "stop_virtual_shield",
            ),
            events,
        )
    }

    @Test
    fun activeMicCoordinator_retriesAfterStartFailure_insteadOfGettingStuck() {
        var allowStart = false
        var transpRunning = false
        val coordinator = ActiveMicCoordinator(
            onStopTransparency = { transpRunning = false },
            onStartTransparency = { if (allowStart) transpRunning = true },
            onStopVirtualShield = {},
            onStartVirtualShield = {},
            isTransparencyRunning = { transpRunning },
            isVirtualShieldRunning = { false },
        )

        assertEquals(ActiveMicMode.OFF, coordinator.switchTo(ActiveMicMode.TRANSPARENCY))
        assertFalse(transpRunning)

        allowStart = true
        assertEquals(ActiveMicMode.TRANSPARENCY, coordinator.switchTo(ActiveMicMode.TRANSPARENCY))
        assertTrue(transpRunning)

        // Concurrent switch stress safety
        val latch = CountDownLatch(2)
        thread {
            repeat(50) { coordinator.switchTo(ActiveMicMode.TRANSPARENCY) }
            latch.countDown()
        }
        thread {
            repeat(50) { coordinator.switchTo(ActiveMicMode.OFF) }
            latch.countDown()
        }
        assertTrue(latch.await(3, TimeUnit.SECONDS))
    }

    @Test
    fun lowLatencyTrackSelection_disablesLowLatencyOnBluetoothRoutes_andEnablesOnWiredUsb() {
        assertFalse(TransparencyMonitorEngine.shouldUseLowLatencyTrack(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertFalse(TransparencyMonitorEngine.shouldUseLowLatencyTrack(AudioDeviceInfo.TYPE_BLE_HEADSET))
        assertFalse(TransparencyMonitorEngine.shouldUseLowLatencyTrack(null))
        assertTrue(TransparencyMonitorEngine.shouldUseLowLatencyTrack(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertTrue(TransparencyMonitorEngine.shouldUseLowLatencyTrack(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertTrue(TransparencyMonitorEngine.shouldUseLowLatencyTrack(AudioDeviceInfo.TYPE_USB_HEADSET))
    }

    @Test
    fun transientAudioFocusLoss_suspendsAndAutoRecoversOnFocusGain() {
        val env = FakeTransparencyEnvironment(micPermissionGranted = true, headsetLabel = "Redmi Buds 4 Lite")
        val engine = TransparencyMonitorEngine(env)
        engine.start(userConsented = true)
        assertTrue(engine.state.value.isEnabled)
        val listener = env.focusListener
        assertTrue("Expected AudioFocus listener to be registered", listener != null)

        listener?.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(engine.state.value.isEnabled)
        assertTrue(engine.state.value.isSuspendedForInterruption)

        listener?.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        val deadline = System.currentTimeMillis() + 2_000L
        while (!engine.state.value.isEnabled && System.currentTimeMillis() < deadline) {
            Thread.sleep(25L)
        }
        assertTrue("Expected Transparency to auto-recover after AUDIOFOCUS_GAIN", engine.state.value.isEnabled)
        assertFalse(engine.state.value.isSuspendedForInterruption)
        engine.stop("Test cleanup")
    }

    @Test
    fun immediateReadFailure_neverLeavesStateFalselyEnabled() {
        val env = FakeTransparencyEnvironment(micPermissionGranted = true, headsetLabel = "Redmi Buds 4 Lite").apply {
            failFirstReadImmediately = true
        }
        val engine = TransparencyMonitorEngine(env)
        engine.start(userConsented = true)
        Thread.sleep(50L)
        assertFalse("Worker exited immediately; isEnabled must never remain true", engine.state.value.isEnabled)
        engine.stop("Test cleanup")
    }

    @Test
    fun switchToAsync_executesSerializedTransitionsOffCallerThread() {
        val callerThreadId = Thread.currentThread().id
        var executedThreadId = -1L
        var transpRunning = false
        var shieldRunning = false
        val coordinator = ActiveMicCoordinator(
            onStopTransparency = { transpRunning = false },
            onStartTransparency = {
                executedThreadId = Thread.currentThread().id
                assertFalse(shieldRunning)
                transpRunning = true
            },
            onStopVirtualShield = { shieldRunning = false },
            onStartVirtualShield = {
                assertFalse(transpRunning)
                shieldRunning = true
            },
            isTransparencyRunning = { transpRunning },
            isVirtualShieldRunning = { shieldRunning },
        )
        val done = CountDownLatch(1)
        var finalMode: ActiveMicMode? = null
        coordinator.switchToAsync(ActiveMicMode.VIRTUAL_NOISE_SHIELD)
        coordinator.switchToAsync(ActiveMicMode.TRANSPARENCY) { mode ->
            finalMode = mode
            done.countDown()
        }
        assertTrue("Expected switchToAsync to complete within 2s", done.await(2, TimeUnit.SECONDS))
        assertEquals(ActiveMicMode.TRANSPARENCY, finalMode)
        assertTrue("Expected arbiter transition to run off caller thread", executedThreadId != -1L && executedThreadId != callerThreadId)
        assertTrue(transpRunning)
        assertFalse(shieldRunning)
    }

    @Test
    fun transparencyEngine_nsAecRequestedVsActive_truthfulWhenUnavailable() {
        // Fake environment where effects are NOT available
        val env = FakeTransparencyEnvironment()
        val engine = TransparencyMonitorEngine(env)
        
        // Request NS and AEC
        engine.setNoiseSuppressorEnabled(true)
        engine.setAcousticEchoCancelerEnabled(true)
        
        // Start transparency
        engine.start(userConsented = true)
        
        // Wait for startup
        Thread.sleep(200L)
        
        // Requested should be true, but Active should be false (unavailable in test env)
        assertTrue("NS requested should be true", engine.state.value.noiseSuppressorRequested)
        assertFalse("NS active should be false when unavailable", engine.state.value.noiseSuppressorActive)
        assertTrue("AEC requested should be true", engine.state.value.aecRequested)
        assertFalse("AEC active should be false when unavailable", engine.state.value.aecActive)
        
        // Toggle off while running
        engine.setNoiseSuppressorEnabled(false)
        engine.setAcousticEchoCancelerEnabled(false)
        Thread.sleep(50L)
        assertFalse("NS requested should be false", engine.state.value.noiseSuppressorRequested)
        assertFalse("AEC requested should be false", engine.state.value.aecRequested)
        
        engine.stop("Test cleanup")
    }

    @Test
    fun transparencyEngine_independentNsAecControls_noBlindForcing() {
        val env = FakeTransparencyEnvironment()
        val engine = TransparencyMonitorEngine(env)
        engine.start(userConsented = true)
        Thread.sleep(200L)
        
        // Only NS on
        engine.setNoiseSuppressorEnabled(true)
        engine.setAcousticEchoCancelerEnabled(false)
        Thread.sleep(50L)
        assertTrue(engine.state.value.noiseSuppressorRequested)
        assertFalse(engine.state.value.aecRequested)
        
        // Only AEC on
        engine.setNoiseSuppressorEnabled(false)
        engine.setAcousticEchoCancelerEnabled(true)
        Thread.sleep(50L)
        assertFalse(engine.state.value.noiseSuppressorRequested)
        assertTrue(engine.state.value.aecRequested)
        
        // Both on
        engine.setNoiseSuppressorEnabled(true)
        engine.setAcousticEchoCancelerEnabled(true)
        Thread.sleep(50L)
        assertTrue(engine.state.value.noiseSuppressorRequested)
        assertTrue(engine.state.value.aecRequested)
        
        // Both off
        engine.setNoiseSuppressorEnabled(false)
        engine.setAcousticEchoCancelerEnabled(false)
        Thread.sleep(50L)
        assertFalse(engine.state.value.noiseSuppressorRequested)
        assertFalse(engine.state.value.aecRequested)
        
        engine.stop("Test cleanup")
    }

    @Test
    fun transparencyEngine_minusOneDbtpCeiling_enforcedAtAllGains() {
        val limiter = TransparencyAntiHowlLimiter()
        val ceiling = 0.89125f // -1.0 dBTP linear
        
        // Test at various gain levels
        for (gainDb in listOf(0.0f, 6.0f, 12.0f, 20.0f)) {
            val gainLinear = 10.0.pow(gainDb / 20.0).toFloat()
            val block = FloatArray(256) { 0.8f * gainLinear } // loud input
            limiter.processBlockInPlace(block, block.size)
            for (sample in block) {
                assertTrue("Sample $sample at ${gainDb}dB exceeded -1.0 dBTP ceiling", kotlin.math.abs(sample) <= ceiling + 0.0001f)
            }
        }
    }

    @Test
    fun transparencyEngine_cleanTeardown_releasesEffectsAndWorker() {
        val env = FakeTransparencyEnvironment()
        val engine = TransparencyMonitorEngine(env)
        engine.start(userConsented = true)
        Thread.sleep(200L)
        assertTrue(engine.state.value.isEnabled)
        
        // Request effects
        engine.setNoiseSuppressorEnabled(true)
        engine.setAcousticEchoCancelerEnabled(true)
        Thread.sleep(50L)
        
        // Stop
        engine.stop("Test cleanup")
        Thread.sleep(100L)
        
        assertFalse(engine.state.value.isEnabled)
        // Requested flags persist across stop (user preferences)
        assertTrue(engine.state.value.noiseSuppressorRequested)
        assertTrue(engine.state.value.aecRequested)
        // Active flags must be false after teardown
        assertFalse(engine.state.value.noiseSuppressorActive)
        assertFalse(engine.state.value.aecActive)
        assertTrue(env.pipelineReleasedCount >= 1)
        assertTrue(env.pipelineStoppedCount >= 1)
    }

    @Test
    fun transparencyEngine_autoRecoveryPreservesNsAecRequests() {
        val env = FakeTransparencyEnvironment()
        val engine = TransparencyMonitorEngine(env)
        engine.start(userConsented = true)
        Thread.sleep(200L)
        
        engine.setNoiseSuppressorEnabled(true)
        engine.setAcousticEchoCancelerEnabled(true)
        Thread.sleep(50L)
        
        val nsRequestedBefore = engine.state.value.noiseSuppressorRequested
        val aecRequestedBefore = engine.state.value.aecRequested
        
        // Simulate focus loss and recovery
        val listener = env.focusListener
        listener?.onAudioFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        Thread.sleep(200L)
        assertTrue(engine.state.value.isSuspendedForInterruption)
        
        listener?.onAudioFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        Thread.sleep(1000L) // wait for auto-recovery
        
        // Requested flags should persist through recovery
        assertEquals(nsRequestedBefore, engine.state.value.noiseSuppressorRequested)
        assertEquals(aecRequestedBefore, engine.state.value.aecRequested)
        
        engine.stop("Test cleanup")
    }
}
