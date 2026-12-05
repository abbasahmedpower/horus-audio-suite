package com.horus.audiocompanion.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

enum class LocatorChannel { LEFT, RIGHT, BOTH }

enum class LocatorLifecycleState {
    IDLE,
    CHECKING_ROUTE,
    REQUESTING_FOCUS,
    STARTING,
    PLAYING,
    STOPPING,
    COMPLETED,
    BLOCKED,
    ERROR,
}

enum class LocatorMode {
    PLAY_THROUGH_EARBUDS,
    OFFICIAL_DEVICE_BEEP,
    LAST_SEEN_RADAR,
    PHONE_ALERT,
}

enum class HorusCapabilityState {
    SUPPORTED_VERIFIED,
    SUPPORTED_UNVERIFIED,
    UNAVAILABLE,
    NOT_SUPPORTED,
    NOT_TESTED,
    ERROR,
}

enum class VerifiedOutputRoute {
    BLUETOOTH_AUDIO,
    WIRED_HEADSET,
    PHONE_SPEAKER,
    UNKNOWN,
}

data class AcousticLocatorUiState(
    val lifecycleState: LocatorLifecycleState = LocatorLifecycleState.IDLE,
    val selectedMode: LocatorMode = LocatorMode.PLAY_THROUGH_EARBUDS,
    val officialDeviceBeepCapability: HorusCapabilityState = HorusCapabilityState.UNAVAILABLE,
    val isPlaying: Boolean = false,
    val selectedChannel: LocatorChannel = LocatorChannel.BOTH,
    val outputRoute: VerifiedOutputRoute = VerifiedOutputRoute.UNKNOWN,
    val routeDescription: String = "Route not checked",
    val channelSeparationVerified: Boolean = false,
    val remainingSeconds: Int = 0,
    val lastStopReason: String? = null,
)

/**
 * Pure deterministic state machine for Find My Buds lifecycle & release safety.
 */
class LocatorStateMachine {
    var state: LocatorLifecycleState = LocatorLifecycleState.IDLE
        private set
    var isReleased: Boolean = false
        private set

    fun canStart(): Boolean = !isReleased && state !in setOf(
        LocatorLifecycleState.CHECKING_ROUTE,
        LocatorLifecycleState.REQUESTING_FOCUS,
        LocatorLifecycleState.STARTING,
        LocatorLifecycleState.PLAYING,
        LocatorLifecycleState.STOPPING,
    )

    fun transition(next: LocatorLifecycleState): Boolean {
        if (isReleased && next != LocatorLifecycleState.IDLE && next != LocatorLifecycleState.STOPPING) {
            return false
        }
        state = next
        return true
    }

    fun markReleased() {
        isReleased = true
        state = LocatorLifecycleState.IDLE
    }
}

