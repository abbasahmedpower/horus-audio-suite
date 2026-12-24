package com.horus.audiocompanion.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.audiofx.AudioEffect
import android.os.Build
import android.os.Process
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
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
import com.horus.audiocompanion.audio.HorusSessionBrain
import com.horus.audiocompanion.audio.boost.ExternalSessionEventKind
import com.horus.audiocompanion.audio.boost.NormalizedExternalSessionEvent
import com.horus.audiocompanion.engine.HorusLog
import com.horus.audiocompanion.touch.HorusTouchGuardController
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

enum class MediaControllerTrustTier {
    OWN_APP_OR_NOTIFICATION,
    SYSTEM_TRANSPORT_ONLY,
    REJECTED,
}

/**
 * Pure JVM-testable access-control policy for exported [HorusPlaybackService].
 * Prevents arbitrary third-party UIDs from connecting or injecting media URIs while
 * preserving own-app UI, Media3 notification controls, SystemUI, and Bluetooth AVRCP transport.
 */
object HorusMediaSessionAccessPolicy {
    fun classifyController(
        controllerUid: Int,
        appUid: Int,
        isMediaNotificationController: Boolean,
        isPlatformTrusted: Boolean,
        isAutomotiveOrCompanion: Boolean,
    ): MediaControllerTrustTier = when {
        isMediaNotificationController || (appUid > 0 && controllerUid == appUid) ->
            MediaControllerTrustTier.OWN_APP_OR_NOTIFICATION
        controllerUid == Process.SYSTEM_UID || isPlatformTrusted || isAutomotiveOrCompanion ->
            MediaControllerTrustTier.SYSTEM_TRANSPORT_ONLY
        else -> MediaControllerTrustTier.REJECTED
    }
}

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

    @Inject
    lateinit var sessionBrain: HorusSessionBrain

    @Volatile private var effectReceiverRegistered = false
    private val effectReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val action = intent.action ?: return
            val kind = when (action) {
                AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> ExternalSessionEventKind.OPEN
                AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> ExternalSessionEventKind.CLOSE
                else -> return
            }
            val sid = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR)
            val pkg = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME)
            val senderPkg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runCatching { sentFromPackage }.getOrNull()
            } else {
                null
            }
            val senderUid = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                runCatching { sentFromUid }.getOrNull()
            } else {
                null
            }
            HorusLog.log("HorusOemAudio", "BROADCAST_${kind.name} sid=$sid")
            sessionBrain.onExternalEffectSessionEvent(
                NormalizedExternalSessionEvent(
                    kind = kind,
                    packageName = pkg,
                    sessionId = sid,
                    senderPackage = senderPkg,
                    senderUid = senderUid,
                ),
            )
        }
    }

    private var mediaSession: MediaSession? = null
    private var player: ExoPlayer? = null

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val filter = IntentFilter().apply {
            addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
            addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        }
        if (!effectReceiverRegistered) {
            ContextCompat.registerReceiver(this, effectReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            effectReceiverRegistered = true
        }
        sessionBrain.ensureReceiversRegistered()
        val renderersFactory = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(
                context: android.content.Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink {
                val sink = DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf(horusAudioProcessor))
                    .build()
                sink.setOffloadMode(AudioSink.OFFLOAD_MODE_DISABLED)
                return sink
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
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult {
                    val tier = HorusMediaSessionAccessPolicy.classifyController(
                        controllerUid = controller.uid,
                        appUid = applicationInfo.uid,
                        isMediaNotificationController = session.isMediaNotificationController(controller),
                        isPlatformTrusted = controller.isTrusted,
                        isAutomotiveOrCompanion = session.isAutomotiveController(controller) ||
                            session.isAutoCompanionController(controller),
                    )
                    return when (tier) {
                        MediaControllerTrustTier.OWN_APP_OR_NOTIFICATION -> super.onConnect(session, controller)
                        MediaControllerTrustTier.SYSTEM_TRANSPORT_ONLY -> {
                            val transportCommands = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                                .buildUpon()
                                .removeAll(Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS)
                                .build()
                            MediaSession.ConnectionResult.accept(
                                MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS,
                                transportCommands,
                            )
                        }
                        MediaControllerTrustTier.REJECTED -> MediaSession.ConnectionResult.reject()
                    }
                }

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
                    val tier = HorusMediaSessionAccessPolicy.classifyController(
                        controllerUid = controller.uid,
                        appUid = applicationInfo.uid,
                        isMediaNotificationController = mediaSession.isMediaNotificationController(controller),
                        isPlatformTrusted = controller.isTrusted,
                        isAutomotiveOrCompanion = mediaSession.isAutomotiveController(controller) ||
                            mediaSession.isAutoCompanionController(controller),
                    )
                    if (tier != MediaControllerTrustTier.OWN_APP_OR_NOTIFICATION) {
                        return Futures.immediateFuture(mutableListOf())
                    }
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

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        val currentSession = mediaSession ?: return null
        val tier = HorusMediaSessionAccessPolicy.classifyController(
            controllerUid = controllerInfo.uid,
            appUid = applicationInfo.uid,
            isMediaNotificationController = currentSession.isMediaNotificationController(controllerInfo),
            isPlatformTrusted = controllerInfo.isTrusted,
            isAutomotiveOrCompanion = currentSession.isAutomotiveController(controllerInfo) ||
                currentSession.isAutoCompanionController(controllerInfo),
        )
        return if (tier == MediaControllerTrustTier.REJECTED) null else currentSession
    }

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
        if (effectReceiverRegistered) {
            runCatching { unregisterReceiver(effectReceiver) }
            effectReceiverRegistered = false
        }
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
