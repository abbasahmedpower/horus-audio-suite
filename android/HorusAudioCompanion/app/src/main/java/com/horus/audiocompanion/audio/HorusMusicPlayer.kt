package com.horus.audiocompanion.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.math.max

enum class SoundProfile(
    val displayName: String,
    val preset: HorusDspPreset?,
    val isBypass: Boolean,
    val calibrationStatus: String,
) {
    ORIGINAL("Original", null, true, "True Bypass (Reference)"),
    BALANCED("Balanced", HorusDspPreset.OPEN_FIT_BALANCED, false, "Experimental Listening Profile"),
    BASS("Bass", HorusDspPreset.DIGITAL_GAIN_HIGH, false, "Experimental Listening Profile"),
    VOCAL("Vocal", HorusDspPreset.VOCAL_CLARITY, false, "Experimental Listening Profile"),
    CUSTOM("Custom", HorusDspPreset.OPEN_FIT_BALANCED, false, "User Custom EQ"),
}

data class MusicTrackItem(
    val uriString: String,
    val title: String,
    val artist: String,
    val durationMs: Long,
)

data class MusicPlayerUiState(
    val playlist: List<MusicTrackItem> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val isPaused: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val repeatEnabled: Boolean = false,
    val shuffleEnabled: Boolean = false,
    val activeProfile: SoundProfile = SoundProfile.BALANCED,
    val abCompareOriginal: Boolean = false,
    val customBandsDb: FloatArray = HorusDspPreset.OPEN_FIT_BALANCED.bandsDb.copyOf(),
    val errorMessage: String? = null,
    val dspScopeLabel: String = "HORUS PLAYER DSP (App-Local Audio)",
)

/**
 * Local Music Player decoding SAF audio files (MP3/M4A/AAC/WAV/FLAC/OGG) via MediaExtractor + MediaCodec
 * into SoftwarePcmProcessor (HORUS DSP) and AudioTrack output.
 * Never claims system-wide interception of third-party apps.
 */
class HorusMusicPlayer(private val context: Context) {
    private val _state = MutableStateFlow(MusicPlayerUiState())
    val state: StateFlow<MusicPlayerUiState> = _state.asStateFlow()

    private val processor = SoftwarePcmProcessor(sampleRate = 48000, limiterCeilingDb = -1.0f)