object AcousticLocatorGenerator {
    const val DEFAULT_AMPLITUDE = 0.22f
    const val HARD_CEILING_AMPLITUDE = 0.50f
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
        if (sampleRate <= 0 || buffer.size < 2) return
        val safeAmp = if (amplitude.isFinite()) amplitude.coerceIn(0.05f, HARD_CEILING_AMPLITUDE) else DEFAULT_AMPLITUDE
        val cycleSamples = max(16, sampleRate / 2) // 500ms period (250ms chirp + 250ms silence)
        val activeSamples = max(8, sampleRate / 4) // 250ms chirp
        val fadeSamples = (sampleRate * 0.020).toInt().coerceIn(1, activeSamples / 3) // 20ms smooth ramp in/out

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
                val phase = 2.0 * PI * (1800.0 + 600.0 * t) * (posInCycle.toDouble() / sampleRate)
                val raw = (safeAmp * env * sin(phase)).toFloat()
                if (raw.isFinite()) raw else 0.0f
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
 * - Explicit state machine (`LocatorStateMachine`) with serialized lifecycleLock.
 * - Verifies actual AudioTrack routedDevice via OnRoutingChangedListener + bounded timeout.
 * - Never sends undocumented GATT commands (`OFFICIAL_DEVICE_BEEP` defaults to UNAVAILABLE).
 */
class AcousticLocatorEngine(private val context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val _state = MutableStateFlow(AcousticLocatorUiState())
    val state: StateFlow<AcousticLocatorUiState> = _state.asStateFlow()

    private val lifecycleLock = Any()
    private val stateMachine = LocatorStateMachine()
    private val sessionGen = AtomicLong(0L)
    @Volatile private var activeCancelFlag: AtomicBoolean? = null
    @Volatile private var activeTrack: AudioTrack? = null
    private var worker: Thread? = null
    private var focusRequest: AudioFocusRequest? = null

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            val previousRoute = _state.value.outputRoute
            refreshRoute()
            if (_state.value.selectedMode == LocatorMode.PLAY_THROUGH_EARBUDS &&
                _state.value.isPlaying &&
                previousRoute == VerifiedOutputRoute.BLUETOOTH_AUDIO &&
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
        runCatching { audioManager.registerAudioDeviceCallback(deviceCallback, null) }
        refreshRoute()
    }

    fun selectChannel(channel: LocatorChannel) {
        _state.value = _state.value.copy(selectedChannel = channel)
    }

    fun selectMode(mode: LocatorMode) {
        synchronized(lifecycleLock) {
            if (_state.value.isPlaying) {
                stop("Mode changed")
            }
            _state.value = _state.value.copy(
                selectedMode = mode,
                lastStopReason = if (mode == LocatorMode.OFFICIAL_DEVICE_BEEP) {
                    "Official device beep is UNAVAILABLE for this device (no verified public protocol)."
                } else {
                    null
                },
            )
        }
    }

    fun refreshRoute(): VerifiedOutputRoute {
        val outputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull()
            ?: emptyArray()
        val bt = outputs.firstOrNull { isBluetoothOutput(it) }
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
        if (!userConsented) return
        synchronized(lifecycleLock) {
            if (!stateMachine.canStart()) return

            val mode = _state.value.selectedMode
            if (mode == LocatorMode.OFFICIAL_DEVICE_BEEP) {
                stateMachine.transition(LocatorLifecycleState.BLOCKED)
                _state.value = _state.value.copy(
                    lifecycleState = LocatorLifecycleState.BLOCKED,
                    lastStopReason = "Blocked: Official earbud buzzer command is UNAVAILABLE for this model.",
                )
                return
            }
            if (mode == LocatorMode.LAST_SEEN_RADAR) {
                stateMachine.transition(LocatorLifecycleState.BLOCKED)
                _state.value = _state.value.copy(
                    lifecycleState = LocatorLifecycleState.BLOCKED,
                    lastStopReason = "Last-Seen Radar uses BLE RSSI in Home/Scan; RSSI is approximate, not a distance meter.",
                )
                return
            }

            stateMachine.transition(LocatorLifecycleState.CHECKING_ROUTE)
            _state.value = _state.value.copy(lifecycleState = LocatorLifecycleState.CHECKING_ROUTE)

            val route = refreshRoute()
            if (mode == LocatorMode.PLAY_THROUGH_EARBUDS && route != VerifiedOutputRoute.BLUETOOTH_AUDIO) {
                stateMachine.transition(LocatorLifecycleState.BLOCKED)
                _state.value = _state.value.copy(
                    lifecycleState = LocatorLifecycleState.BLOCKED,
                    lastStopReason = "Blocked: Bluetooth earbuds are not an available audio output ($route).",
                )
                return
            }

            stateMachine.transition(LocatorLifecycleState.REQUESTING_FOCUS)
            _state.value = _state.value.copy(lifecycleState = LocatorLifecycleState.REQUESTING_FOCUS)

            val focusResult = requestTransientFocus()
            if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                stateMachine.transition(LocatorLifecycleState.BLOCKED)
                _state.value = _state.value.copy(
                    lifecycleState = LocatorLifecycleState.BLOCKED,
                    lastStopReason = "Blocked: Audio focus denied by system",
                )
                return
            }

            stateMachine.transition(LocatorLifecycleState.STARTING)
            _state.value = _state.value.copy(lifecycleState = LocatorLifecycleState.STARTING)

            val sampleRate = 48000
            var createdTrack: AudioTrack? = null
            var routingListener: AudioRouting.OnRoutingChangedListener? = null
            try {
                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate,
                    AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_FLOAT,
                )
                if (minBuf <= 0) {
                    throw IllegalStateException("AudioTrack.getMinBufferSize failed ($minBuf)")
                }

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
                createdTrack = track

                if (track.state != AudioTrack.STATE_INITIALIZED) {
                    throw IllegalStateException("AudioTrack failed to initialize (state=${track.state})")
                }

                if (mode == LocatorMode.PLAY_THROUGH_EARBUDS) {
                    val preferredBt = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                        .firstOrNull { isBluetoothOutput(it) }
                    if (preferredBt != null) {
                        track.preferredDevice = preferredBt
                    }
                }

                val routeLatch = CountDownLatch(1)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    val listener = AudioRouting.OnRoutingChangedListener {
                        routeLatch.countDown()
                    }
                    routingListener = listener
                    track.addOnRoutingChangedListener(listener, Handler(Looper.getMainLooper()))
                }

                track.play()

                if (mode == LocatorMode.PLAY_THROUGH_EARBUDS) {
                    if (track.routedDevice == null) {
                        routeLatch.await(350, TimeUnit.MILLISECONDS)
                    }
                    val routed = track.routedDevice
                    if (routed == null || !isBluetoothOutput(routed)) {
                        val routedDesc = routed?.productName?.toString() ?: "UNVERIFIED"
                        throw SecurityRouteException(
                            "ROUTE_UNVERIFIED: Audio routed to $routedDesc instead of Bluetooth earbuds",
                        )
                    }
                    _state.value = _state.value.copy(routeDescription = "Verified Routed Output: ${routed.productName}")
                }

                val myGen = sessionGen.incrementAndGet()
                val cancelFlag = AtomicBoolean(false)
                activeCancelFlag = cancelFlag
                activeTrack = track

                stateMachine.transition(LocatorLifecycleState.PLAYING)
                _state.value = _state.value.copy(
                    lifecycleState = LocatorLifecycleState.PLAYING,
                    isPlaying = true,
                    remainingSeconds = AcousticLocatorGenerator.MAX_DURATION_SECONDS,
                    lastStopReason = null,
                )

                worker = thread(start = true, name = "HorusAcousticLocatorThread-$myGen") {
                    val blockFrames = 512
                    val pcm = FloatArray(blockFrames * 2)
                    var frameIdx = 0L
                    val maxFrames = sampleRate.toLong() * AcousticLocatorGenerator.MAX_DURATION_SECONDS
                    var finalReason: String? = null
                    var endState = LocatorLifecycleState.COMPLETED
                    try {
                        while (!cancelFlag.get() && sessionGen.get() == myGen && frameIdx < maxFrames) {
                            val ch = _state.value.selectedChannel
                            AcousticLocatorGenerator.fillStereoChirpBlock(pcm, sampleRate, frameIdx, ch)
                            val written = track.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
                            if (written < 0) {
                                finalReason = "AudioTrack write error ($written)"
                                endState = LocatorLifecycleState.ERROR
                                break
                            }
                            frameIdx += blockFrames
                            val rem = ((maxFrames - frameIdx) / sampleRate).toInt().coerceAtLeast(0)
                            _state.value = _state.value.copy(remainingSeconds = rem)
                        }
                        if (finalReason == null && frameIdx >= maxFrames) {
                            finalReason = "Auto-stopped after ${AcousticLocatorGenerator.MAX_DURATION_SECONDS}s safety limit"
                        }
                    } catch (t: Throwable) {
                        finalReason = t.message ?: "Playback worker error"
                        endState = LocatorLifecycleState.ERROR
                    } finally {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                            routingListener?.let { runCatching { track.removeOnRoutingChangedListener(it) } }
                        }
                        runCatching { track.pause() }
                        runCatching { track.flush() }
                        runCatching { track.stop() }
                        runCatching { track.release() }
                        if (activeTrack === track) activeTrack = null
                        abandonFocus()
                        synchronized(lifecycleLock) {
                            if (sessionGen.get() == myGen) {
                                stateMachine.transition(endState)
                            }
                        }
                        _state.value = _state.value.copy(
                            lifecycleState = if (_state.value.lastStopReason != null && endState == LocatorLifecycleState.COMPLETED) {
                                LocatorLifecycleState.IDLE
                            } else {
                                endState
                            },
                            isPlaying = false,
                            remainingSeconds = 0,
                            lastStopReason = finalReason ?: _state.value.lastStopReason,
                        )
                    }
                }
            } catch (sec: SecurityRouteException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    routingListener?.let { l -> createdTrack?.let { t -> runCatching { t.removeOnRoutingChangedListener(l) } } }
                }
                createdTrack?.let { t ->
                    runCatching { t.pause(); t.flush(); t.stop(); t.release() }
                }
                abandonFocus()
                stateMachine.transition(LocatorLifecycleState.BLOCKED)
                _state.value = _state.value.copy(
                    lifecycleState = LocatorLifecycleState.BLOCKED,
                    isPlaying = false,
                    outputRoute = VerifiedOutputRoute.UNKNOWN,
                    routeDescription = "ROUTE_UNVERIFIED",
                    lastStopReason = sec.message,
                )
            } catch (t: Throwable) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    routingListener?.let { l -> createdTrack?.let { tr -> runCatching { tr.removeOnRoutingChangedListener(l) } } }
                }
                createdTrack?.let { tr ->
                    runCatching { tr.pause(); tr.flush(); tr.stop(); tr.release() }
                }
                abandonFocus()
                stateMachine.transition(LocatorLifecycleState.ERROR)
                _state.value = _state.value.copy(
                    lifecycleState = LocatorLifecycleState.ERROR,
                    isPlaying = false,
                    lastStopReason = t.message ?: "Failed to start audio track",
                )
            }
        }
    }

    fun stop(reason: String = "Stopped by user") {
        val w: Thread?
        synchronized(lifecycleLock) {
            stateMachine.transition(LocatorLifecycleState.STOPPING)
            sessionGen.incrementAndGet()
            activeCancelFlag?.set(true)
            activeTrack?.let { t ->
                runCatching { t.pause() }
                runCatching { t.flush() }
                runCatching { t.stop() }
            }
            w = worker
            worker = null
            _state.value = _state.value.copy(
                lifecycleState = LocatorLifecycleState.STOPPING,
                isPlaying = false,
                lastStopReason = reason,
            )
        }
        if (w != null && w !== Thread.currentThread()) {
            runCatching { w.join(600) }
        }
        synchronized(lifecycleLock) {
            if (!stateMachine.isReleased && stateMachine.state == LocatorLifecycleState.STOPPING) {
                stateMachine.transition(LocatorLifecycleState.IDLE)
                _state.value = _state.value.copy(lifecycleState = LocatorLifecycleState.IDLE)
            }
        }
    }

    fun release() {
        stop("Released")
        synchronized(lifecycleLock) {
            stateMachine.markReleased()
            runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        }
    }

    private fun requestTransientFocus(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .build()
            focusRequest = req
            return audioManager.requestAudioFocus(req)
        }
        @Suppress("DEPRECATION")
        return audioManager.requestAudioFocus(
            null,
            AudioManager.STREAM_MUSIC,
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
        )
    }

    private fun abandonFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            runCatching { audioManager.abandonAudioFocus(null) }
        }
    }

    private fun isBluetoothOutput(info: AudioDeviceInfo): Boolean =
        info.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            info.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                (info.type == AudioDeviceInfo.TYPE_BLE_HEADSET || info.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))

    private class SecurityRouteException(message: String) : Exception(message)
}
