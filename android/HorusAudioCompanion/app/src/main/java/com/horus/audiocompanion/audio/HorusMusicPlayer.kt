package com.horus.audiocompanion.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadata
import android.media.MediaMetadataRetriever
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.audio.boost.BoostPolicyTier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.max

enum class RepeatMode {
    OFF,
    REPEAT_ALL,
    REPEAT_ONE,
}

object HorusQueueNavigator {
    fun onTrackEnded(
        currentIndex: Int,
        playlistSize: Int,
        repeatMode: RepeatMode,
        shuffleEnabled: Boolean = false,
        legacyRepeatEnabled: Boolean = false,
    ): Int? {
        if (playlistSize <= 0 || currentIndex !in 0 until playlistSize) return null
        return when (repeatMode) {
            RepeatMode.REPEAT_ONE -> currentIndex
            RepeatMode.REPEAT_ALL -> nextIndex(currentIndex, playlistSize, shuffleEnabled)
            RepeatMode.OFF -> when {
                legacyRepeatEnabled -> currentIndex
                playlistSize > 1 && currentIndex < playlistSize - 1 -> nextIndex(currentIndex, playlistSize, shuffleEnabled)
                else -> null
            }
        }
    }

    fun nextIndex(currentIndex: Int, playlistSize: Int, shuffleEnabled: Boolean = false): Int? {
        if (playlistSize <= 0) return null
        if (shuffleEnabled && playlistSize > 1) {
            return (currentIndex + 1 + (System.nanoTime() % (playlistSize - 1)).toInt()) % playlistSize
        }
        return (currentIndex + 1) % playlistSize
    }

    fun previousIndex(currentIndex: Int, playlistSize: Int): Int? {
        if (playlistSize <= 0) return null
        return if (currentIndex - 1 < 0) playlistSize - 1 else currentIndex - 1
    }
}

enum class SoundProfile(
    val displayName: String,
    val preset: HorusDspPreset?,
    val isBypass: Boolean,
    val calibrationStatus: String,
) {
    ORIGINAL("Original", null, true, "True Bypass (Reference)"),
    BALANCED("Balanced", HorusDspPreset.OPEN_FIT_BALANCED, false, "Experimental Listening Profile"),
    BASS("Bass", HorusDspPreset.BASS_ENHANCED, false, "Experimental Listening Profile"),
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
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val repeatEnabled: Boolean = false,
    val shuffleEnabled: Boolean = false,
    val playbackSpeed: Float = 1.0f,
    val sleepTimerRemainingSec: Int = 0,
    val activeAudioSessionId: Int = 0,
    val limiterGainReductionDb: Float = 0.0f,
    val activeProfile: SoundProfile = SoundProfile.BALANCED,
    val abCompareOriginal: Boolean = false,
    val fullChainDryBypass: Boolean = false,
    val customBandsDb: FloatArray = HorusDspPreset.OPEN_FIT_BALANCED.bandsDb.copyOf(),
    val canUndoEq: Boolean = false,
    val maxBoostEnabled: Boolean = false,
    val maxBoostPercent: Int = 0,
    val maxBoostGainDb: Float = 0.0f,
    val policyTier: BoostPolicyTier = BoostPolicyTier.EXTENDED,
    val preampDb: Float = 0.0f,
    val bassStrength: Int = 0,
    val nightModeEnabled: Boolean = false,
    val systemMuted: Boolean = false,
    val errorMessage: String? = null,
    val dspScopeLabel: String = "HORUS PLAYER DSP (App-Local Audio)",
)

/**
 * Local Music Player decoding SAF audio files (MP3/M4A/AAC/WAV/FLAC/OGG) via MediaExtractor + MediaCodec
 * into SoftwarePcmProcessor (HORUS DSP) and AudioTrack output.
 * Backed by PlaybackLifecycleCoordinator for AudioFocus, ACTION_AUDIO_BECOMING_NOISY, and MediaSession controls.
 */
