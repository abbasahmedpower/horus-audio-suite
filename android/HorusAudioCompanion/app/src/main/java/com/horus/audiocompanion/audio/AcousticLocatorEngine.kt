package com.horus.audiocompanion.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class LocatorChannel { LEFT, RIGHT, BOTH }

enum class VerifiedOutputRoute {
    BLUETOOTH_AUDIO,
    WIRED_HEADSET,
    PHONE_SPEAKER,
    UNKNOWN,
}

data class AcousticLocatorUiState(
    val isPlaying: Boolean = false,
    val selectedChannel: LocatorChannel = LocatorChannel.BOTH,
    val outputRoute: VerifiedOutputRoute = VerifiedOutputRoute.UNKNOWN,
    val routeDescription: String = "Route not checked",
    val channelSeparationVerified: Boolean = false,
    val remainingSeconds: Int = 0,
    val lastStopReason: String? = null,
)

object AcousticLocatorGenerator {
    const val DEFAULT_AMPLITUDE = 0.35f
    const val HARD_CEILING_AMPLITUDE = 0.60f
    const val MAX_DURATION_SECONDS = 30

    /**
     * Generates a smooth, click-free repeating locating chirp into interleaved stereo PCM.
     */
    fun fillStereoChirpBlock(
        buffer: FloatArray,
        sampleRate: Int,
        startFrameIndex: Long,
        channel: LocatorChannel,
        amplitude: Float = DEFAULT_AMPLITUDE,
    ) {
        val safeAmp = amplitude.coerceIn(0.05f, HARD_CEILING_AMPLITUDE)
        val cycleSamples = sampleRate / 2 // 500ms period (250ms chirp + 250ms silence)
        val activeSamples = sampleRate / 4 // 250ms chirp
        val fadeSamples = (sampleRate * 0.015).toInt().coerceAtLeast(1) // 15ms smooth fade in/out

        val frames = buffer.size / 2
        for (f in 0 until frames) {
            val globalIdx = startFrameIndex + f
            val posInCycle = (globalIdx % cycleSamples).toInt()
            val sampleVal = if (posInCycle < activeSamples) {
                val t = posInCycle.toDouble() / activeSamples
                val env = when {
                    posInCycle < fadeSamples -> posInCycle.toFloat() / fadeSamples
                    posInCycle > activeSamples - fadeSamples -> (activeSamples - posInCycle).toFloat() / fadeSamples
                    else -> 1.0f
                }.coerceIn(0f, 1f)
                // Smooth 1800 Hz -> 3000 Hz chirp
                val phase = 2.0 * PI * (1800.0 + 600.0 * t) * (posInCycle.toDouble() / sampleRate)
                (safeAmp * env * sin(phase)).toFloat()
            } else {
                0.0f
            }

            buffer[f * 2] = if (channel == LocatorChannel.LEFT || channel == LocatorChannel.BOTH) sampleVal else 0.0f
            buffer[f * 2 + 1] = if (channel == LocatorChannel.RIGHT || channel == LocatorChannel.BOTH) sampleVal else 0.0f
        }
    }
}

/**
 * HORUS FIND MY BUDS (Acoustic Locator):
 * Sends a bounded, conservative-amplitude locating chirp through the phone's audio route.
 * Never sends undocumented GATT commands and auto-stops on route loss or 30s timeout.
 */
