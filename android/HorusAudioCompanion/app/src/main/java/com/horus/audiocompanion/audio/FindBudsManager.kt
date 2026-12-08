package com.horus.audiocompanion.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.Closeable
import kotlin.math.roundToInt

enum class FindToneMode {
    PHONE_RINGTONE,
    BEACON_TONE,
}

data class FindBudsVolumeSnapshot(
    val previousAlarmVolume: Int,
    val previousMusicVolume: Int,
    val targetAlarmVolume: Int?,
    val targetMusicVolume: Int?,
)

data class FindBudsUiState(
    val active: Boolean = false,
    val mode: FindToneMode = FindToneMode.PHONE_RINGTONE,
    val targetLabel: String = "both",
    val routedDeviceName: String = "Current Bluetooth route (intended)",
    val errorMessage: String? = null,
    val remainingSeconds: Int = 0,
)

/**
 * Pure volume-boost & restore math for Find Buds (unit-tested on JVM without Android Context).
 */
object FindBudsVolumePolicy {
    const val SAFETY_TIMEOUT_SECONDS = 30

    fun computeTargetVolumes(
        currentAlarm: Int,
        maxAlarm: Int,
        currentMusic: Int,
        maxMusic: Int,
    ): FindBudsVolumeSnapshot {
        val targetAlarm = if (maxAlarm > 0 && currentAlarm < (maxAlarm * 0.75f)) {
            (maxAlarm * 0.85f).roundToInt().coerceIn(0, maxAlarm)
        } else {
            null
        }
        val targetMusic = if (maxMusic > 0 && currentMusic < (maxMusic * 0.65f)) {
            (maxMusic * 0.75f).roundToInt().coerceIn(0, maxMusic)
        } else {
            null
        }
        return FindBudsVolumeSnapshot(
            previousAlarmVolume = currentAlarm,
            previousMusicVolume = currentMusic,
            targetAlarmVolume = targetAlarm,
            targetMusicVolume = targetMusic,
        )
    }

    fun restoreVolumes(
        snapshot: FindBudsVolumeSnapshot,
        setAlarmVolume: (Int) -> Unit,
        setMusicVolume: (Int) -> Unit,
    ) {
        if (snapshot.targetAlarmVolume != null) {
            runCatching { setAlarmVolume(snapshot.previousAlarmVolume) }
        }
        if (snapshot.targetMusicVolume != null) {
            runCatching { setMusicVolume(snapshot.previousMusicVolume) }
        }
    }
}

/**
 * Clean-room FindBudsManager:
 * - Coordinates audio focus through AudioSessionCoordinator before playback.
 * - Supports PHONE_RINGTONE and BEACON_TONE with USAGE_ALARM + CONTENT_TYPE_SONIFICATION.
 * - Remembers & always restores STREAM_ALARM / STREAM_MUSIC volumes on stop (even after exceptions).
 * - Enforces 30-second safety auto-stop timer.
 */
