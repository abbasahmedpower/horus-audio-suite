package com.horus.audiocompanion.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tanh

enum class TransparencyLatencyClass {
    UNVERIFIED,
    SOFTWARE_PIPELINE_CYCLE_ESTIMATE,
    HIGH_SOFTWARE_CYCLE,
    ROUTE_UNSUPPORTED,
}

data class TransparencyUiState(
    val isEnabled: Boolean = false,
    val isSuspendedForInterruption: Boolean = false,
    val isMuted: Boolean = false,
    val hasMicPermission: Boolean = false,
    val windFilterEnabled: Boolean = true,
    val gainDb: Float = 8.0f,
    val latencyClass: TransparencyLatencyClass = TransparencyLatencyClass.UNVERIFIED,
    val softwarePipelineMedianMs: Double = 0.0,
    val softwarePipelineP95Ms: Double = 0.0,
    val softwarePipelineP99Ms: Double = 0.0,
    val micToEarLatencyVerified: Boolean = false,
    val noiseSuppressorRequested: Boolean = false,
    val noiseSuppressorActive: Boolean = false,
    val aecRequested: Boolean = false,
    val aecActive: Boolean = false,
    val audioSourceUsed: String = "NONE",
    val underruns: Long = 0L,
    val overruns: Long = 0L,
    val refusalReason: String? = null,
    val statusMessage: String = "Experimental Transparency Monitor is OFF (NOT hardware ANC; mic-to-ear latency UNVERIFIED).",
)

/**
 * Bounded Single-Producer Single-Consumer (SPSC) lock-free ring buffer.
 * Enforces single producer (write) and single consumer (read) using monotonic 64-bit
 * AtomicLong indices so index arithmetic is wrap-safe and overflow-free.
 */
class SpscFloatRingBuffer(capacitySamples: Int) {
    private val capacity = capacitySamples.coerceAtLeast(256)
    private val data = FloatArray(capacity)
    private val readSeq = AtomicLong(0L)
    private val writeSeq = AtomicLong(0L)

    fun availableToRead(): Int = (writeSeq.get() - readSeq.get()).toInt().coerceIn(0, capacity)
    fun availableToWrite(): Int = capacity - availableToRead()

    fun write(src: FloatArray, count: Int): Int {
        val safeCount = count.coerceIn(0, src.size)
        val r = readSeq.get()
        val w = writeSeq.get()
        val free = (capacity - (w - r)).toInt().coerceAtLeast(0)
        val toWrite = min(safeCount, free)
        for (i in 0 until toWrite) {
            data[((w + i) % capacity).toInt()] = src[i]
        }
        writeSeq.lazySet(w + toWrite)
        return toWrite
    }

    fun read(dst: FloatArray, count: Int): Int {
        val safeCount = count.coerceIn(0, dst.size)
        val w = writeSeq.get()
        val r = readSeq.get()
        val avail = (w - r).toInt().coerceIn(0, capacity)
        val toRead = min(safeCount, avail)
        for (i in 0 until toRead) {
            dst[i] = data[((r + i) % capacity).toInt()]
        }
        readSeq.lazySet(r + toRead)
        return toRead
    }

    fun clear() {
        readSeq.set(0L)
        writeSeq.set(0L)
    }
}

class OnePoleHighPassFilter(cutoffHz: Double, sampleRate: Int) {
    private val alpha: Float
    private var prevIn = 0f
    private var prevOut = 0f

    init {
        val dt = 1.0 / sampleRate.coerceAtLeast(8000)
        val rc = 1.0 / (2.0 * PI * cutoffHz.coerceIn(20.0, 500.0))
        alpha = (rc / (rc + dt)).toFloat()
    }

    fun processInPlace(buf: FloatArray, count: Int) {
        for (i in 0 until count) {
            val x = if (buf[i].isFinite()) buf[i] else 0f
            val y = alpha * (prevOut + x - prevIn)
            prevIn = x
            prevOut = y
            buf[i] = y
        }
    }
}

object TransparencyLatencyStats {
    fun summarizeArray(samplesMs: DoubleArray, count: Int): Triple<Double, Double, Double> {
        val n = count.coerceIn(0, samplesMs.size)
        if (n == 0) return Triple(0.0, 0.0, 0.0)
        val copy = samplesMs.copyOf(n)
        copy.sort()
        fun pct(p: Double): Double {
            val idx = ((n - 1) * p).toInt().coerceIn(0, n - 1)
            return copy[idx]
        }
        return Triple(pct(0.50), pct(0.95), pct(0.99))
    }

    fun classifySoftwareCycle(medianMs: Double): TransparencyLatencyClass = when {
        medianMs <= 0.0 -> TransparencyLatencyClass.UNVERIFIED
        medianMs <= 45.0 -> TransparencyLatencyClass.SOFTWARE_PIPELINE_CYCLE_ESTIMATE
        else -> TransparencyLatencyClass.HIGH_SOFTWARE_CYCLE
    }
}

/**
 * Zero-allocation anti-howl feedback detector + soft -1.0 dBTP output limiter for Transparency Monitor.
 * Pure Kotlin/JVM-testable with no Android Context dependencies.
 */
