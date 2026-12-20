package com.horus.audiocompanion.media.video

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.horus.audiocompanion.R
import com.horus.audiocompanion.engine.HorusLog
import com.horus.audiocompanion.media.iptv.HorusIptvRepository
import com.horus.audiocompanion.media.iptv.IptvStreamConnectionState

data class ExternalPlayerLaunchSpec(
    val action: String,
    val uriString: String,
    val mimeType: String,
    val flags: Int,
)

object HorusExternalPlayerLauncher {
    fun buildSafeLaunchSpec(uriText: String, mimeType: String? = null): ExternalPlayerLaunchSpec {
        require(HorusVideoUriValidator.isSafePlaybackUri(uriText)) {
            "Unsafe media URI rejected for external player"
        }
        val resolvedMime = mimeType?.takeIf { it.isNotBlank() } ?: "video/*"
        return ExternalPlayerLaunchSpec(
            action = Intent.ACTION_VIEW,
            uriString = uriText,
            mimeType = resolvedMime,
            flags = Intent.FLAG_GRANT_READ_URI_PERMISSION,
        )
    }

    fun buildSafeActionViewIntent(uri: Uri, mimeType: String? = null): Intent {
        val spec = buildSafeLaunchSpec(uri.toString(), mimeType)
        return Intent(spec.action).apply {
            setDataAndType(uri, spec.mimeType)
            addFlags(spec.flags)
        }
    }

    fun preparePlaybackSafely(
        exoPlayer: ExoPlayer,
        videoUri: Uri,
        savedPosMs: Long,
        speed: Float,
        repeatMode: Int,
        playWhenReady: Boolean = true,
        queueUris: List<Uri> = listOf(videoUri),
        onError: (String) -> Unit,
    ) {
        val block = {
            runCatching {
                val safeQueue = queueUris
                    .filter { HorusVideoUriValidator.isSafePlaybackUri(it.toString()) }
                    .ifEmpty { listOf(videoUri) }
                val startIdx = safeQueue.indexOfFirst { it == videoUri }.let { idx ->
                    if (idx >= 0) idx else 0
                }
                val startPos = if (savedPosMs > 1000L) savedPosMs else 0L
                exoPlayer.setSeekParameters(SeekParameters.CLOSEST_SYNC)
                exoPlayer.setMediaItems(safeQueue.map { MediaItem.fromUri(it) }, startIdx, startPos)
                exoPlayer.prepare()
                exoPlayer.setPlaybackSpeed(speed)
                exoPlayer.repeatMode = repeatMode
                exoPlayer.playWhenReady = playWhenReady
            }.onFailure { err ->
                val redacted = HorusLog.redactSecrets(err.message ?: err.javaClass.simpleName)
                HorusIptvRepository.updateConnectionStatus(IptvStreamConnectionState.FAILED, redacted)
                onError("Playback init failed: $redacted")
            }
        }
        if (Looper.myLooper() == exoPlayer.applicationLooper) {
            block()
        } else {
            Handler(exoPlayer.applicationLooper).post { block() }
        }
    }

    fun preparePlaybackSafely(
        exoPlayer: ExoPlayer,
        videoUri: Uri,
        savedPosMs: Long,
        speed: Float,
        loopEnabled: Boolean,
        playWhenReady: Boolean = true,
        onError: (String) -> Unit,
    ) = preparePlaybackSafely(
        exoPlayer = exoPlayer,
        videoUri = videoUri,
        savedPosMs = savedPosMs,
        speed = speed,
        repeatMode = if (loopEnabled) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF,
        playWhenReady = playWhenReady,
        queueUris = listOf(videoUri),
        onError = onError,
    )

    fun launchExternalPlayer(
        context: Context,
        uri: Uri,
        mimeType: String? = null,
    ): Result<Unit> = runCatching {
        val viewIntent = buildSafeActionViewIntent(uri, mimeType)
        val chooser = Intent.createChooser(
            viewIntent,
            context.getString(R.string.ext_player_title),
        ).apply {
            if (context !is android.app.Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        HorusLog.log("HorusExtPlayer", "Launching external player for ${HorusLog.redactSecrets(uri.toString())}")
        context.startActivity(chooser)
    }.recoverCatching { err ->
        if (err is ActivityNotFoundException) {
            throw IllegalStateException("No external video player app installed on this device")
        }
        throw err
    }
}
