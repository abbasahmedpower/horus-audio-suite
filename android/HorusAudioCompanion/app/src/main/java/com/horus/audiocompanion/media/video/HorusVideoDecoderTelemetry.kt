package com.horus.audiocompanion.media.video

import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.horus.audiocompanion.R
import com.horus.audiocompanion.engine.HorusLog
import com.horus.audiocompanion.ui.theme.DarkColors
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.ui.theme.OverlayColors

internal fun registerHorusVideoListeners(
    player: ExoPlayer,
    listener: Player.Listener,
    analyticsListener: AnalyticsListener,
) {
    player.addListener(listener)
    player.addAnalyticsListener(analyticsListener)
}

@OptIn(UnstableApi::class)
internal fun createHorusDecoderAnalyticsListener(
    requestedMode: () -> VideoDecoderPreference,
    generation: () -> Int,
    onHudDiagnostic: (String) -> Unit,
    onVideoDecoderResolved: (decoderName: String, classification: DecoderClassification) -> Unit = { _, _ -> },
    onAudioDecoderResolved: (decoderName: String, classification: DecoderClassification) -> Unit = { _, _ -> },
    boundGeneration: Int? = null,
    classifier: (decoderName: String) -> DecoderClassification = { name ->
        DecoderClassifier.classifyRuntimeCodec(name)
    },
): AnalyticsListener = object : AnalyticsListener {
    override fun onVideoDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
    ) {
        val currentGen = generation()
        if (boundGeneration != null && boundGeneration != currentGen) return
        val classification = classifier(decoderName)
        val requested = requestedMode().name
        HorusLog.log(
            "HorusVideoDecoder",
            "track=video requested=$requested actual=$decoderName class=$classification generation=$currentGen",
        )
        onVideoDecoderResolved(decoderName, classification)
        onHudDiagnostic("$requested: $decoderName (${shortClassTag(classification)})")
    }

    override fun onAudioDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long,
    ) {
        val currentGen = generation()
        if (boundGeneration != null && boundGeneration != currentGen) return
        val classification = classifier(decoderName)
        val requested = requestedMode().name
        HorusLog.log(
            "HorusVideoDecoder",
            "track=audio requested=$requested actual=$decoderName class=$classification generation=$currentGen",
        )
        onAudioDecoderResolved(decoderName, classification)
    }

    private fun shortClassTag(classification: DecoderClassification): String = when (classification) {
        DecoderClassification.HARDWARE_ACCELERATED -> "HW"
        DecoderClassification.SOFTWARE_ONLY -> "SW"
        DecoderClassification.LIKELY_HARDWARE -> "HW?"
        DecoderClassification.LIKELY_SOFTWARE -> "SW?"
        DecoderClassification.UNKNOWN,
        DecoderClassification.PLATFORM_DEFAULT_UNCLASSIFIED,
        -> "UNKNOWN"
    }
}

@Composable
internal fun VideoDecoderTruthBadge(
    config: ResolvedPlaybackConfiguration,
    modifier: Modifier = Modifier,
) {
    val modeLabel = when (config.requestedMode) {
        PlaybackModePolicy.AUTO -> stringResource(R.string.video_decoder_mode_auto)
        PlaybackModePolicy.HW -> stringResource(R.string.video_decoder_mode_hw)
        PlaybackModePolicy.HW_PLUS -> stringResource(R.string.video_decoder_mode_hw_plus)
        PlaybackModePolicy.SW -> stringResource(R.string.video_decoder_mode_sw)
    }
    val videoClass = classificationLabel(config.resolvedVideoClassification)
    val audioClass = classificationLabel(config.resolvedAudioClassification)
    val audioPath = if (config.isHorusDspEligible) {
        stringResource(R.string.video_audio_path_pcm)
    } else {
        stringResource(R.string.video_audio_path_passthrough)
    }
    val hwPlusNote = if (config.requestedMode == PlaybackModePolicy.HW_PLUS) {
        when (config.hwPlusExtensionStatus) {
            HwPlusExtensionStatus.AVAILABLE_AND_SELECTED -> stringResource(R.string.video_hw_plus_ext_active)
            else -> stringResource(R.string.video_hw_plus_ext_absent)
        }
    } else {
        null
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(HorusDesignTokens.RadiusChip),
        color = OverlayColors.VideoHudSurface,
    ) {
        Column(modifier = Modifier.padding(horizontal = HorusDesignTokens.SpaceSm, vertical = HorusDesignTokens.SpaceXs)) {
            Text(
                text = stringResource(R.string.video_decoder_status_fmt, modeLabel, videoClass, audioClass, audioPath),
                color = DarkColors.OnSurface,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (hwPlusNote != null) {
                Text(
                    text = hwPlusNote,
                    color = DarkColors.Secondary,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun classificationLabel(classification: DecoderClassification): String = when (classification) {
    DecoderClassification.HARDWARE_ACCELERATED -> stringResource(R.string.video_decoder_class_hw)
    DecoderClassification.SOFTWARE_ONLY -> stringResource(R.string.video_decoder_class_sw)
    DecoderClassification.LIKELY_HARDWARE -> stringResource(R.string.video_decoder_class_likely_hw)
    DecoderClassification.LIKELY_SOFTWARE -> stringResource(R.string.video_decoder_class_likely_sw)
    DecoderClassification.UNKNOWN,
    DecoderClassification.PLATFORM_DEFAULT_UNCLASSIFIED,
    -> stringResource(R.string.video_decoder_class_unknown)
}
