package com.horus.audiocompanion.media.video

import androidx.media3.common.C
import androidx.media3.common.Tracks
import com.horus.audiocompanion.audio.HorusDspMath
import com.horus.audiocompanion.audio.HorusDspPreset

internal data class VideoOverlayPanelFlags(
    val controlsLocked: Boolean = false,
    val showAudioDrawer: Boolean = false,
    val showIptvDrawer: Boolean = false,
    val showSubtitleDialog: Boolean = false,
    val showAudioTrackDialog: Boolean = false,
    val showSpeedDialog: Boolean = false,
)

internal data class VideoStudioDspState(
    val dspEnabled: Boolean = true,
    val boostDb: Float = 0.0f,
    val selectedPreset: HorusDspPreset? = null,
    val eqBandsDb: FloatArray = FloatArray(HorusDspMath.BAND_FREQUENCIES_HZ.size) { 0f },
    val liveOutputPeakDbfs: Float = -120f,
    val liveGainReductionDb: Float = 0f,
    val livePreampDb: Float = 0f,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is VideoStudioDspState) return false
        return dspEnabled == other.dspEnabled &&
            boostDb == other.boostDb &&
            selectedPreset == other.selectedPreset &&
            eqBandsDb.contentEquals(other.eqBandsDb) &&
            liveOutputPeakDbfs == other.liveOutputPeakDbfs &&
            liveGainReductionDb == other.liveGainReductionDb &&
            livePreampDb == other.livePreampDb
    }

    override fun hashCode(): Int {
        var result = dspEnabled.hashCode()
        result = 31 * result + boostDb.hashCode()
        result = 31 * result + (selectedPreset?.hashCode() ?: 0)
        result = 31 * result + eqBandsDb.contentHashCode()
        return result
    }
}

internal object VideoTracksExtractor {
    fun extract(tracks: Tracks): Pair<List<MediaTrackOption>, List<MediaTrackOption>> {
        val audioList = mutableListOf<MediaTrackOption>()
        val subList = mutableListOf<MediaTrackOption>()
        tracks.groups.forEachIndexed { gIdx, group ->
            when (group.type) {
                C.TRACK_TYPE_AUDIO -> {
                    for (tIdx in 0 until group.length) {
                        val fmt = group.getTrackFormat(tIdx)
                        val label = fmt.label ?: fmt.language?.uppercase() ?: "Audio ${audioList.size + 1}"
                        audioList += MediaTrackOption(gIdx, tIdx, label, fmt.language, group.isTrackSelected(tIdx))
                    }
                }
                C.TRACK_TYPE_TEXT -> {
                    for (tIdx in 0 until group.length) {
                        val fmt = group.getTrackFormat(tIdx)
                        val label = fmt.label ?: fmt.language?.uppercase() ?: "Sub ${subList.size + 1}"
                        subList += MediaTrackOption(gIdx, tIdx, label, fmt.language, group.isTrackSelected(tIdx))
                    }
                }
            }
        }
        return audioList to subList
    }
}
