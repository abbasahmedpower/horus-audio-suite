package com.horus.audiocompanion.media.video

import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * R-02B live-video hotfix regression suite:
 * - Proves TextureView SurfaceTextureListener delegation preserves ExoPlayer's listener.
 * - Proves HorusPlayerReleaseGuard detaches view before releasing and executes at most once.
 * - Proves `c2.android.avc.decoder` / `c2.android.aac.decoder` are NEVER mislabeled as hardware.
 * - Proves stale-generation analytics callbacks are dropped cleanly.
 * - Proves bounded DecoderFallbackStateMachine cannot enter an infinite HW <-> SW loop.
 * - Proves HorusVideoScreen does not hijack TextureView listener, run the 2.5s auto-switcher,
 *   or hardcode the 56.dp HUD badge overlap.
 */
class HorusVideoHotfixRegressionTest {

    private fun appMainRoot(): File {
        val candidates = listOf(File("src/main"), File("app/src/main"))
        return candidates.first { it.exists() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> allocateStub(clazz: Class<T>): T {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        return unsafeClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, clazz) as T
    }

    @Test
    fun delegatingSurfaceTextureListener_preservesExistingExoPlayerListenerCallbacks() {
        val events = mutableListOf<String>()
        val existingListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                events += "delegate:available:${width}x$height"
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                events += "delegate:size:${width}x$height"
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                events += "delegate:destroyed"
                return false
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                events += "delegate:updated"
            }
        }
        val readyStates = mutableListOf<Boolean>()
        val wrapper = HorusDelegatingSurfaceTextureListener(
            delegate = existingListener,
            onReady = { readyStates += it },
            isReady = { true },
        )

        val fakeSurface = allocateStub(SurfaceTexture::class.java)

        wrapper.onSurfaceTextureAvailable(fakeSurface, 1920, 1080)
        wrapper.onSurfaceTextureSizeChanged(fakeSurface, 1280, 720)
        wrapper.onSurfaceTextureUpdated(fakeSurface)
        val destroyedResult = wrapper.onSurfaceTextureDestroyed(fakeSurface)