class TransparencyAntiHowlLimiter(
    private val ceilingLinear: Float = 0.89125f, // -1.0 dBTP
    private val howlThresholdRms: Float = 0.28f,
    private val minDuckGain: Float = 0.20f,
) {
    private var envSq = 0.0f
    private var duckGain = 1.0f

    fun currentDuckGain(): Float = duckGain

    fun reset() {
        envSq = 0.0f
        duckGain = 1.0f
    }

    fun processBlockInPlace(buffer: FloatArray, count: Int) {
        val n = count.coerceIn(0, buffer.size)
        if (n == 0) return
        var sumSq = 0.0f
        for (i in 0 until n) {
            val s = if (buffer[i].isFinite()) buffer[i] else 0.0f
            sumSq += s * s
            buffer[i] = s
        }
        val blockRmsSq = sumSq / n
        envSq = 0.85f * envSq + 0.15f * blockRmsSq
        val rms = sqrt(envSq)
        val targetDuck = if (rms > howlThresholdRms) {
            (howlThresholdRms / rms).coerceIn(minDuckGain, 1.0f)
        } else {
            1.0f
        }
        val coeff = if (targetDuck < duckGain) 0.30f else 0.04f
        duckGain += (targetDuck - duckGain) * coeff
        for (i in 0 until n) {
            val scaled = buffer[i] * duckGain
            val limited = if (abs(scaled) > ceilingLinear * 0.85f) {
                (tanh((scaled / ceilingLinear).toDouble()) * ceilingLinear).toFloat()
            } else {
                scaled
            }
            buffer[i] = limited.coerceIn(-ceilingLinear, ceilingLinear)
        }
    }
}

internal interface TransparencyPipeline {
    val audioSourceUsed: String
    fun startOnAudioThread()
    fun readBlocking(dst: FloatArray, count: Int): Int
    fun writeBlocking(src: FloatArray, offset: Int, count: Int): Int
    fun stopStreams()
    fun release()
}

internal interface TransparencyEnvironment {
    fun hasMicPermission(): Boolean
    fun connectedHeadsetLabel(): String?
    fun getAudioMode(): Int
    fun registerRouteRemovedCallback(onHeadsetRemoved: () -> Unit)
    fun unregisterRouteRemovedCallback()
    fun acquireAudioFocus(listener: AudioManager.OnAudioFocusChangeListener)
    fun releaseAudioFocus()
    fun createPipeline(sampleRate: Int, noiseSuppressorEnabled: Boolean, aecEnabled: Boolean): TransparencyPipeline
}

