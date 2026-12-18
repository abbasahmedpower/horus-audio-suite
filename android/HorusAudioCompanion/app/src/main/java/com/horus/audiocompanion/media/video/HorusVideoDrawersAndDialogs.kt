package com.horus.audiocompanion.media.video

import android.net.Uri
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.exoplayer.ExoPlayer
import com.horus.audiocompanion.audio.HorusDspMath
import com.horus.audiocompanion.media.iptv.HorusIptvParser
import com.horus.audiocompanion.media.iptv.HorusIptvRepoState
import com.horus.audiocompanion.media.iptv.HorusIptvRepository

@Composable
internal fun BoxScope.HorusVideoOverlayDrawersAndDialogs(
    panels: VideoOverlayPanelFlags,
    iptvState: HorusIptvRepoState,
    activeAudioSessionId: Int,
    studioState: VideoStudioDspState,
    exoPlayer: ExoPlayer,
    audioTracks: List<MediaTrackOption>,
    textTracks: List<MediaTrackOption>,
    speed: Float,
    subtitleDelayMs: Long,
    subtitleFontSizeSp: Float = 18f,
    subtitleBgAlpha: Float = 0.65f,
    subtitleBottomOffsetDp: Float = 44f,
    btAvSyncMs: Long,
    onPushStudioDsp: (VideoStudioDspState) -> Unit,
    onSelectStreamUri: (Uri) -> Unit,
    onPickSubtitle: () -> Unit,
    onUpdateSubtitleDelayMs: (Long) -> Unit,
    onUpdateSubtitleFontSizeSp: (Float) -> Unit = {},
    onUpdateSubtitleBgAlpha: (Float) -> Unit = {},
    onUpdateSubtitleBottomOffsetDp: (Float) -> Unit = {},
    onUpdateBtAvSyncMs: (Long) -> Unit,
    onUpdateSpeed: (Float) -> Unit,
    onUpdatePanels: (VideoOverlayPanelFlags) -> Unit,
) {
    if (panels.showIptvDrawer && !panels.controlsLocked) {
        IptvOverlayDrawer(
            modifier = Modifier.align(Alignment.CenterStart).fillMaxHeight().widthIn(min = 280.dp, max = 360.dp).statusBarsPadding().navigationBarsPadding(),
            channels = iptvState.enrichedChannels, categories = iptvState.categories, activeChannelId = iptvState.activeChannelId,
            connectionLabel = iptvState.reconnectNotice ?: iptvState.connectionState.name,
            epgLookup = { tvgId -> HorusIptvParser.findCurrentAndNextProgram(iptvState.epgPrograms, tvgId, System.currentTimeMillis() / 1000L).current?.title },
            onToggleFavorite = HorusIptvRepository::toggleFavorite,
            onSelectChannel = { ch -> HorusIptvRepository.selectActiveChannel(ch); onSelectStreamUri(Uri.parse(ch.streamUrl)); onUpdatePanels(panels.copy(showIptvDrawer = false)) },
            onClose = { onUpdatePanels(panels.copy(showIptvDrawer = false)) },
        )
    }
    if (panels.showAudioDrawer && !panels.controlsLocked) {
        HorusAudioStudioOverlayDrawer(
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight().widthIn(min = 280.dp, max = 360.dp).statusBarsPadding().navigationBarsPadding(),
            audioSessionId = activeAudioSessionId, studioState = studioState,
            onToggleDsp = { onPushStudioDsp(studioState.copy(dspEnabled = it)) },
            onBoostChange = { onPushStudioDsp(studioState.copy(boostDb = it)) },
            onSelectPreset = { p -> onPushStudioDsp(studioState.copy(selectedPreset = p, eqBandsDb = p.bandsDb.copyOf())) },
            onUpdateBand = { idx, v -> val next = studioState.eqBandsDb.copyOf(); if (idx in next.indices) { next[idx] = v.coerceIn(-12f, 12f); onPushStudioDsp(studioState.copy(eqBandsDb = next)) } },
            onResetEq = { onPushStudioDsp(studioState.copy(selectedPreset = null, eqBandsDb = FloatArray(HorusDspMath.BAND_FREQUENCIES_HZ.size) { 0f })) },
            onClose = { onUpdatePanels(panels.copy(showAudioDrawer = false)) },
        )
    }
    if (panels.showSubtitleDialog) {
        VideoSubtitleDialog(
            textTracks = textTracks,
            subtitleDelayMs = subtitleDelayMs,
            onPickSubtitle = onPickSubtitle,
            onSelectTextTrack = { tr ->
                exoPlayer.currentTracks.groups.getOrNull(tr.groupIndex)?.let { g ->
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, tr.trackIndex)).build()
                }
            },
            onSubtitleDelayChange = onUpdateSubtitleDelayMs,
            onDismiss = { onUpdatePanels(panels.copy(showSubtitleDialog = false)) },
            subtitleFontSizeSp = subtitleFontSizeSp,
            subtitleBgAlpha = subtitleBgAlpha,
            subtitleBottomOffsetDp = subtitleBottomOffsetDp,
            onSubtitleFontSizeChange = onUpdateSubtitleFontSizeSp,
            onSubtitleBgAlphaChange = onUpdateSubtitleBgAlpha,
            onSubtitleBottomOffsetChange = onUpdateSubtitleBottomOffsetDp,
        )
    }
    if (panels.showAudioTrackDialog) {
        VideoAudioTrackDialog(audioTracks, activeAudioSessionId, btAvSyncMs, onUpdateBtAvSyncMs, { tr ->
            exoPlayer.currentTracks.groups.getOrNull(tr.groupIndex)?.let { g ->
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon().setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, tr.trackIndex)).build()
            }
        }, { onUpdatePanels(panels.copy(showAudioTrackDialog = false)) })
    }
    if (panels.showSpeedDialog) {
        VideoSpeedDialog(speed, { sp -> onUpdateSpeed(sp); exoPlayer.playbackParameters = PlaybackParameters(sp, 1.0f) }, { onUpdatePanels(panels.copy(showSpeedDialog = false)) })
    }
}