class FindBudsManager(
    private val context: Context,
    private val sessionCoordinator: AudioSessionCoordinator,
) : Closeable {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(FindBudsUiState())
    val state: StateFlow<FindBudsUiState> = _state.asStateFlow()

    private var activeRingtone: Ringtone? = null
    private var activeMediaPlayer: MediaPlayer? = null
    private var focusRequest: AudioFocusRequest? = null
    private var savedVolumeSnapshot: FindBudsVolumeSnapshot? = null
    private var timeoutJob: Job? = null
    private var sessionGen: Long = 0L

    init {
        sessionCoordinator.registerStopHandler(HorusAudioStreamType.FIND_MY_BUDS) { stopFinding() }
    }

    fun startFinding(
        mode: FindToneMode,
        targetLabel: String = "both",
        customBeaconUri: Uri? = null,
    ): Boolean {
        stopFinding()
        sessionGen = sessionCoordinator.acquireSession(HorusAudioStreamType.FIND_MY_BUDS)

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val focusReq = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    stopFinding()
                }
            }
            .build()
        val granted = audioManager.requestAudioFocus(focusReq) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!granted) {
            _state.value = _state.value.copy(
                active = false,
                errorMessage = "Audio focus denied by system.",
            )
            return false
        }
        focusRequest = focusReq

        val curAlarm = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
        val maxAlarm = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val curMusic = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val maxMusic = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val snap = FindBudsVolumePolicy.computeTargetVolumes(curAlarm, maxAlarm, curMusic, maxMusic)
        savedVolumeSnapshot = snap
        snap.targetAlarmVolume?.let { runCatching { audioManager.setStreamVolume(AudioManager.STREAM_ALARM, it, 0) } }
        snap.targetMusicVolume?.let { runCatching { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, it, 0) } }

        val started = when (mode) {
            FindToneMode.PHONE_RINGTONE -> startRingtone(attrs)
            FindToneMode.BEACON_TONE -> startBeacon(attrs, customBeaconUri)
        }
        if (!started) {
            stopFinding()
            return false
        }

        val routedName = resolveCurrentBluetoothRouteName() ?: "Intended Bluetooth route (no active BT route reported)"
        _state.value = FindBudsUiState(
            active = true,
            mode = mode,
            targetLabel = targetLabel,
            routedDeviceName = routedName,
            errorMessage = null,
            remainingSeconds = FindBudsVolumePolicy.SAFETY_TIMEOUT_SECONDS,
        )

        timeoutJob = scope.launch {
            for (sec in FindBudsVolumePolicy.SAFETY_TIMEOUT_SECONDS downTo 1) {
                _state.value = _state.value.copy(remainingSeconds = sec)
                delay(1000L)
            }
            stopFinding()
        }
        return true
    }

    private fun startRingtone(attrs: AudioAttributes): Boolean {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        if (uri == null) {
            _state.value = _state.value.copy(errorMessage = "No default ringtone or alarm URI available.")
            return false
        }
        return runCatching {
            val rt = RingtoneManager.getRingtone(context, uri)
            if (rt == null) {
                _state.value = _state.value.copy(errorMessage = "Could not load system ringtone.")
                return false
            }
            rt.audioAttributes = attrs
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                rt.isLooping = true
            }
            rt.play()
            activeRingtone = rt
            true
        }.getOrElse { exc ->
            _state.value = _state.value.copy(errorMessage = exc.message ?: "Ringtone playback failed.")
            false
        }
    }

    private fun startBeacon(attrs: AudioAttributes, customUri: Uri?): Boolean {
        val uri = customUri ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        if (uri == null) {
            _state.value = _state.value.copy(errorMessage = "No beacon notification URI available.")
            return false
        }
        return runCatching {
            val mp = MediaPlayer().apply {
                setAudioAttributes(attrs)
                setDataSource(context, uri)
                isLooping = true
                prepare()
                start()
            }
            activeMediaPlayer = mp
            true
        }.getOrElse { exc ->
            _state.value = _state.value.copy(errorMessage = exc.message ?: "Beacon playback failed.")
            false
        }
    }

    private fun resolveCurrentBluetoothRouteName(): String? {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val bt = outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        return bt?.productName?.toString()?.takeIf { it.isNotBlank() }
    }

    fun stopFinding() {
        timeoutJob?.cancel()
        timeoutJob = null
        try {
            runCatching { activeRingtone?.stop() }
            activeRingtone = null
            runCatching {
                activeMediaPlayer?.stop()
                activeMediaPlayer?.release()
            }
            activeMediaPlayer = null
            focusRequest?.let { req -> runCatching { audioManager.abandonAudioFocusRequest(req) } }
            focusRequest = null
        } finally {
            savedVolumeSnapshot?.let { snap ->
                FindBudsVolumePolicy.restoreVolumes(
                    snapshot = snap,
                    setAlarmVolume = { audioManager.setStreamVolume(AudioManager.STREAM_ALARM, it, 0) },
                    setMusicVolume = { audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, it, 0) },
                )
            }
            savedVolumeSnapshot = null
            sessionCoordinator.releaseSession(HorusAudioStreamType.FIND_MY_BUDS, sessionGen)
            sessionGen = 0L
            _state.value = _state.value.copy(active = false, remainingSeconds = 0)
        }
    }

    /**
     * Deterministic lifecycle teardown: stops audio/ringtone, restores volumes,
     * unregisters coordinator hook, and cancels the internal coroutine scope.
     */
    override fun close() {
        stopFinding()
        sessionCoordinator.unregisterStopHandler(HorusAudioStreamType.FIND_MY_BUDS)
        scope.cancel()
    }
}