class HorusMusicPlayer(
    private val context: Context,
    private val sharedMedia3Processor: HorusMedia3AudioProcessor? = null,
) {
    private val _state = MutableStateFlow(MusicPlayerUiState())
    val state: StateFlow<MusicPlayerUiState> = _state.asStateFlow()

    private val processor = SoftwarePcmProcessor(sampleRate = 48000, limiterCeilingDb = -1.0f)
    private val genesisNanoDsp = com.horus.audiocompanion.audio.dsp.HorusGenesisNanoDspProcessor(sampleRateHz = 48000)
    private val eqUndoStack = ArrayDeque<Pair<SoundProfile, FloatArray>>()

    private val sessionGen = AtomicLong(0L)
    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "HorusMusicMetadataIO").apply { isDaemon = true }
    }
    @Volatile var onAudioSessionIdBound: ((Int) -> Unit)? = null
    @Volatile var genesisConfigProvider: (() -> com.horus.audiocompanion.audio.dsp.HorusGenesisMasteringConfig)? = null
    @Volatile var onPcmBufferForHaptics: ((FloatArray, Int) -> Unit)? = null
    @Volatile var onOwnedPlaybackActiveChanged: ((Boolean) -> Unit)? = null
    private val trackLock = Any()
    @Volatile private var activeCancelFlag: AtomicBoolean? = null
    @Volatile private var activeTrack: AudioTrack? = null
    @Volatile private var paused = false
    @Volatile private var seekTargetUs: Long = -1L
    @Volatile private var worker: Thread? = null

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var mediaSession: MediaSession? = null
    private var noisyReceiver: BroadcastReceiver? = null

    private val becomingNoisyRegistrar = object : BecomingNoisyRegistrar {
        override fun register(onBecomingNoisy: () -> Unit) {
            if (noisyReceiver != null) return
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context?, intent: Intent?) {
                    if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                        onBecomingNoisy()
                    }
                }
            }
            val filter = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            val registered = runCatching {
                ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
                true
            }.getOrDefault(false)
            if (registered) {
                noisyReceiver = receiver
            }
        }

        override fun unregister() {
            val receiver = noisyReceiver ?: return
            noisyReceiver = null
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    private val lifecycleCoordinator = PlaybackLifecycleCoordinator(
        transport = object : PlaybackTransport {
            override fun isPlaying(): Boolean = _state.value.isPlaying
            override fun isPaused(): Boolean = _state.value.isPaused
            override fun playCurrentOrFirst() {
                val s = _state.value
                if (s.playlist.isNotEmpty()) playIndex(s.currentIndex.coerceAtLeast(0))
            }
            override fun pause(byUser: Boolean) = applyPauseState()
            override fun resume(byUser: Boolean) = applyResumeState()
            override fun stopAndRelease() = stopInternal(notifyCoordinator = false)
            override fun setDucking(ducked: Boolean) = processor.setOutputTrim(if (ducked) 0.35f else 1.0f)
            override fun next() = nextTrack()
            override fun previous() = previousTrack()
            override fun seekTo(positionMs: Long) = this@HorusMusicPlayer.seekTo(positionMs)
        },
        noisyRegistrar = becomingNoisyRegistrar,
    )

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        lifecycleCoordinator.onAudioFocusChange(change)
    }

    init {
        applyActiveDsp()
    }

    private fun ensureMediaSession(): MediaSession? {
        mediaSession?.let { return it }
        return runCatching {
            MediaSession(context, "HorusMusicPlayerSession").apply {
                setCallback(object : MediaSession.Callback() {
                    override fun onPlay() = lifecycleCoordinator.onMediaSessionPlay()
                    override fun onPause() = lifecycleCoordinator.onMediaSessionPause()
                    override fun onStop() = lifecycleCoordinator.onMediaSessionStop()
                    override fun onSkipToNext() = lifecycleCoordinator.onMediaSessionNext()
                    override fun onSkipToPrevious() = lifecycleCoordinator.onMediaSessionPrevious()
                    override fun onSeekTo(pos: Long) = lifecycleCoordinator.onMediaSessionSeekTo(pos)
                })
                mediaSession = this
            }
        }.getOrNull()
    }

    private fun publishMediaSessionState(playbackStateCode: Int, trackItem: MusicTrackItem? = null) {
        val session = if (playbackStateCode == PlaybackState.STATE_STOPPED) mediaSession else ensureMediaSession()
        if (session == null) return
        val s = _state.value
        val active = playbackStateCode == PlaybackState.STATE_PLAYING || playbackStateCode == PlaybackState.STATE_PAUSED
        runCatching {
            if (trackItem != null) {
                val meta = MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, trackItem.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, trackItem.artist)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, trackItem.durationMs)
                    .build()
                session.setMetadata(meta)
            }
            val actions = PlaybackState.ACTION_PLAY or
                PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_SKIP_TO_NEXT or
                PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_SEEK_TO
            val speed = if (playbackStateCode == PlaybackState.STATE_PLAYING) s.playbackSpeed else 0f
            val pbState = PlaybackState.Builder()
                .setActions(actions)
                .setState(playbackStateCode, s.positionMs, speed)
                .build()
            session.setPlaybackState(pbState)
            session.isActive = active
        }
    }

    fun restorePreferences(profile: SoundProfile, customBandsDb: FloatArray) {
        if (customBandsDb.size == 10 && customBandsDb.all { it.isFinite() }) {
            _state.value = _state.value.copy(
                activeProfile = profile,
                abCompareOriginal = profile.isBypass,
                customBandsDb = customBandsDb.copyOf(),
            )
            applyActiveDsp()
        }
    }

    fun addTracksFromUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        ioExecutor.execute {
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
    }

    fun setPlaylistAndPlay(items: List<MusicTrackItem>, startIndex: Int) {
        if (items.isEmpty() || startIndex !in items.indices) return
        _state.value = _state.value.copy(
            playlist = items,
            currentIndex = startIndex,
            durationMs = items[startIndex].durationMs,
            errorMessage = null,
        )
        playIndex(startIndex)
    }

    /**
     * Plays a single external `content://` or `file://` audio URI directly via ContentResolver
     * (uses OS-granted FLAG_GRANT_READ_URI_PERMISSION; requires NO READ_EXTERNAL_STORAGE permission).
     */
    fun playExternalUri(uri: Uri, fallbackTitle: String = "External Audio") {
        ioExecutor.execute {
            val item = runCatching {
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(context, uri)
                    val title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                        ?.takeIf { it.isNotBlank() } ?: fallbackTitle
                    val artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                        ?.takeIf { it.isNotBlank() } ?: "External Audio"
                    val dur = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                        ?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                    MusicTrackItem(uri.toString(), title, artist, dur)
                } finally {
                    runCatching { mmr.release() }
                }
            }.getOrElse {
                MusicTrackItem(uri.toString(), fallbackTitle, "External Audio", 0L)
            }
            setPlaylistAndPlay(listOf(item), startIndex = 0)
        }
    }

    fun selectProfile(profile: SoundProfile) {
        _state.value = _state.value.copy(activeProfile = profile, abCompareOriginal = profile.isBypass)
        applyActiveDsp()
    }

    fun toggleAbOriginal(useOriginal: Boolean) {
        _state.value = _state.value.copy(abCompareOriginal = useOriginal)
        applyActiveDsp()
    }

    fun updateCustomBand(index: Int, gainDb: Float) {
        val next = _state.value.customBandsDb.copyOf()
        if (index in next.indices && gainDb.isFinite()) {
            pushEqUndoSnapshot()
            next[index] = gainDb.coerceIn(HorusDspMath.MIN_EQ_BAND_DB, HorusDspMath.MAX_EQ_BAND_DB)
            _state.value = _state.value.copy(
                customBandsDb = next,
                activeProfile = SoundProfile.CUSTOM,
                abCompareOriginal = false,
                canUndoEq = eqUndoStack.isNotEmpty(),
            )
            applyActiveDsp()
        }
    }

    fun resetEqToFlat() {
        pushEqUndoSnapshot()
        _state.value = _state.value.copy(
            customBandsDb = FloatArray(10) { 0f },
            activeProfile = SoundProfile.CUSTOM,
            abCompareOriginal = false,
            canUndoEq = eqUndoStack.isNotEmpty(),
        )
        applyActiveDsp()
    }

    fun undoEqChange() {
        val prev = eqUndoStack.removeLastOrNull() ?: return
        _state.value = _state.value.copy(
            activeProfile = prev.first,
            customBandsDb = prev.second,
            abCompareOriginal = prev.first.isBypass,
            canUndoEq = eqUndoStack.isNotEmpty(),
        )
        applyActiveDsp()
    }

    private fun pushEqUndoSnapshot() {
        val cur = _state.value
        if (eqUndoStack.size >= 20) eqUndoStack.removeFirst()
        eqUndoStack.addLast(cur.activeProfile to cur.customBandsDb.copyOf())
    }

    fun setMaxBoost(
        enabled: Boolean,
        percent: Int,
        tier: BoostPolicyTier = _state.value.policyTier,
    ) {
        val clampedPercent = percent.coerceIn(0, 100)
        val gainDb = if (enabled && !_state.value.fullChainDryBypass) MaxBoostMath.sliderPercentToGainDb(clampedPercent, tier) else 0.0f
        _state.value = _state.value.copy(
            maxBoostEnabled = enabled,
            maxBoostPercent = clampedPercent,
            maxBoostGainDb = gainDb,
            policyTier = tier,
        )
        applyActiveDsp()
    }

    fun setFullChainDryBypass(dryBypass: Boolean) {
        _state.value = _state.value.copy(fullChainDryBypass = dryBypass)
        applyActiveDsp()
    }

    fun setStudioToneControls(
        preampDb: Float = _state.value.preampDb,
        bassStrength: Int = _state.value.bassStrength,
        nightModeEnabled: Boolean = _state.value.nightModeEnabled,
        systemMuted: Boolean = _state.value.systemMuted,
    ) {
        _state.value = _state.value.copy(
            preampDb = preampDb.coerceIn(-12.0f, 12.0f),
            bassStrength = bassStrength.coerceIn(0, 1000),
            nightModeEnabled = nightModeEnabled,
            systemMuted = systemMuted,
        )
        applyActiveDsp()
    }

    fun moveQueueItem(fromIndex: Int, toIndex: Int) {
        val cur = _state.value
        val list = cur.playlist.toMutableList()
        if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) return
        val moved = list.removeAt(fromIndex)
        list.add(toIndex, moved)
        val newCurrent = when {
            cur.currentIndex == fromIndex -> toIndex
            fromIndex < cur.currentIndex && toIndex >= cur.currentIndex -> cur.currentIndex - 1
            fromIndex > cur.currentIndex && toIndex <= cur.currentIndex -> cur.currentIndex + 1
            else -> cur.currentIndex
        }
        _state.value = cur.copy(playlist = list, currentIndex = newCurrent)
    }

    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.takeIf { it.isFinite() }?.coerceIn(0.5f, 2.0f) ?: 1.0f
        _state.value = _state.value.copy(playbackSpeed = clamped)
        activeTrack?.let { tr ->
            runCatching {
                tr.playbackParams = tr.playbackParams.setSpeed(clamped)
            }
        }
    }

    fun updateSleepTimerRemaining(seconds: Int) {
        _state.value = _state.value.copy(sleepTimerRemainingSec = seconds.coerceAtLeast(0))
    }

    companion object {
        const val MAX_ARTWORK_BYTES = 4 * 1024 * 1024

        fun extractEmbeddedArtworkBytes(context: Context, uriString: String): ByteArray? = runCatching {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(context, Uri.parse(uriString))
                val pic = mmr.embeddedPicture
                if (pic != null && pic.size in 1..MAX_ARTWORK_BYTES) pic else null
            } finally {
                runCatching { mmr.release() }
            }
        }.getOrNull()
    }

    private fun applyActiveDsp() {
        val s = _state.value
        val trim = if (s.systemMuted) 0.0f else 1.0f
        processor.setOutputTrim(trim)
        val boostDb = if (s.maxBoostEnabled && !s.fullChainDryBypass) {
            MaxBoostMath.sliderPercentToGainDb(s.maxBoostPercent, s.policyTier)
        } else {
            0.0f
        }
        val baseEqOff = s.abCompareOriginal || s.activeProfile.isBypass || s.fullChainDryBypass
        val hasStudioSculpt = !s.fullChainDryBypass && (s.bassStrength > 0 || s.nightModeEnabled)
        if (baseEqOff && !hasStudioSculpt) {
            val flat = FloatArray(10) { 0f }
            val netGain = if (s.fullChainDryBypass) 0f else boostDb + s.preampDb
            processor.updateFilters(flat, preampDb = 0f, digitalGainDb = netGain)
            sharedMedia3Processor?.updateDsp(flat, 0f, netGain, eqBypass = true, fullDryBypass = s.fullChainDryBypass, outputTrim = trim)
        } else {
            val bands = if (baseEqOff) {
                FloatArray(10) { 0f }
            } else {
                when (s.activeProfile) {
                    SoundProfile.CUSTOM -> s.customBandsDb.copyOf()
                    else -> (s.activeProfile.preset?.bandsDb ?: HorusDspPreset.OPEN_FIT_BALANCED.bandsDb).copyOf()
                }
            }
            if (s.nightModeEnabled) {
                bands[4] = (bands[4] + 2.5f).coerceIn(-12.0f, 12.0f)
                bands[5] = (bands[5] + 3.0f).coerceIn(-12.0f, 12.0f)
                bands[8] = (bands[8] - 2.5f).coerceIn(-12.0f, 12.0f)
                bands[9] = (bands[9] - 5.0f).coerceIn(-12.0f, 12.0f)
            }
            val maxPos = bands.maxOrNull()?.coerceAtLeast(0f) ?: 0f
            val safePreamp = (-maxPos * 0.25f).coerceAtLeast(-3.0f)
            val nightMakeupDb = if (s.nightModeEnabled) 3.0f else 0.0f
            val totalPreamp = safePreamp + s.preampDb
            processor.updateFilters(bands, preampDb = totalPreamp, digitalGainDb = boostDb + nightMakeupDb, bassStrength = s.bassStrength)
            sharedMedia3Processor?.updateDsp(
                bands,
                totalPreamp,
                boostDb + nightMakeupDb,
                eqBypass = baseEqOff,
                fullDryBypass = s.fullChainDryBypass,
                outputTrim = trim,
                bassStrength = s.bassStrength,
            )
        }
    }

    fun playIndex(index: Int) {
        val list = _state.value.playlist
        if (index !in list.indices) return
        stopPlaybackNonBlocking()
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

    fun pause() = lifecycleCoordinator.onUserPause()

    fun resume() = lifecycleCoordinator.onUserResume()

    private fun applyPauseState() {
        val cur = _state.value
        if (!cur.isPlaying || cur.isPaused) return
        paused = true
        _state.value = cur.copy(isPaused = true)
        com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.suppressSessionZeroForOwnedPcm = false
        onOwnedPlaybackActiveChanged?.invoke(false)
        publishMediaSessionState(PlaybackState.STATE_PAUSED)
    }

    private fun applyResumeState() {
        val cur = _state.value
        if (!cur.isPlaying || !cur.isPaused) return
        paused = false
        _state.value = cur.copy(isPaused = false)
        onOwnedPlaybackActiveChanged?.invoke(true)
        publishMediaSessionState(PlaybackState.STATE_PLAYING)
    }

    fun seekTo(positionMs: Long) {
        seekTargetUs = max(0L, positionMs) * 1000L
        _state.value = _state.value.copy(positionMs = max(0L, positionMs))
        val cur = _state.value
        if (cur.isPlaying) {
            publishMediaSessionState(
                if (cur.isPaused) PlaybackState.STATE_PAUSED else PlaybackState.STATE_PLAYING,
            )
        }
    }

    fun nextTrack() {
        val s = _state.value
        val next = HorusQueueNavigator.nextIndex(s.currentIndex, s.playlist.size, s.shuffleEnabled) ?: return
        playIndex(next)
    }

    fun previousTrack() {
        val s = _state.value
        val prev = HorusQueueNavigator.previousIndex(s.currentIndex, s.playlist.size) ?: return
        playIndex(prev)
    }

    fun toggleRepeat() {
        val next = when (_state.value.repeatMode) {
            RepeatMode.OFF -> RepeatMode.REPEAT_ALL
            RepeatMode.REPEAT_ALL -> RepeatMode.REPEAT_ONE
            RepeatMode.REPEAT_ONE -> RepeatMode.OFF
        }
        _state.value = _state.value.copy(
            repeatMode = next,
            repeatEnabled = next != RepeatMode.OFF,
        )
    }

    fun toggleShuffle() {
        _state.value = _state.value.copy(shuffleEnabled = !_state.value.shuffleEnabled)
    }

    fun stop() = stopInternal(notifyCoordinator = true)

    private fun stopInternal(notifyCoordinator: Boolean) {
        val wasActive = _state.value.isPlaying || _state.value.isPaused || activeTrack != null
        com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.suppressSessionZeroForOwnedPcm = false
        onOwnedPlaybackActiveChanged?.invoke(false)
        if (wasActive) {
            stopPlaybackNonBlocking()
        }
        abandonAudioFocus()
        becomingNoisyRegistrar.unregister()
        _state.value = _state.value.copy(isPlaying = false, isPaused = false, positionMs = 0L)
        publishMediaSessionState(PlaybackState.STATE_STOPPED)
        if (notifyCoordinator) {
            lifecycleCoordinator.onPlaybackEndedOrStopped()
        }
    }

    private fun stopPlaybackNonBlocking() {
        sessionGen.incrementAndGet()
        activeCancelFlag?.set(true)
        paused = false
        synchronized(trackLock) {
            activeTrack?.let { t ->
                runCatching { t.pause() }
                runCatching { t.flush() }
                runCatching { t.stop() }
            }
        }
        worker = null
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

    private fun buildAudioTrack(sampleRate: Int): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_FLOAT,
        )
        val built = AudioTrack.Builder()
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
        val sid = built.audioSessionId
        if (sid > 0) {
            _state.value = _state.value.copy(activeAudioSessionId = sid)
            onAudioSessionIdBound?.invoke(sid)
        }
        val targetSpeed = _state.value.playbackSpeed
        if (targetSpeed != 1.0f) {
            runCatching { built.playbackParams = built.playbackParams.setSpeed(targetSpeed) }
        }
        return built
    }

    private fun startWorker(trackItem: MusicTrackItem) {
        if (!requestAudioFocus()) {
            _state.value = _state.value.copy(errorMessage = "Audio focus denied by system")
            return
        }
        val mySessionId = sessionGen.incrementAndGet()
        val cancelFlag = AtomicBoolean(false)
        activeCancelFlag = cancelFlag
        paused = false
        _state.value = _state.value.copy(isPlaying = true, isPaused = false, durationMs = trackItem.durationMs)
        onOwnedPlaybackActiveChanged?.invoke(true)
        lifecycleCoordinator.onPlaybackStarted()
        publishMediaSessionState(PlaybackState.STATE_PLAYING, trackItem)

        worker = thread(start = true, name = "HorusMusicPlayerThread-$mySessionId") {
            val extractor = MediaExtractor()
            var codec: MediaCodec? = null
            var track: AudioTrack? = null
            var trackIsPaused = false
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
                    if (sessionGen.get() == mySessionId) {
                        _state.value = _state.value.copy(errorMessage = "No audio stream found in file")
                    }
                    return@thread
                }

                extractor.selectTrack(audioTrackIdx)
                val mime = mediaFormat.getString(MediaFormat.KEY_MIME)?.takeIf { it.isNotBlank() }
                if (mime == null) {
                    if (sessionGen.get() == mySessionId) {
                        _state.value = _state.value.copy(errorMessage = "Audio stream MIME type missing")
                    }
                    return@thread
                }
                var sampleRate = mediaFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var channels = mediaFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                var pcmEncoding = if (mediaFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                    mediaFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                } else {
                    AudioFormat.ENCODING_PCM_16BIT
                }

                if (channels !in 1..2) {
                    if (sessionGen.get() == mySessionId) {
                        _state.value = _state.value.copy(errorMessage = "Unsupported channel count ($channels); stereo/mono only")
                    }
                    return@thread
                }

                val durationUs = if (mediaFormat.containsKey(MediaFormat.KEY_DURATION)) {
                    mediaFormat.getLong(MediaFormat.KEY_DURATION)
                } else {
                    trackItem.durationMs * 1000L
                }
                if (sessionGen.get() == mySessionId) {
                    _state.value = _state.value.copy(durationMs = durationUs / 1000L)
                }

                processor.setSampleRate(sampleRate)
                genesisNanoDsp.setSampleRate(sampleRate)
                applyActiveDsp()

                codec = MediaCodec.createDecoderByType(mime)
                codec.configure(mediaFormat, null, null, 0)
                codec.start()

                synchronized(trackLock) {
                    if (cancelFlag.get() || sessionGen.get() != mySessionId) return@thread
                    track = buildAudioTrack(sampleRate)
                    activeTrack = track
                    track?.play()
                }

                val info = MediaCodec.BufferInfo()
                var sawInputEos = false
                var sawOutputEos = false
                var floatScratch = FloatArray(4096)
                val pcmWriter = PcmOutputWriter(channels = 2)
                var lastUiPositionEmitMs = 0L
                var lastUiMeterEmitMs = 0L
                var lastEmittedGrDb = 0.0f
                var clockBaseMs = 0L
                var headOffsetFrames = 0L
                var lastRawHead = 0L
                var headWrapHigh = 0L

                while (!cancelFlag.get() && sessionGen.get() == mySessionId && !sawOutputEos) {
                    if (paused) {
                        if (!trackIsPaused) {
                            runCatching { track?.pause(); track?.flush() }
                            trackIsPaused = true
                        }
                        Thread.sleep(25)
                        continue
                    } else if (trackIsPaused) {
                        runCatching { track?.play() }
                        trackIsPaused = false
                    }

                    val pendingSeek = seekTargetUs
                    if (pendingSeek >= 0L) {
                        seekTargetUs = -1L
                        extractor.seekTo(pendingSeek, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                        codec.flush()
                        runCatching { track?.flush() }
                        clockBaseMs = pendingSeek / 1000L
                        val rawNow = (track?.playbackHeadPosition?.toLong() ?: 0L) and 0xFFFFFFFFL
                        headOffsetFrames = headWrapHigh + rawNow
                        sawInputEos = false
                    }

                    if (!sawInputEos) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val inBuf = codec.getInputBuffer(inIdx)
                            if (inBuf != null) {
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
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val outFmt = codec.outputFormat
                        val newSr = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val newCh = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        val newEnc = if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else {
                            AudioFormat.ENCODING_PCM_16BIT
                        }
                        if (newCh !in 1..2 || (newEnc != AudioFormat.ENCODING_PCM_16BIT && newEnc != AudioFormat.ENCODING_PCM_FLOAT)) {
                            throw IllegalStateException("Unsupported decoded PCM format (ch=$newCh, enc=$newEnc)")
                        }
                        channels = newCh
                        pcmEncoding = newEnc
                        if (newSr != sampleRate) {
                            sampleRate = newSr
                            processor.setSampleRate(sampleRate)
                            genesisNanoDsp.setSampleRate(sampleRate)
                            applyActiveDsp()
                            synchronized(trackLock) {
                                runCatching { track?.stop(); track?.release() }
                                if (cancelFlag.get() || sessionGen.get() != mySessionId) {
                                    track = null
                                    activeTrack = null
                                    return@thread
                                }
                                track = buildAudioTrack(sampleRate)
                                activeTrack = track
                                track?.play()
                            }
                        }
                    } else if (outIdx >= 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0 && !cancelFlag.get()) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)

                            val sampleCount = if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                info.size / 4
                            } else {
                                info.size / 2
                            }
                            val stereoFloats = if (channels == 1) sampleCount * 2 else sampleCount
                            if (floatScratch.size < stereoFloats) {
                                floatScratch = FloatArray(stereoFloats)
                            }
                            if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
                                if (channels == 1) {
                                    var f = 0
                                    for (s in 0 until sampleCount) {
                                        val v = outBuf.float
                                        floatScratch[f++] = v
                                        floatScratch[f++] = v
                                    }
                                } else {
                                    for (s in 0 until sampleCount) {
                                        floatScratch[s] = outBuf.float
                                    }
                                }
                            } else {
                                if (channels == 1) {
                                    var f = 0
                                    for (s in 0 until sampleCount) {
                                        val v = outBuf.short / 32768.0f
                                        floatScratch[f++] = v
                                        floatScratch[f++] = v
                                    }
                                } else {
                                    for (s in 0 until sampleCount) {
                                        floatScratch[s] = outBuf.short / 32768.0f
                                    }
                                }
                            }

                            val sSnap = _state.value
                            val eqBypass = sSnap.abCompareOriginal || sSnap.activeProfile.isBypass
                            val meterSnap = processor.processStereoInterleavedRange(
                                floatScratch,
                                stereoFloats,
                                bypass = sSnap.fullChainDryBypass,
                                eqBypass = eqBypass,
                                safetyLimiterEnabled = true,
                            )
                            // Gate 1 (AUD-02): Run Genesis Nano DSP + Smart Bass Limiter + Haptic Bass Sync on owned PCM
                            if (!sSnap.fullChainDryBypass) {
                                val gCfg = genesisConfigProvider?.invoke()?.copy(
                                    bassBoostStrength = sSnap.bassStrength,
                                    preampDb = sSnap.preampDb,
                                )
                                if (gCfg != null && (gCfg.bassBoostStrength > 0 || gCfg.djPunch > 0.05f || gCfg.loudnessDensity > 0.05f)) {
                                    genesisNanoDsp.processStereoInterleavedInPlace(floatScratch, stereoFloats, gCfg)
                                }
                                onPcmBufferForHaptics?.invoke(floatScratch, stereoFloats)
                            }
                            // Gate C: Throttle meter StateFlow emissions to <= 15 fps (>= 66 ms, >= 0.25 dB delta)
                            // to prevent 90 Hz full-app recompositions and 435 ms main-thread touch stalls.
                            val meterNowMs = System.currentTimeMillis()
                            if (sessionGen.get() == mySessionId &&
                                meterNowMs - lastUiMeterEmitMs >= 66L &&
                                kotlin.math.abs(meterSnap.gainReductionDb - lastEmittedGrDb) >= 0.25f
                            ) {
                                lastUiMeterEmitMs = meterNowMs
                                lastEmittedGrDb = meterSnap.gainReductionDb
                                _state.value = _state.value.copy(limiterGainReductionDb = meterSnap.gainReductionDb)
                            }
                            if (!cancelFlag.get() && !paused) {
                                val currentTrack = track
                                if (currentTrack != null) {
                                    val writeRes = pcmWriter.writeAll(
                                        sink = { buf, off, cnt -> currentTrack.write(buf, off, cnt, AudioTrack.WRITE_BLOCKING) },
                                        buffer = floatScratch,
                                        sampleCount = stereoFloats,
                                        cancelFlag = cancelFlag,
                                    )
                                    if (writeRes is PcmWriteOutcome.Failed) {
                                        throw IllegalStateException(writeRes.reason)
                                    }
                                    // Rendered-output AudioTrack playback-head clock with 32-bit wraparound protection
                                    val rawHead = currentTrack.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                                    if (rawHead < lastRawHead) {
                                        headWrapHigh += 0x100000000L
                                    }
                                    lastRawHead = rawHead
                                    val renderedFrames = ((headWrapHigh + rawHead) - headOffsetFrames).coerceAtLeast(0L)
                                    val renderedPosMs = clockBaseMs + (renderedFrames * 1000L) / sampleRate.coerceAtLeast(1)
                                    val nowMs = System.currentTimeMillis()
                                    if (sessionGen.get() == mySessionId && nowMs - lastUiPositionEmitMs >= 250L) {
                                        lastUiPositionEmitMs = nowMs
                                        _state.value = _state.value.copy(positionMs = renderedPosMs)
                                    }
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEos = true
                            completedNaturally = true
                        }
                    }
                }
            } catch (t: Throwable) {
                if (!cancelFlag.get() && sessionGen.get() == mySessionId) {
                    _state.value = _state.value.copy(errorMessage = t.message ?: "Playback error")
                }
            } finally {
                synchronized(trackLock) {
                    if (activeTrack === track) activeTrack = null
                    runCatching { track?.pause() }
                    runCatching { track?.flush() }
                    runCatching { track?.stop() }
                    runCatching { track?.release() }
                }
                runCatching { codec?.stop() }
                runCatching { codec?.release() }
                runCatching { extractor.release() }
                if (sessionGen.get() == mySessionId) {
                    com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory.suppressSessionZeroForOwnedPcm = false
                    onOwnedPlaybackActiveChanged?.invoke(false)
                    abandonAudioFocus()
                    lifecycleCoordinator.onPlaybackEndedOrStopped()
                    _state.value = _state.value.copy(isPlaying = false, isPaused = false)
                    publishMediaSessionState(PlaybackState.STATE_STOPPED)
                    if (completedNaturally && !cancelFlag.get()) {
                        val cur = _state.value
                        val nextIdx = HorusQueueNavigator.onTrackEnded(
                            currentIndex = cur.currentIndex,
                            playlistSize = cur.playlist.size,
                            repeatMode = cur.repeatMode,
                            shuffleEnabled = cur.shuffleEnabled,
                            legacyRepeatEnabled = cur.repeatEnabled,
                        )
                        if (nextIdx != null) playIndex(nextIdx)
                    }
                }
            }
        }
    }
}