    @Volatile private var stopRequested = false
    @Volatile private var paused = false
    @Volatile private var seekTargetUs: Long = -1L
    private var worker: Thread? = null

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> pause()
            AudioManager.AUDIOFOCUS_GAIN -> resume()
        }
    }

    init {
        applyActiveDspLocked()
    }

    fun addTracksFromUris(uris: List<Uri>) {
        val added = uris.mapNotNull { uri ->
            runCatching {
                runCatching {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(context, uri)
                    val title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                        ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Unknown Track"
                    val artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "Local Audio"
                    val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    MusicTrackItem(uri.toString(), title, artist, dur)
                } finally {
                    runCatching { mmr.release() }
                }
            }.getOrNull()
        }
        if (added.isNotEmpty()) {
            val cur = _state.value
            val merged = (cur.playlist + added).distinctBy { it.uriString }
            val nextIdx = if (cur.currentIndex < 0) 0 else cur.currentIndex
            _state.value = cur.copy(
                playlist = merged,
                currentIndex = nextIdx,
                durationMs = merged.getOrNull(nextIdx)?.durationMs ?: cur.durationMs,
                errorMessage = null,
            )
        }
    }

    fun selectProfile(profile: SoundProfile) {
        _state.value = _state.value.copy(activeProfile = profile, abCompareOriginal = profile.isBypass)
        applyActiveDspLocked()
    }

    fun toggleAbOriginal(useOriginal: Boolean) {
        _state.value = _state.value.copy(abCompareOriginal = useOriginal)
        applyActiveDspLocked()
    }

    fun updateCustomBand(index: Int, gainDb: Float) {
        val next = _state.value.customBandsDb.copyOf()
        if (index in next.indices && gainDb.isFinite()) {
            next[index] = gainDb.coerceIn(HorusDspMath.MIN_EQ_BAND_DB, HorusDspMath.MAX_EQ_BAND_DB)
            _state.value = _state.value.copy(customBandsDb = next, activeProfile = SoundProfile.CUSTOM, abCompareOriginal = false)
            applyActiveDspLocked()
        }
    }

    private fun applyActiveDspLocked() {
        val s = _state.value
        val bypass = s.abCompareOriginal || s.activeProfile.isBypass
        if (bypass) {
            processor.updateFilters(FloatArray(10) { 0f }, preampDb = 0f, digitalGainDb = 0f)
        } else {
            val bands = when (s.activeProfile) {
                SoundProfile.CUSTOM -> s.customBandsDb
                else -> s.activeProfile.preset?.bandsDb ?: HorusDspPreset.OPEN_FIT_BALANCED.bandsDb
            }
            val (_, safePreamp) = HorusDspMath.computeEqSafePreampDb(bands, headroomDb = 1.0f)
            // Keep loudness-aware A/B parity: modest controlled boost for Bass only (+2 dB max into limiter)
            val controlledBoost = if (s.activeProfile == SoundProfile.BASS) 2.0f else 0.0f
            processor.updateFilters(bands, preampDb = safePreamp, digitalGainDb = controlledBoost)
        }
    }

    fun playIndex(index: Int) {
        val list = _state.value.playlist
        if (index !in list.indices) return
        stopPlaybackInternal()
        _state.value = _state.value.copy(currentIndex = index, positionMs = 0L, errorMessage = null)
        startWorker(list[index])
    }

    fun togglePlayPause() {
        val s = _state.value
        when {
            s.isPlaying && !s.isPaused -> pause()
            s.isPlaying && s.isPaused -> resume()
            s.playlist.isNotEmpty() -> playIndex(s.currentIndex.coerceAtLeast(0))
        }
    }

    fun pause() {
        paused = true
        _state.value = _state.value.copy(isPaused = true)
    }

    fun resume() {
        if (_state.value.isPlaying) {
            paused = false
            _state.value = _state.value.copy(isPaused = false)
        }
    }

    fun seekTo(positionMs: Long) {
        seekTargetUs = max(0L, positionMs) * 1000L
        _state.value = _state.value.copy(positionMs = max(0L, positionMs))
    }

    fun nextTrack() {
        val s = _state.value
        if (s.playlist.isEmpty()) return
        val next = if (s.shuffleEnabled && s.playlist.size > 1) {
            ((s.currentIndex + 1 + (System.nanoTime() % (s.playlist.size - 1)).toInt()) % s.playlist.size)
        } else {
            (s.currentIndex + 1) % s.playlist.size
        }
        playIndex(next)
    }

    fun previousTrack() {
        val s = _state.value
        if (s.playlist.isEmpty()) return
        val prev = if (s.currentIndex - 1 < 0) s.playlist.lastIndex else s.currentIndex - 1
        playIndex(prev)
    }

    fun toggleRepeat() {
        _state.value = _state.value.copy(repeatEnabled = !_state.value.repeatEnabled)
    }

    fun toggleShuffle() {
        _state.value = _state.value.copy(shuffleEnabled = !_state.value.shuffleEnabled)
    }

    fun stop() {
        stopPlaybackInternal()
        abandonAudioFocus()
        _state.value = _state.value.copy(isPlaying = false, isPaused = false, positionMs = 0L)
    }

    private fun stopPlaybackInternal() {
        stopRequested = true
        paused = false
        worker?.join(600)
        worker = null
        stopRequested = false
    }

    private fun requestAudioFocus(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setOnAudioFocusChangeListener(focusListener)
                .build()
            focusRequest = req
            return audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        @Suppress("DEPRECATION")
        return audioManager.requestAudioFocus(
            focusListener,
            AudioManager.STREAM_MUSIC,
            AudioManager.AUDIOFOCUS_GAIN,
        ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(focusListener)
        }
    }

    private fun startWorker(trackItem: MusicTrackItem) {
        if (!requestAudioFocus()) {
            _state.value = _state.value.copy(errorMessage = "Audio focus denied by system")
            return
        }
        stopRequested = false
        paused = false
        _state.value = _state.value.copy(isPlaying = true, isPaused = false, durationMs = trackItem.durationMs)

        worker = thread(start = true, name = "HorusMusicPlayerThread") {
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            var track: AudioTrack? = null
            var completedNaturally = false
            try {
                extractor.setDataSource(context, Uri.parse(trackItem.uriString), null)
                var audioTrackIdx = -1
                var mediaFormat: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val fmt = extractor.getTrackFormat(i)
                    val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                    if (mime.startsWith("audio/")) {
                        audioTrackIdx = i
                        mediaFormat = fmt
                        break
                    }
                }
                if (audioTrackIdx < 0 || mediaFormat == null) {
                    _state.value = _state.value.copy(errorMessage = "No audio stream found in file")
                    return@thread
                }

                extractor.selectTrack(audioTrackIdx)
                val mime = mediaFormat.getString(MediaFormat.KEY_MIME)!!
                val sampleRate = mediaFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val channels = mediaFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceIn(1, 2)
                val durationUs = if (mediaFormat.containsKey(MediaFormat.KEY_DURATION)) {
                    mediaFormat.getLong(MediaFormat.KEY_DURATION)
                } else {
                    trackItem.durationMs * 1000L
                }
                _state.value = _state.value.copy(durationMs = durationUs / 1000L)

                processor.setSampleRate(sampleRate)
                applyActiveDspLocked()

                codec = MediaCodec.createDecoderByType(mime)
                codec.configure(mediaFormat, null, null, 0)
                codec.start()

                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_FLOAT,
                )
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build(),
                    )
                    .setBufferSizeInBytes(max(minBuf, 8192 * 4))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                track.play()

                val info = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false
                var floatScratch = FloatArray(4096)

                while (!stopRequested && !sawOutputEos) {
                    if (paused) {
                        Thread.sleep(40)
                        continue
                    }
                    val pendingSeek = seekTargetUs
                    if (pendingSeek >= 0L) {
                        seekTargetUs = -1L
                        extractor.seekTo(pendingSeek, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        codec.flush()
                        sawInputEos = false
                    }

                    if (!sawInputEos) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)!!
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                sawInputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    if (outIdx >= 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)
                            val shortCount = info.size / 2
                            val stereoFloats = if (channels == 1) shortCount * 2 else shortCount
                            if (floatScratch.size < stereoFloats) {
                                floatScratch = FloatArray(stereoFloats)
                            }
                            if (channels == 1) {
                                var f = 0
                                for (s in 0 until shortCount) {
                                    val v = outBuf.short / 32768.0f
                                    floatScratch[f++] = v
                                    floatScratch[f++] = v
                                }
                            } else {
                                for (s in 0 until shortCount) {
                                    floatScratch[s] = outBuf.short / 32768.0f
                                }
                            }

                            val bypass = _state.value.abCompareOriginal || _state.value.activeProfile.isBypass
                            processor.processStereoInterleavedRange(floatScratch, stereoFloats, bypass = bypass)
                            track.write(floatScratch, 0, stereoFloats, AudioTrack.WRITE_BLOCKING)
                            _state.value = _state.value.copy(positionMs = info.presentationTimeUs / 1000L)
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEos = true
                            completedNaturally = true
                        }
                    }
                }
            } catch (t: Throwable) {
                if (!stopRequested) {
                    _state.value = _state.value.copy(errorMessage = t.message ?: "Playback error")
                }
            } finally {
                runCatching { track?.stop() }
                runCatching { track?.release() }
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { extractor.release() }
                abandonAudioFocus()
                _state.value = _state.value.copy(isPlaying = false, isPaused = false)
                if (completedNaturally && !stopRequested) {
                    val cur = _state.value
                    if (cur.repeatEnabled) {
                        playIndex(cur.currentIndex)
                    } else if (cur.playlist.size > 1) {
                        nextTrack()
                    }
                }
            }
        }
    }
}