private class AndroidTransparencyPipeline(
    private val record: AudioRecord,
    private val track: AudioTrack,
    override val audioSourceUsed: String,
    var noiseSuppressorRequested: Boolean = false,
    var aecRequested: Boolean = false,
) : TransparencyPipeline {
    private val released = AtomicBoolean(false)
    private var noiseSuppressor: NoiseSuppressor? = null
    private var acousticEchoCanceler: AcousticEchoCanceler? = null
    @Volatile private var noiseSuppressorActive = false
    @Volatile private var aecActive = false
    private val effectsLock = Any()
    private companion object {
        const val TAG = "HorusTransparency"
    }

    fun isNoiseSuppressorActive(): Boolean = noiseSuppressorActive
    fun isAecActive(): Boolean = aecActive

    fun setNoiseSuppressorEnabled(enabled: Boolean) {
        synchronized(effectsLock) {
            noiseSuppressorRequested = enabled
            if (enabled && noiseSuppressor == null && NoiseSuppressor.isAvailable()) {
                val sessionId = record.audioSessionId
                try {
                    val ns = NoiseSuppressor.create(sessionId)
                    if (ns != null) {
                        val status = ns.setEnabled(true)
                        if (status == android.media.audiofx.AudioEffect.SUCCESS && ns.enabled) {
                            noiseSuppressor = ns
                            noiseSuppressorActive = true
                            runCatching { Log.i(TAG, "NoiseSuppressor attached to session $sessionId, enabled=true") }
                        } else {
                            runCatching { ns.release() }
                            runCatching { Log.w(TAG, "NoiseSuppressor enable failed (status=$status, enabled=${ns.enabled}), released") }
                        }
                    } else {
                        runCatching { Log.w(TAG, "NoiseSuppressor.create returned null for session $sessionId") }
                    }
                } catch (t: Throwable) {
                    runCatching { Log.w(TAG, "NoiseSuppressor attach failed: ${t.message}", t) }
                }
            } else if (!enabled && noiseSuppressor != null) {
                runCatching { noiseSuppressor?.enabled = false }
                runCatching { noiseSuppressor?.release() }
                noiseSuppressor = null
                noiseSuppressorActive = false
                runCatching { Log.i(TAG, "NoiseSuppressor released") }
            } else if (enabled) {
                runCatching { Log.w(TAG, "NoiseSuppressor requested but not available") }
            }
        }
    }

    fun setAcousticEchoCancelerEnabled(enabled: Boolean) {
        synchronized(effectsLock) {
            aecRequested = enabled
            if (enabled && acousticEchoCanceler == null && AcousticEchoCanceler.isAvailable()) {
                val sessionId = record.audioSessionId
                try {
                    val aec = AcousticEchoCanceler.create(sessionId)
                    if (aec != null) {
                        val status = aec.setEnabled(true)
                        if (status == android.media.audiofx.AudioEffect.SUCCESS && aec.enabled) {
                            acousticEchoCanceler = aec
                            aecActive = true
                            runCatching { Log.i(TAG, "AcousticEchoCanceler attached to session $sessionId, enabled=true") }
                        } else {
                            runCatching { aec.release() }
                            runCatching { Log.w(TAG, "AcousticEchoCanceler enable failed (status=$status, enabled=${aec.enabled}), released") }
                        }
                    } else {
                        runCatching { Log.w(TAG, "AcousticEchoCanceler.create returned null for session $sessionId") }
                    }
                } catch (t: Throwable) {
                    runCatching { Log.w(TAG, "AcousticEchoCanceler attach failed: ${t.message}", t) }
                }
            } else if (!enabled && acousticEchoCanceler != null) {
                runCatching { acousticEchoCanceler?.enabled = false }
                runCatching { acousticEchoCanceler?.release() }
                acousticEchoCanceler = null
                aecActive = false
                runCatching { Log.i(TAG, "AcousticEchoCanceler released") }
            } else if (enabled) {
                runCatching { Log.w(TAG, "AcousticEchoCanceler requested but not available") }
            }
        }
    }

    private fun attachEffectsOnStart() {
        synchronized(effectsLock) {
            val sessionId = record.audioSessionId
            if (noiseSuppressorRequested && NoiseSuppressor.isAvailable()) {
                try {
                    val ns = NoiseSuppressor.create(sessionId)
                    if (ns != null) {
                        val status = ns.setEnabled(true)
                        if (status == android.media.audiofx.AudioEffect.SUCCESS && ns.enabled) {
                            noiseSuppressor = ns
                            noiseSuppressorActive = true
                            runCatching { Log.i(TAG, "NoiseSuppressor attached to session $sessionId, enabled=true") }
                        } else {
                            runCatching { ns.release() }
                            runCatching { Log.w(TAG, "NoiseSuppressor enable failed (status=$status, enabled=${ns.enabled}), released") }
                        }
                    } else {
                        runCatching { Log.w(TAG, "NoiseSuppressor.create returned null for session $sessionId") }
                    }
                } catch (t: Throwable) {
                    runCatching { Log.w(TAG, "NoiseSuppressor attach failed: ${t.message}", t) }
                }
            } else if (noiseSuppressorRequested) {
                runCatching { Log.w(TAG, "NoiseSuppressor requested but not available") }
            }
            if (aecRequested && AcousticEchoCanceler.isAvailable()) {
                try {
                    val aec = AcousticEchoCanceler.create(sessionId)
                    if (aec != null) {
                        val status = aec.setEnabled(true)
                        if (status == android.media.audiofx.AudioEffect.SUCCESS && aec.enabled) {
                            acousticEchoCanceler = aec
                            aecActive = true
                            runCatching { Log.i(TAG, "AcousticEchoCanceler attached to session $sessionId, enabled=true") }
                        } else {
                            runCatching { aec.release() }
                            runCatching { Log.w(TAG, "AcousticEchoCanceler enable failed (status=$status, enabled=${aec.enabled}), released") }
                        }
                    } else {
                        runCatching { Log.w(TAG, "AcousticEchoCanceler.create returned null for session $sessionId") }
                    }
                } catch (t: Throwable) {
                    runCatching { Log.w(TAG, "AcousticEchoCanceler attach failed: ${t.message}", t) }
                }
            } else if (aecRequested) {
                runCatching { Log.w(TAG, "AcousticEchoCanceler requested but not available") }
            }
        }
    }

    override fun startOnAudioThread() {
        track.play()
        record.startRecording()
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            throw IllegalStateException("${TransparencyMonitorEngine.REFUSAL_AUDIORECORD_INIT_FAILED}: recordingState=${record.recordingState}")
        }
        attachEffectsOnStart()
    }

    override fun readBlocking(dst: FloatArray, count: Int): Int =
        record.read(dst, 0, count, AudioRecord.READ_BLOCKING)

    override fun writeBlocking(src: FloatArray, offset: Int, count: Int): Int =
        track.write(src, offset, count, AudioTrack.WRITE_BLOCKING)

    override fun stopStreams() {
        runCatching { record.stop() }
        runCatching { track.pause(); track.flush(); track.stop() }
    }

    override fun release() {
        if (!released.compareAndSet(false, true)) return
        synchronized(effectsLock) {
            runCatching { noiseSuppressor?.enabled = false }
            runCatching { noiseSuppressor?.release() }
            noiseSuppressor = null
            noiseSuppressorActive = false
            runCatching { acousticEchoCanceler?.enabled = false }
            runCatching { acousticEchoCanceler?.release() }
            acousticEchoCanceler = null
            aecActive = false
        }
        runCatching { record.stop() }
        runCatching { record.release() }
        runCatching { track.pause(); track.flush(); track.stop() }
        runCatching { track.release() }
    }
}

