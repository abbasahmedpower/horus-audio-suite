package com.horus.audiocompanion.media.video

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.horus.audiocompanion.engine.HorusLog

internal fun registerHorusVideoListeners(
    player: ExoPlayer,
    listener: Player.Listener,
    analyticsListener: AnalyticsListener,
) {
    player.addListener(listener)
    player.addAnalyticsListener(analyticsListener)
}

internal fun createHorusDecoderAnalyticsListener(
    requestedMode: () -> VideoDecoderPreference,
    generation: () -> Int,
    onHudDiagnostic: (String) -> Unit,
): AnalyticsListener = object : AnalyticsListener {
    override fun onVideoDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
    ) {
        val classification = HorusDecoderSwitch.classifyCodecName(decoderName)
        val requested = requestedMode().name
        HorusLog.log(
            "HorusVideoDecoder",
            "requested=$requested actual=$decoderName class=$classification generation=${generation()}",
        )
        onHudDiagnostic("$requested: $decoderName ($classification)")
    }
}