class AcousticLocatorEngine(private val context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val _state = MutableStateFlow(AcousticLocatorUiState())
    val state: StateFlow<AcousticLocatorUiState> = _state.asStateFlow()

    @Volatile private var running = false
    private var worker: Thread? = null
    private var focusRequest: AudioFocusRequest? = null

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            val previousRoute = _state.value.outputRoute
            refreshRoute()
            if (running && previousRoute == VerifiedOutputRoute.BLUETOOTH_AUDIO &&
                _state.value.outputRoute != VerifiedOutputRoute.BLUETOOTH_AUDIO
            ) {
                stop(reason = "Stopped automatically: Bluetooth audio route disconnected")
            }
        }

        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            refreshRoute()
        }
    }

    init {
        audioManager.registerAudioDeviceCallback(deviceCallback, null)
        refreshRoute()
    }

    fun selectChannel(channel: LocatorChannel) {
        _state.value = _state.value.copy(selectedChannel = channel)
    }

    fun refreshRoute(): VerifiedOutputRoute {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val bt = outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        val wired = outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        val speaker = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

        val (route, desc) = when {
            bt != null -> VerifiedOutputRoute.BLUETOOTH_AUDIO to "Available: Bluetooth Audio (${bt.productName})"
            wired != null -> VerifiedOutputRoute.WIRED_HEADSET to "Available: Wired Headset (${wired.productName})"
            speaker != null -> VerifiedOutputRoute.PHONE_SPEAKER to "Phone Speaker (Earbuds NOT active audio route)"
            else -> VerifiedOutputRoute.UNKNOWN to "Unknown output route"
        }
        _state.value = _state.value.copy(outputRoute = route, routeDescription = desc)
        return route
    }

    fun start(userConsented: Boolean) {
        if (!userConsented || running) return
        val route = refreshRoute()
        if (route != VerifiedOutputRoute.BLUETOOTH_AUDIO) {
            _state.value = _state.value.copy(
                lastStopReason = "Blocked: Bluetooth earbuds are not an available audio output ($route).",
            )
            return
        }

        val focusResult = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .build()
            focusRequest = req
            audioManager.requestAudioFocus(req)
        } else {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
        if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            _state.value = _state.value.copy(lastStopReason = "Blocked: Audio focus denied by system")
            return
        }

        running = true
        val sampleRate = 48000
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build(),
            )
            .setBufferSizeInBytes(max(minBuf, 4096 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        // Prefer Bluetooth output device explicitly when available
        val preferredBt = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        if (preferredBt != null) {
            track.preferredDevice = preferredBt
        }

        try {
            track.play()
        } catch (t: Throwable) {
            runCatching { track.release() }
            running = false
            _state.value = _state.value.copy(lastStopReason = t.message ?: "Failed to start audio track")
            return
        }

        // Verify ACTUAL routed device on AudioTrack (API 28+)
        val routed = track.routedDevice
        if (routed != null && routed.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
            running = false
            runCatching { track.stop(); track.release() }
            _state.value = _state.value.copy(
                outputRoute = VerifiedOutputRoute.PHONE_SPEAKER,
                routeDescription = "Routed to Phone Speaker (blocked)",
                lastStopReason = "Stopped: Android routed audio to Phone Speaker instead of Bluetooth",
            )
            return
        }
        if (routed != null) {
            _state.value = _state.value.copy(routeDescription = "Verified Routed Output: ${routed.productName}")
        }

        _state.value = _state.value.copy(
            isPlaying = true,
            remainingSeconds = AcousticLocatorGenerator.MAX_DURATION_SECONDS,
            lastStopReason = null,
        )

        worker = thread(start = true, name = "HorusAcousticLocatorThread") {
            val blockFrames = 512
            val pcm = FloatArray(blockFrames * 2)
            var frameIdx = 0L
            val maxFrames = sampleRate.toLong() * AcousticLocatorGenerator.MAX_DURATION_SECONDS
            try {
                while (running && frameIdx < maxFrames) {
                    val ch = _state.value.selectedChannel
                    AcousticLocatorGenerator.fillStereoChirpBlock(pcm, sampleRate, frameIdx, ch)
                    track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                    frameIdx += blockFrames
                    val rem = ((maxFrames - frameIdx) / sampleRate).toInt().coerceAtLeast(0)
                    _state.value = _state.value.copy(remainingSeconds = rem)
                }
            } finally {
                val reason = if (frameIdx >= maxFrames) "Auto-stopped after 30s safety limit" else _state.value.lastStopReason
                running = false
                runCatching { track.stop() }
                runCatching { track.release() }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                    focusRequest = null
                }
                _state.value = _state.value.copy(isPlaying = false, remainingSeconds = 0, lastStopReason = reason)
            }
        }
    }

    fun stop(reason: String = "Stopped by user") {
        running = false
        _state.value = _state.value.copy(lastStopReason = reason)
        worker?.join(500)
        worker = null
    }

    fun release() {
        stop("Released")
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
    }
}