private class AndroidTransparencyEnvironment(
    private val context: Context,
) : TransparencyEnvironment {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var deviceCallback: AudioDeviceCallback? = null
    private var focusRequest: AudioFocusRequest? = null

    private fun isHeadsetOutputDevice(device: AudioDeviceInfo): Boolean =
        device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            device.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            device.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && device.type == AudioDeviceInfo.TYPE_BLE_HEADSET)

    private fun findConnectedHeadsetDevice(): AudioDeviceInfo? {
        val outputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return null
        return outputs.firstOrNull(::isHeadsetOutputDevice)
    }

    private fun findBuiltInPhoneMic(): AudioDeviceInfo? {
        val inputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS) }.getOrNull() ?: return null
        return inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
    }

    /** Keep A2DP/media path: never leave SCO / communication-device hijacking ambient into HFP. */
    private fun ensureMediaRouteNotInCallMode() {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            }
        }
        runCatching {
            if (audioManager.isBluetoothScoOn) {
                audioManager.stopBluetoothSco()
                audioManager.isBluetoothScoOn = false
            }
        }
        runCatching {
            if (audioManager.mode != AudioManager.MODE_NORMAL) {
                audioManager.mode = AudioManager.MODE_NORMAL
            }
        }
    }

    override fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    override fun connectedHeadsetLabel(): String? {
        findConnectedHeadsetDevice()?.let { dev ->
            return dev.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Headset"
        }
        // OEM quirk fallback: A2DP/wired may be active even if getDevices briefly omits the type.
        @Suppress("DEPRECATION")
        if (runCatching { audioManager.isBluetoothA2dpOn }.getOrDefault(false)) {
            return "Bluetooth A2DP"
        }
        @Suppress("DEPRECATION")
        if (runCatching { audioManager.isWiredHeadsetOn }.getOrDefault(false)) {
            return "Wired Headset"
        }
        return null
    }

    override fun getAudioMode(): Int =
        runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)

    override fun registerRouteRemovedCallback(onHeadsetRemoved: () -> Unit) {
        if (deviceCallback != null) return
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                if (findConnectedHeadsetDevice() == null) {
                    onHeadsetRemoved()
                }
            }
        }
        deviceCallback = cb
        runCatching { audioManager.registerAudioDeviceCallback(cb, null) }
    }

    override fun unregisterRouteRemovedCallback() {
        val cb = deviceCallback ?: return
        deviceCallback = null
        runCatching { audioManager.unregisterAudioDeviceCallback(cb) }
    }

    override fun acquireAudioFocus(listener: AudioManager.OnAudioFocusChangeListener) {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            .setOnAudioFocusChangeListener(listener)
            .setWillPauseWhenDucked(false)
            .build()
        focusRequest = req
        runCatching { audioManager.requestAudioFocus(req) }
    }

    override fun releaseAudioFocus() {
        focusRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
        focusRequest = null
    }

    override fun createPipeline(sampleRate: Int, noiseSuppressorEnabled: Boolean, aecEnabled: Boolean): TransparencyPipeline {
        ensureMediaRouteNotInCallMode()
        val headsetOut = findConnectedHeadsetDevice()
        if (headsetOut == null && connectedHeadsetLabel() == null) {
            throw IllegalStateException(TransparencyMonitorEngine.REFUSAL_NO_HEADSET_CONNECTED)
        }
        val builtInMic = findBuiltInPhoneMic()

        val minIn = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val minOut = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        if (minIn <= 0 || minOut <= 0) {
            throw IllegalStateException("${TransparencyMonitorEngine.REFUSAL_AUDIORECORD_INIT_FAILED} (buffer $minIn/$minOut)")
        }

        // Prefer MIC for clear ambient gain on Xiaomi/MediaTek HAL; fall back to UNPROCESSED.
        // NEVER VOICE_COMMUNICATION (hijacks Bluetooth A2DP into HFP call mode).
        val candidates = buildList {
            add(MediaRecorder.AudioSource.MIC to "MIC")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                add(MediaRecorder.AudioSource.UNPROCESSED to "UNPROCESSED")
            }
        }
        var rec: AudioRecord? = null
        var sourceLabel = "NONE"
        var lastError: Throwable? = null
        val recBufBytes = max(minIn, 2048 * 4)
        for ((src, label) in candidates) {
            try {
                val r = AudioRecord.Builder()
                    .setAudioSource(src)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(recBufBytes)
                    .build()
                if (r.state == AudioRecord.STATE_INITIALIZED) {
                    if (builtInMic != null) {
                        val routed = runCatching { r.setPreferredDevice(builtInMic) }.getOrDefault(false)
                        if (!routed) {
                            runCatching { Log.w(TAG, "preferredDevice builtin mic rejected; continuing with default input") }
                        }
                    }
                    rec = r
                    sourceLabel = label
                    break
                }
                runCatching { r.release() }
            } catch (t: Throwable) {
                lastError = t
            }
        }
        val createdRec = rec ?: throw IllegalStateException(
            "${TransparencyMonitorEngine.REFUSAL_AUDIORECORD_INIT_FAILED}: ${lastError?.message ?: "state uninitialized"}",
        )

        // On Bluetooth A2DP/BLE, PERFORMANCE_MODE_LOW_LATENCY causes AudioFlinger to shrink frameCount
        // below a single mic HAL DMA burst (measured 975 frames -> 29,099 underruns on HyperOS).
        // Use LOW_LATENCY only on wired/USB headset outputs; use standard jitter-safe buffering on wireless.
        val useLowLatency = TransparencyMonitorEngine.shouldUseLowLatencyTrack(
            outputDeviceType = headsetOut?.type,
        )
        val trkBufBytes = if (useLowLatency) max(minOut, 1024 * 4) else max(minOut, 4096 * 4)
        val trk = if (useLowLatency) {
            try {
                buildAudioTrack(sampleRate, trkBufBytes, lowLatency = true).also {
                    if (it.state != AudioTrack.STATE_INITIALIZED) {
                        runCatching { it.release() }
                        throw IllegalStateException("AudioTrack low-latency state=${it.state}")
                    }
                }
            } catch (_: Throwable) {
                runCatching { buildAudioTrack(sampleRate, trkBufBytes, lowLatency = false) }
                    .getOrElse { err ->
                        runCatching { createdRec.release() }
                        throw IllegalStateException("AudioTrack init failed: ${err.message}", err)
                    }
            }
        } else {
            runCatching { buildAudioTrack(sampleRate, trkBufBytes, lowLatency = false) }
                .getOrElse { err ->
                    runCatching { createdRec.release() }
                    throw IllegalStateException("AudioTrack init failed: ${err.message}", err)
                }
        }
        if (trk.state != AudioTrack.STATE_INITIALIZED) {
            runCatching { createdRec.release() }
            runCatching { trk.release() }
            throw IllegalStateException("AudioTrack init failed (state=${trk.state})")
        }
        if (headsetOut != null) {
            runCatching { trk.setPreferredDevice(headsetOut) }
        }
        runCatching {
            Log.i(
                TAG,
                "Pipeline initialized: source=$sourceLabel sr=$sampleRate lowLatency=$useLowLatency " +
                    "minIn=$minIn minOut=$minOut trkBufBytes=$trkBufBytes " +
                    "inMic=${builtInMic?.productName ?: "default"} outHeadset=${headsetOut?.productName ?: connectedHeadsetLabel()}",
            )
        }
        return AndroidTransparencyPipeline(createdRec, trk, sourceLabel)
    }

    private fun buildAudioTrack(sampleRate: Int, bufferSizeBytes: Int, lowLatency: Boolean): AudioTrack {
        val builder = AudioTrack.Builder()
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
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(bufferSizeBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
        if (lowLatency && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }
        return builder.build()
    }

    companion object {
        private const val TAG = "HorusTransparency"
    }
}

