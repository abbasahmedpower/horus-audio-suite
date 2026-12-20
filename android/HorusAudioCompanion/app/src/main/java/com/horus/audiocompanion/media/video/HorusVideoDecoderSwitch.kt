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
internal class DecoderSwitchGuard {
    @Volatile private var switching = false

    @Synchronized
    fun tryStart(): Boolean {
        if (switching) return false
        switching = true
        return true
    }

    @Synchronized
    fun finish() {
        switching = false
    }
}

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
     * Verified policy:
     * - SW: software first; hardware is returned only when no software decoder exists.
     * - HW: hardwareAccelerated && !softwareOnly first; software fallback otherwise.
     * - HW+: the same hardware-first policy plus Media3 decoder fallback enabled by the factory.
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

    fun <T> orderByVerifiedPreference(
        all: List<T>,
        pref: VideoDecoderPreference,
        isSoftware: (T) -> Boolean,
        isHardware: (T) -> Boolean,
    ): List<T> {
        if (all.size < 2) return all
        val software = all.filter(isSoftware)
        val hardware = all.filter(isHardware)
        return when (pref) {
            VideoDecoderPreference.SW -> if (software.isNotEmpty()) software else all
            VideoDecoderPreference.HW, VideoDecoderPreference.HW_PLUS ->
                if (hardware.isNotEmpty()) hardware + all.filterNot { isHardware(it) } else all
        }
    }

    fun classifyCodecName(name: String): String {
        val normalized = name.trim().lowercase()
        return if (normalized.startsWith("c2.android.") || normalized.startsWith("omx.google.")) "SW" else "HW/UNKNOWN"
    }

    fun describe(pref: VideoDecoderPreference): String = when (pref) {
        VideoDecoderPreference.HW -> "HW"
        VideoDecoderPreference.HW_PLUS -> "HW+"
        VideoDecoderPreference.SW -> "SW"
    }

    fun rollbackPreference(previousWorking: VideoDecoderPreference, failed: VideoDecoderPreference): VideoDecoderPreference =
        if (previousWorking == failed) fallbackFor(failed) else previousWorking

    fun fallbackNotice(failed: VideoDecoderPreference, active: VideoDecoderPreference): String =
        "${describe(failed)} decoder failed — using ${describe(active)}"
}
