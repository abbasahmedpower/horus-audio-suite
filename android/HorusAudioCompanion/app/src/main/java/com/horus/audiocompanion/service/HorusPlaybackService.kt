package com.horus.audiocompanion.service

import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.horus.audiocompanion.ExternalAudioIntentResolver
import com.horus.audiocompanion.audio.HorusMedia3AudioProcessor
import com.horus.audiocompanion.touch.HorusTouchGuardController
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * M3: Media3 MediaSessionService backing HORUS audio/video playback.
 * Automatically surfaces playback in Android Quick Settings media card,
 * lockscreen controls, Bluetooth AVRCP metadata, audio focus, becoming-noisy,
 * and headset key events.
 */
@AndroidEntryPoint
class HorusPlaybackService : MediaSessionService() {

    @Inject
    lateinit var horusAudioProcessor: HorusMedia3AudioProcessor

    @Inject
    lateinit var touchGuardController: HorusTouchGuardController

    private var mediaSession: MediaSession? = null
    private var player: ExoPlayer? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: android.content.Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink {
                return DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(horusAudioProcessor))
                    .build()
            }
        }.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val exo = ExoPlayer.Builder(this, renderersFactory)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()

        player = exo
        mediaSession = MediaSession.Builder(this, exo)
            .setCallback(object : MediaSession.Callback {
                override fun onMediaButtonEvent(
                    session: MediaSession,
                    controllerInfo: MediaSession.ControllerInfo,
                    intent: Intent,
                ): Boolean {
                    if (touchGuardController.shouldInterceptMediaButtonIntent(intent)) {
                        return true
                    }
                    return super.onMediaButtonEvent(session, controllerInfo, intent)
                }

                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> {
                    val resolved = mediaItems.mapNotNull { item ->
                        val candidateUri = item.localConfiguration?.uri ?: item.requestMetadata.mediaUri
                        if (candidateUri != null && !ExternalAudioIntentResolver.isSafeMediaUri(candidateUri.toString())) {
                            null
                        } else if (item.localConfiguration != null) {
                            item
                        } else {
                            item.buildUpon().setUri(item.requestMetadata.mediaUri).build()
                        }
                    }.toMutableList()
                    return Futures.immediateFuture(resolved)
                }
            })
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val currentPlayer = mediaSession?.player
        if (currentPlayer == null ||
            !currentPlayer.playWhenReady ||
            currentPlayer.mediaItemCount == 0 ||
            currentPlayer.playbackState == Player.STATE_ENDED
        ) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mediaSession?.run {
            player.stop()
            player.release()
            release()
        }
        mediaSession = null
        player = null
        super.onDestroy()
    }
}