/**
 * Opt-in Experimental Transparency Monitor.
 * Routes phone microphone -> 120 Hz wind high-pass -> preamp (0..+20 dB, default +8 dB) + anti-howl -1.0 dBTP limiter -> connected headset output.
 * Explicitly NOT hardware earbud ANC; mic-to-ear latency remains UNVERIFIED without physical loopback.
 */
class TransparencyMonitorEngine internal constructor(
    private val env: TransparencyEnvironment,
) {
    constructor(context: Context) : this(AndroidTransparencyEnvironment(context))

    companion object {
        private const val TAG = "HorusTransparency"
        const val DEFAULT_GAIN_DB = 8.0f
        const val MIN_GAIN_DB = 0.0f
        const val MAX_GAIN_DB = 20.0f
        const val REFUSAL_MIC_PERMISSION_DENIED = "Microphone permission denied"
        const val REFUSAL_NO_HEADSET_CONNECTED = "Connect headphones/earbuds first to prevent speaker feedback"
        const val REFUSAL_AUDIORECORD_INIT_FAILED = "AudioRecord init failed"

        /**
         * Wired/USB headsets benefit from PERFORMANCE_MODE_LOW_LATENCY.
         * Bluetooth A2DP/BLE routes suffer severe AudioFlinger frameCount shrinkage & underruns
         * when LOW_LATENCY is requested, so they must use standard jitter-safe buffering.
         */
        fun shouldUseLowLatencyTrack(outputDeviceType: Int?): Boolean =
            outputDeviceType == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                outputDeviceType == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                outputDeviceType == AudioDeviceInfo.TYPE_USB_HEADSET
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateLock = Any()
    private val _state = MutableStateFlow(
        TransparencyUiState(
            hasMicPermission = env.hasMicPermission(),
            gainDb = DEFAULT_GAIN_DB,
        ),
    )
    val state: StateFlow<TransparencyUiState> = _state.asStateFlow()

    private val lock = Any()
    private val sessionGen = AtomicLong(0L)
    @Volatile private var userWantsActive = false
    @Volatile private var focusDuckFactor = 1.0f
    @Volatile private var cancelFlag: AtomicBoolean? = null
    @Volatile private var activePipeline: TransparencyPipeline? = null
    @Volatile private var worker: Thread? = null
    private var recoveryJob: Job? = null

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                focusDuckFactor = 0.0f
                if (userWantsActive && _state.value.isEnabled) {
                    suspendForInterruptionAndScheduleRecovery("Paused for phone call / transient audio focus loss — will auto-recover")
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                focusDuckFactor = 0.0f
                if (userWantsActive && (_state.value.isEnabled || _state.value.isSuspendedForInterruption)) {
                    stop("Transparency Monitor paused: another app claimed audio focus")
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                focusDuckFactor = 0.25f
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                focusDuckFactor = 1.0f
                if (userWantsActive && !_state.value.isEnabled) {
                    scheduleAutoRecovery("Audio focus restored", immediate = true)
                }
            }
        }
    }

    fun hasMicPermission(): Boolean = env.hasMicPermission()

    fun refreshPermission() {
        val granted = env.hasMicPermission()
        _state.value = _state.value.copy(
            hasMicPermission = granted,
            refusalReason = if (granted && _state.value.refusalReason == REFUSAL_MIC_PERMISSION_DENIED) null else _state.value.refusalReason,
        )
        if (!granted && (_state.value.isEnabled || _state.value.isSuspendedForInterruption)) {
            stop(REFUSAL_MIC_PERMISSION_DENIED)
        }
    }

    fun reportMicPermissionDenied() {
        userWantsActive = false
        recoveryJob?.cancel()
        recoveryJob = null
        _state.value = _state.value.copy(
            hasMicPermission = false,
            isEnabled = false,
            isSuspendedForInterruption = false,
            refusalReason = REFUSAL_MIC_PERMISSION_DENIED,
            statusMessage = REFUSAL_MIC_PERMISSION_DENIED,
        )
    }

    /** Surface a concrete start refusal on the card (never fail silently). */
    fun reportStartRefused(reason: String) {
        userWantsActive = false
        recoveryJob?.cancel()
        recoveryJob = null
        val text = reason.ifBlank { REFUSAL_AUDIORECORD_INIT_FAILED }
        _state.value = _state.value.copy(
            hasMicPermission = env.hasMicPermission(),
            isEnabled = false,
            isSuspendedForInterruption = false,
            refusalReason = text,
            statusMessage = text,
        )
        runCatching { Log.w(TAG, "Start refused (explicit): $text") }
    }

    fun setMuted(muted: Boolean) {
        _state.value = _state.value.copy(isMuted = muted)
    }

    fun setWindFilterEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(windFilterEnabled = enabled)
    }

    fun setGainDb(gainDb: Float) {
        if (gainDb.isFinite()) {
            _state.value = _state.value.copy(gainDb = gainDb.coerceIn(MIN_GAIN_DB, MAX_GAIN_DB))
        }
    }

    fun setNoiseSuppressorEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(noiseSuppressorRequested = enabled)
        // If running, request pipeline to update effect state
        activePipeline?.let { pipeline ->
            if (pipeline is AndroidTransparencyPipeline) {
                pipeline.setNoiseSuppressorEnabled(enabled)
            }
        }
    }

    fun setAcousticEchoCancelerEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(aecRequested = enabled)
        // If running, request pipeline to update effect state
        activePipeline?.let { pipeline ->
            if (pipeline is AndroidTransparencyPipeline) {
                pipeline.setAcousticEchoCancelerEnabled(enabled)
            }
        }
    }

    fun start(userConsented: Boolean) {
        if (!userConsented) return
        userWantsActive = true
        recoveryJob?.cancel()
        startInternal(isAutoRecovery = false)
    }

    private fun startInternal(isAutoRecovery: Boolean) {
        synchronized(lock) {
            if (_state.value.isEnabled) return
            if (!userWantsActive) return
            if (!env.hasMicPermission()) {
                userWantsActive = false
                _state.value = _state.value.copy(
                    hasMicPermission = false,
                    isEnabled = false,
                    isSuspendedForInterruption = false,
                    refusalReason = REFUSAL_MIC_PERMISSION_DENIED,
                    statusMessage = REFUSAL_MIC_PERMISSION_DENIED,
                )
                runCatching { Log.w(TAG, "Start refused: $REFUSAL_MIC_PERMISSION_DENIED") }
                return
            }
            val headsetName = env.connectedHeadsetLabel()
            if (headsetName == null) {
                userWantsActive = false
                _state.value = _state.value.copy(
                    hasMicPermission = true,
                    isEnabled = false,
                    isSuspendedForInterruption = false,
                    latencyClass = TransparencyLatencyClass.ROUTE_UNSUPPORTED,
                    refusalReason = REFUSAL_NO_HEADSET_CONNECTED,
                    statusMessage = REFUSAL_NO_HEADSET_CONNECTED,
                )
                runCatching { Log.w(TAG, "Start refused: $REFUSAL_NO_HEADSET_CONNECTED") }
                return
            }

            val sr = 48_000
            var pipeline: TransparencyPipeline? = null
            try {
                val nsReq = _state.value.noiseSuppressorRequested
                val aecReq = _state.value.aecRequested
                pipeline = env.createPipeline(sr, nsReq, aecReq)
                activePipeline = pipeline
                if (pipeline is AndroidTransparencyPipeline) {
                    pipeline.noiseSuppressorRequested = nsReq
                    pipeline.aecRequested = aecReq
                }
                val myGen = sessionGen.incrementAndGet()
                val flag = AtomicBoolean(false)
                cancelFlag = flag
                val startupLatch = CountDownLatch(1)
                val startupError = AtomicReference<Throwable?>(null)
                val workerAlive = AtomicBoolean(true)

                focusDuckFactor = 1.0f
                val threadRef = thread(start = true, name = "HorusTransparencyThread-$myGen") {
                    val block = 480 // 10 ms @ 48 kHz (even divisor of 960-sample HAL burst)
                    val inBuf = FloatArray(block)
                    val outBuf = FloatArray(block)
                    val ring = SpscFloatRingBuffer(block * 8)
                    val hpf = OnePoleHighPassFilter(cutoffHz = 120.0, sampleRate = sr)
                    val antiHowlLimiter = TransparencyAntiHowlLimiter()
                    val writer = PcmOutputWriter(channels = 1)
                    val cycleRing = DoubleArray(64)
                    var cycleWriteIdx = 0
                    var cycleCount = 0
                    var underruns = 0L
                    var overruns = 0L
                    var ramp = 0.0f
                    var lastPublishMs = 0L
                    var interrupted = false
                    try {
                        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
                        pipeline.startOnAudioThread()
                        // Prime AudioTrack with 10 ms silence so the first HAL pull never underruns
                        // while AudioRecord waits for its initial 20 ms DMA capture burst.
                        runCatching { pipeline.writeBlocking(outBuf, 0, block) }
                        startupLatch.countDown()
                        while (!flag.get() && sessionGen.get() == myGen) {
                            val t0 = System.nanoTime()
                            val read = pipeline.readBlocking(inBuf, block)
                            if (read <= 0) {
                                interrupted = true
                                break
                            }

                            if (_state.value.windFilterEnabled) {
                                hpf.processInPlace(inBuf, read)
                            }
                            val writtenRing = ring.write(inBuf, read)
                            if (writtenRing < read) overruns++

                            val popped = ring.read(outBuf, block)
                            if (popped < block) underruns++

                            val gainLinear = if (_state.value.isMuted) {
                                0.0f
                            } else {
                                10.0.pow(_state.value.gainDb / 20.0).toFloat() * focusDuckFactor
                            }
                            for (i in 0 until popped) {
                                ramp = (ramp + 0.01f).coerceAtMost(1.0f)
                                outBuf[i] = outBuf[i] * gainLinear * ramp
                            }
                            antiHowlLimiter.processBlockInPlace(outBuf, popped)
                            if (popped > 0) {
                                val writeRes = writer.writeAll(
                                    sink = { b, off, cnt -> pipeline.writeBlocking(b, off, cnt) },
                                    buffer = outBuf,
                                    sampleCount = popped,
                                    cancelFlag = flag,
                                )
                                if (writeRes is PcmWriteOutcome.Failed) {
                                    interrupted = true
                                    break
                                }
                            }
                            val dtMs = (System.nanoTime() - t0) / 1_000_000.0
                            cycleRing[cycleWriteIdx] = dtMs
                            cycleWriteIdx = (cycleWriteIdx + 1) % cycleRing.size
                            if (cycleCount < cycleRing.size) cycleCount++

                            val nowMs = System.currentTimeMillis()
                            if (nowMs - lastPublishMs >= 250L && cycleCount >= 8) {
                                lastPublishMs = nowMs
                                val (med, p95, p99) = TransparencyLatencyStats.summarizeArray(cycleRing, cycleCount)
                                _state.value = _state.value.copy(
                                    softwarePipelineMedianMs = med,
                                    softwarePipelineP95Ms = p95,
                                    softwarePipelineP99Ms = p99,
                                    latencyClass = TransparencyLatencyStats.classifySoftwareCycle(med),
                                    underruns = underruns,
                                    overruns = overruns,
                                )
                            }
                        }
                    } catch (t: Throwable) {
                        startupError.set(t)
                        startupLatch.countDown()
                        interrupted = true
                    } finally {
                        workerAlive.set(false)
                        env.unregisterRouteRemovedCallback()
                        pipeline.release()
                        if (activePipeline === pipeline) activePipeline = null
                        if (sessionGen.get() == myGen) {
                            synchronized(stateLock) {
                                _state.value = _state.value.copy(isEnabled = false)
                            }
                            if (interrupted && userWantsActive && startupError.get() == null) {
                                scheduleAutoRecovery("Mic stream interrupted — waiting to auto-recover", immediate = false)
                            }
                        }
                    }
                }
                worker = threadRef

                val startedInTime = startupLatch.await(1500L, TimeUnit.MILLISECONDS)
                val err = startupError.get()
                if (!startedInTime || err != null) {
                    sessionGen.incrementAndGet()
                    flag.set(true)
                    pipeline.stopStreams()
                    runCatching { threadRef.join(400L) }
                    pipeline.release()
                    if (activePipeline === pipeline) activePipeline = null
                    if (worker === threadRef) worker = null
                    val msg = err?.message?.takeIf { it.isNotBlank() } ?: REFUSAL_AUDIORECORD_INIT_FAILED
                    val failureText = if (msg.startsWith(REFUSAL_AUDIORECORD_INIT_FAILED)) msg else "$REFUSAL_AUDIORECORD_INIT_FAILED: $msg"
                    if (!isAutoRecovery) userWantsActive = false
                    _state.value = _state.value.copy(
                        hasMicPermission = true,
                        isEnabled = false,
                        isSuspendedForInterruption = false,
                        refusalReason = failureText,
                        statusMessage = failureText,
                    )
                    runCatching { Log.e(TAG, "Start failed on audio thread: $failureText", err) }
                    return
                }

                env.acquireAudioFocus(focusChangeListener)
                env.registerRouteRemovedCallback {
                    stop("Headset disconnected — Transparency Monitor stopped for feedback safety")
                }

                val activated = synchronized(stateLock) {
                    if (!workerAlive.get() || sessionGen.get() != myGen) {
                        false
                    } else {
                        val nsActive = if (pipeline is AndroidTransparencyPipeline) pipeline.isNoiseSuppressorActive() else false
                        val aecActive = if (pipeline is AndroidTransparencyPipeline) pipeline.isAecActive() else false
                        _state.value = _state.value.copy(
                            hasMicPermission = true,
                            isEnabled = true,
                            isSuspendedForInterruption = false,
                            underruns = 0L,
                            overruns = 0L,
                            micToEarLatencyVerified = false,
                            noiseSuppressorActive = nsActive,
                            aecActive = aecActive,
                            audioSourceUsed = pipeline.audioSourceUsed,
                            refusalReason = null,
                            statusMessage = if (isAutoRecovery) {
                                "Transparency Monitor recovered -> $headsetName [${pipeline.audioSourceUsed}] (latency UNVERIFIED)"
                            } else {
                                "Transparency Monitor active -> $headsetName [${pipeline.audioSourceUsed}] (mic-to-ear latency UNVERIFIED)"
                            },
                        )
                        true
                    }
                }
                if (!activated) {
                    env.unregisterRouteRemovedCallback()
                    env.releaseAudioFocus()
                    return
                }
                runCatching {
                    Log.i(TAG, "Transparency active: headset=$headsetName source=${pipeline.audioSourceUsed} gainDb=${_state.value.gainDb}")
                }
            } catch (t: Throwable) {
                env.releaseAudioFocus()
                pipeline?.release()
                if (activePipeline === pipeline) activePipeline = null
                val rawMsg = t.message?.takeIf { it.isNotBlank() } ?: REFUSAL_AUDIORECORD_INIT_FAILED
                val failureText = when {
                    rawMsg == REFUSAL_NO_HEADSET_CONNECTED -> rawMsg
                    rawMsg.startsWith(REFUSAL_AUDIORECORD_INIT_FAILED) -> rawMsg
                    else -> "$REFUSAL_AUDIORECORD_INIT_FAILED: $rawMsg"
                }
                if (!isAutoRecovery) userWantsActive = false
                _state.value = _state.value.copy(
                    hasMicPermission = env.hasMicPermission(),
                    isEnabled = false,
                    isSuspendedForInterruption = false,
                    refusalReason = failureText,
                    statusMessage = failureText,
                )
                runCatching { Log.e(TAG, "Transparency start exception: $failureText", t) }
            }
        }
    }

    private fun suspendForInterruptionAndScheduleRecovery(reason: String) {
        sessionGen.incrementAndGet()
        cancelFlag?.set(true)
        val pipe = activePipeline
        pipe?.stopStreams()
        val w = worker
        worker = null
        runCatching { w?.join(300L) }
        pipe?.release()
        if (activePipeline === pipe) activePipeline = null
        _state.value = _state.value.copy(
            isEnabled = false,
            isSuspendedForInterruption = true,
            refusalReason = null,
            statusMessage = reason,
        )
        scheduleAutoRecovery(reason, immediate = false)
    }

    private fun scheduleAutoRecovery(reason: String, immediate: Boolean) {
        if (!userWantsActive) return
        recoveryJob?.cancel()
        recoveryJob = scope.launch {
            _state.value = _state.value.copy(
                isSuspendedForInterruption = true,
                refusalReason = null,
                statusMessage = reason,
            )
            if (!immediate) delay(900L)
            var attempts = 0
            while (userWantsActive && !_state.value.isEnabled && attempts < 30) {
                attempts++
                if (!env.hasMicPermission() || env.connectedHeadsetLabel() == null) {
                    stop("Headset disconnected — Transparency Monitor stopped")
                    return@launch
                }
                if (env.getAudioMode() == AudioManager.MODE_NORMAL) {
                    startInternal(isAutoRecovery = true)
                    if (_state.value.isEnabled) return@launch
                }
                delay((attempts * 500L).coerceAtMost(2500L))
            }
        }
    }

    fun stop(reason: String = "Transparency Monitor stopped") {
        synchronized(lock) {
            userWantsActive = false
            recoveryJob?.cancel()
            recoveryJob = null
            sessionGen.incrementAndGet()
            cancelFlag?.set(true)
            env.unregisterRouteRemovedCallback()
            env.releaseAudioFocus()
            val pipe = activePipeline
            pipe?.stopStreams()
            val w = worker
            worker = null
            runCatching { w?.join(400L) }
            pipe?.release()
            if (activePipeline === pipe) activePipeline = null
            _state.value = _state.value.copy(
                isEnabled = false,
                isSuspendedForInterruption = false,
                refusalReason = null,
                statusMessage = reason,
            )
        }
    }
}