        assertEquals(
            listOf(
                "delegate:available:1920x1080",
                "delegate:size:1280x720",
                "delegate:updated",
                "delegate:destroyed",
            ),
            events,
        )
        assertEquals(listOf(true, true, false), readyStates)
        assertFalse("Delegate return value for onSurfaceTextureDestroyed must be respected", destroyedResult)
    }

    @Test
    fun softwareAndroidCodecs_areNeverClassifiedAsHardware_acrossApiLevels() {
        val avcApi35 = DecoderClassifier.classifyRuntimeCodec("c2.android.avc.decoder", "video/avc", apiLevel = 35)
        assertEquals(DecoderClassification.SOFTWARE_ONLY, avcApi35)
        assertTrue(DecoderClassifier.isSoftware(avcApi35))
        assertFalse(DecoderClassifier.isHardware(avcApi35))

        val aacApi35 = DecoderClassifier.classifyRuntimeCodec("c2.android.aac.decoder", "audio/mp4a-latm", apiLevel = 35)
        assertEquals(DecoderClassification.SOFTWARE_ONLY, aacApi35)
        assertTrue(DecoderClassifier.isSoftware(aacApi35))
        assertFalse(DecoderClassifier.isHardware(aacApi35))

        val avcApi28 = DecoderClassifier.classifyRuntimeCodec("c2.android.avc.decoder", "video/avc", apiLevel = 28)
        assertEquals(DecoderClassification.LIKELY_SOFTWARE, avcApi28)
        assertTrue(DecoderClassifier.isSoftware(avcApi28))
        assertFalse(DecoderClassifier.isHardware(avcApi28))

        val omxGoogle = DecoderClassifier.classifyRuntimeCodec("OMX.google.h264.decoder", "video/avc", apiLevel = 35)
        assertEquals(DecoderClassification.SOFTWARE_ONLY, omxGoogle)
        assertFalse(DecoderClassifier.isHardware(omxGoogle))
    }

    @OptIn(UnstableApi::class)
    @Test
    fun analyticsListener_dropsStaleGenerationCallbacks_andClassifiesSoftwareTruthfully() {
        var activeGen = 2
        val resolvedVideo = mutableListOf<Pair<String, DecoderClassification>>()
        val resolvedAudio = mutableListOf<Pair<String, DecoderClassification>>()

        val staleListener = createHorusDecoderAnalyticsListener(
            requestedMode = { VideoDecoderPreference.HW },
            generation = { activeGen },
            boundGeneration = 1,
            onHudDiagnostic = {},
            onVideoDecoderResolved = { n, c -> resolvedVideo += n to c },
            onAudioDecoderResolved = { n, c -> resolvedAudio += n to c },
            classifier = { name -> DecoderClassifier.classifyRuntimeCodec(name, apiLevel = 35) },
        )

        val currentListener = createHorusDecoderAnalyticsListener(
            requestedMode = { VideoDecoderPreference.SW },
            generation = { activeGen },
            boundGeneration = 2,
            onHudDiagnostic = {},
            onVideoDecoderResolved = { n, c -> resolvedVideo += n to c },
            onAudioDecoderResolved = { n, c -> resolvedAudio += n to c },
            classifier = { name -> DecoderClassifier.classifyRuntimeCodec(name, apiLevel = 35) },
        )

        val fakeEventTime = allocateStub(AnalyticsListener.EventTime::class.java)

        // Stale gen=1 must be ignored completely when activeGen=2
        staleListener.onVideoDecoderInitialized(fakeEventTime, "c2.mtk.avc.decoder", 10L, 5L)
        staleListener.onAudioDecoderInitialized(fakeEventTime, "c2.android.aac.decoder", 10L, 5L)
        assertTrue("Stale generation callbacks must not pollute resolvedConfig", resolvedVideo.isEmpty() && resolvedAudio.isEmpty())

        // Active gen=2 reports c2.android.avc.decoder truthfully as SOFTWARE_ONLY
        currentListener.onVideoDecoderInitialized(fakeEventTime, "c2.android.avc.decoder", 20L, 5L)
        assertEquals(1, resolvedVideo.size)
        assertEquals("c2.android.avc.decoder", resolvedVideo.first().first)
        assertEquals(DecoderClassification.SOFTWARE_ONLY, resolvedVideo.first().second)
    }

    @Test
    fun playerReleaseGuard_detachesBeforeReleaseAndExecutesOnlyOncePerPlayer() {
        val sequence = mutableListOf<String>()
        val fakePlayer = Proxy.newProxyInstance(
            androidx.media3.exoplayer.ExoPlayer::class.java.classLoader,
            arrayOf(androidx.media3.exoplayer.ExoPlayer::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "clearVideoSurface" -> { sequence += "clearVideoSurface"; null }
                "stop" -> { sequence += "stop"; null }
                "release" -> { sequence += "release"; null }
                "hashCode" -> 42
                "equals" -> false
                "toString" -> "FakeExoPlayer"
                else -> null
            }
        } as androidx.media3.exoplayer.ExoPlayer

        val guard = HorusPlayerReleaseGuard()
        val first = guard.releaseOnce(
            player = fakePlayer,
            detachView = { sequence += "detachView" },
            textureView = null,
        )
        val second = guard.releaseOnce(
            player = fakePlayer,
            detachView = { sequence += "detachView-duplicate" },
            textureView = null,
        )

        assertTrue(first)
        assertFalse("Second releaseOnce for same player must be a no-op", second)
        assertEquals(listOf("detachView", "clearVideoSurface", "stop", "release"), sequence)
    }

    @Test
    fun boundedFallback_preventsRunawaySwitchLoop_onRepeatedVideoFailures() {
        val sm = DecoderFallbackStateMachine(
            initialVideoPolicy = VideoDecoderPolicy.PREFER_HARDWARE,
            initialAudioPolicy = AudioDecoderPolicy.PLATFORM_PCM_PREFERRED,
        )
        val actions = mutableListOf<FallbackAction>()
        val codecs = listOf("c2.mtk.avc.decoder", "c2.android.avc.decoder", "c2.mtk.avc.decoder", "c2.android.avc.decoder")
        for (codec in codecs) {
            actions += sm.onFailure(
                DecoderFailureEvent(
                    mediaItemId = "sample-avc",
                    trackType = C.TRACK_TYPE_VIDEO,
                    decoderName = codec,
                    mimeType = "video/avc",
                    category = DecoderFailureCategory.VIDEO_DECODER_INIT_FAILED,
                    playerGeneration = sm.activeGeneration,
                    errorCode = PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                ),
            )
        }
        assertTrue(actions[0] is FallbackAction.SwitchVideoPolicyOnly)
        assertTrue(actions[1] is FallbackAction.TerminalError)
        assertTrue(actions[2] is FallbackAction.TerminalError)
        assertTrue(actions[3] is FallbackAction.TerminalError)
    }

    @Test
    fun videoScreenSource_preservesNativePlayerViewSurface_andRemovesRunawayWatchdogAndOverlap() {
        val src = File(appMainRoot(), "java/com/horus/audiocompanion/media/video/HorusVideoScreen.kt").readText()
        assertFalse(
            "HorusVideoScreen must NOT hijack PlayerView's TextureView.surfaceTextureListener",
            src.contains("installTextureSurfaceListener("),
        )
        assertFalse(
            "HorusVideoScreen must NOT run the 2500ms no-frame auto-switch watchdog",
            src.contains("onStartNoFrameWatchdog"),
        )
        assertFalse(
            "VideoDecoderTruthBadge must be stacked in top Column, never overlapped at hardcoded top = 56.dp",
            src.contains("top = 56.dp"),
        )
        assertTrue(
            "HorusVideoScreen must wire DecoderFallbackStateMachine live",
            src.contains("DecoderFallbackStateMachine("),
        )
        assertTrue(
            "HorusVideoScreen must restore semantic tracks from HorusPlaybackStateSnapshot",
            src.contains("restoreSemanticTracksFromSnapshot("),
        )
    }
}
