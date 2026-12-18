package com.horus.audiocompanion.media.video

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player

/** State captured from a live player right before an atomic decoder-mode switch. */
data class DecoderSwitchSnapshot(
    val mediaItemIndex: Int = 0,
    val positionMs: Long = 0L,
    val playWhenReady: Boolean = true,
    val speed: Float = 1.0f,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
)

/**
 * Pure helpers for the crash-proof SW / HW / HW+ decoder switch.
 * Sequence (executed on the Main looper): capture -> pause + detach view -> release old
 * (inside runCatching) -> build new -> reattach -> restore, never two live players at once.
 */
object HorusDecoderSwitch {
    fun capture(player: Player?): DecoderSwitchSnapshot = runCatching {
        requireNotNull(player)
        DecoderSwitchSnapshot(
            mediaItemIndex = player.currentMediaItemIndex.coerceAtLeast(0),
            positionMs = player.currentPosition.coerceAtLeast(0L),
            playWhenReady = player.playWhenReady,
            speed = player.playbackParameters.speed.takeIf { it.isFinite() && it > 0f } ?: 1.0f,
            repeatMode = player.repeatMode,
        )
    }.getOrDefault(DecoderSwitchSnapshot())

    /** One-shot fallback chain: a failing mode degrades to the safest alternative. */
    fun fallbackFor(failed: VideoDecoderPreference): VideoDecoderPreference = when (failed) {
        VideoDecoderPreference.SW -> VideoDecoderPreference.HW
        VideoDecoderPreference.HW_PLUS -> VideoDecoderPreference.HW
        VideoDecoderPreference.HW -> VideoDecoderPreference.SW
    }

    fun isDecoderFailure(errorCode: Int): Boolean = when (errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        -> true
        else -> false
    }

    /**
     * Honest semantics:
     * - HW: hardware first for every mime, software as safe fallback.
     * - HW+: hardware first for video only; audio keeps the platform default order.
     * - SW: software first (c2.android.* / OMX.google.*), hardware as safe fallback.
     * Never returns an empty list when [all] is non-empty.
     */
    fun <T> orderByPreference(
        all: List<T>,
        pref: VideoDecoderPreference,
        mimeType: String,
        isSoftware: (T) -> Boolean,
    ): List<T> {
        if (all.size < 2) return all
        val ordered = when (pref) {
            VideoDecoderPreference.SW -> all.sortedByDescending(isSoftware)
            VideoDecoderPreference.HW -> all.sortedBy(isSoftware)
            VideoDecoderPreference.HW_PLUS ->
                if (mimeType.startsWith("video/")) all.sortedBy(isSoftware) else all
        }
        return ordered.ifEmpty { all }
    }

    fun describe(pref: VideoDecoderPreference): String = when (pref) {
        VideoDecoderPreference.HW -> "HW"
        VideoDecoderPreference.HW_PLUS -> "HW+"
        VideoDecoderPreference.SW -> "SW"
    }

    fun fallbackNotice(failed: VideoDecoderPreference, active: VideoDecoderPreference): String =
        "${describe(failed)} decoder failed — using ${describe(active)}"
}
