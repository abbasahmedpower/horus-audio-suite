package com.horus.audiocompanion.media.video

import androidx.media3.common.C
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class HorusPlaybackStateSnapshotTest {

    @Test
    fun snapshotPreservesFullPlaybackMetadataAndArabicSubtitles() {
        val arabicAudio = SemanticTrackDescriptor(
            trackType = C.TRACK_TYPE_AUDIO,
            formatId = "aud-2",
            mimeType = "audio/mp4a-latm",
            language = "ar",
            label = "Arabic Stereo",
            channelCount = 2,
            sampleRateHz = 48_000,
        )
        val arabicSub = SemanticTrackDescriptor(
            trackType = C.TRACK_TYPE_TEXT,
            formatId = "sub-1",
            mimeType = "text/vtt",
            language = "ar",
            label = "العربية",
        )
        val snap = HorusPlaybackStateSnapshot(
            mediaItemId = "ep-01",
            mediaUriString = "content://media/video/42",
            playlistUris = listOf("content://media/video/42", "content://media/video/43"),
            mediaItemIndex = 0,
            positionMs = 123_456L,
            playWhenReady = true,
            playbackSpeed = 1.25f,
            repeatMode = Player.REPEAT_MODE_ALL,
            shuffleModeEnabled = true,
            volume = 0.8f,
            isMuted = false,
            selectedAudioTrack = arabicAudio,
            selectedSubtitleTrack = arabicSub,
            externalSubtitleUri = "content://docs/ep01_ar.srt",
            externalSubtitleOffsetMs = -250L,
            externalSubtitleCharset = "windows-1256",
            audioOutputPath = AudioOutputPathMode.PCM_DSP_ELIGIBLE,
            surfaceAttached = true,
        )

        assertEquals(123_456L, snap.positionMs)
        assertEquals(1.25f, snap.playbackSpeed, 1e-6f)
        assertEquals(Player.REPEAT_MODE_ALL, snap.repeatMode)
        assertTrue(snap.shuffleModeEnabled)
        assertEquals(-250L, snap.externalSubtitleOffsetMs)
        assertEquals("windows-1256", snap.externalSubtitleCharset)

        // Verify existing Arabic UTF-8 BOM and Windows-1256 subtitle decoding remains intact
        val arabicSrt = "1\n00:00:01,000 --> 00:00:04,000\nمرحباً بكم في حورس\n"
        val utf8BomBytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + arabicSrt.toByteArray(Charsets.UTF_8)
        val decodedBom = SrtVttSubtitleParser.decodeBytes(utf8BomBytes)
        val bomCues = SrtVttSubtitleParser.parse(decodedBom)
        assertEquals(1, bomCues.size)
        assertEquals("مرحباً بكم في حورس", bomCues.first().text)

        val win1256Bytes = arabicSrt.toByteArray(Charset.forName("windows-1256"))
        val decodedWin1256 = SrtVttSubtitleParser.decodeBytes(win1256Bytes)
        val winCues = SrtVttSubtitleParser.parse(decodedWin1256)
        assertEquals(1, winCues.size)
        assertEquals("مرحباً بكم في حورس", winCues.first().text)
    }

    @Test
    fun semanticTrackRemapping_matchesNewlyPreparedTrackGroupsAndReportsMissingHonestly() {
        val savedAudio = SemanticTrackDescriptor(
            trackType = C.TRACK_TYPE_AUDIO,
            formatId = "aud-ar",
            mimeType = "audio/eac3",
            language = "ar",
            channelCount = 6,
            sampleRateHz = 48_000,
        )
        val newPlayerTracks = listOf(
            AvailableTrackEntry(
                groupIndex = 0,
                trackIndex = 0,
                descriptor = SemanticTrackDescriptor(C.TRACK_TYPE_AUDIO, "aud-en", "audio/mp4a-latm", "en", "English", channelCount = 2),
            ),
            AvailableTrackEntry(
                groupIndex = 1,
                trackIndex = 0,
                descriptor = SemanticTrackDescriptor(C.TRACK_TYPE_AUDIO, "aud-ar", "audio/eac3", "ar", "Arabic 5.1", channelCount = 6, sampleRateHz = 48_000),
            ),
        )
        val matched = PlaybackStateRestorationCoordinator.matchTrack(savedAudio, newPlayerTracks)
        assertTrue(matched is TrackMatchResult.Matched)
        assertEquals(1, (matched as TrackMatchResult.Matched).groupIndex)
        assertEquals(0, matched.trackIndex)

        // When saved language/format is absent, never silently select an unrelated track
        val savedJapaneseSub = SemanticTrackDescriptor(
            trackType = C.TRACK_TYPE_TEXT,
            formatId = "sub-ja",
            mimeType = "text/vtt",
            language = "ja",
            label = "Japanese",
        )
        val englishOnlySubs = listOf(
            AvailableTrackEntry(
                groupIndex = 2,
                trackIndex = 0,
                descriptor = SemanticTrackDescriptor(C.TRACK_TYPE_TEXT, "sub-en", "application/x-subrip", "en", "English"),
            ),
        )
        val missing = PlaybackStateRestorationCoordinator.matchTrack(savedJapaneseSub, englishOnlySubs)
        assertTrue(missing is TrackMatchResult.Missing)
    }
}
