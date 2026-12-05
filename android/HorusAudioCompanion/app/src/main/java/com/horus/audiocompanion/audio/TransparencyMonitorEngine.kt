package com.horus.audiocompanion.audio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.tan

enum class TransparencyLatencyClass {
    NOT_MEASURED,
    LOW_LATENCY_VERIFIED,
    HIGH_LATENCY,
    ROUTE_UNSUPPORTED,
}

data class TransparencyUiState(
    val isEnabled: Boolean = false,
    val isMuted: Boolean = false,
    val hasMicPermission: Boolean = false,
    val windFilterEnabled: Boolean = true,
    val gainDb: Float = 0.0f,
    val latencyClass: TransparencyLatencyClass = TransparencyLatencyClass.NOT_MEASURED,
    val medianLatencyMs: Double = 0.0,
    val p95LatencyMs: Double = 0.0,
    val p99LatencyMs: Double = 0.0,
    val underruns: Long = 0L,
    val overruns: Long = 0L,
    val statusMessage: String = "Experimental Transparency Monitor is OFF (NOT hardware ANC).",
)

/**
 * Bounded Single-Producer Single-Consumer lock-free ring buffer for audio blocks.
 * Zero allocations after construction.
 */
class SpscFloatRingBuffer(capacitySamples: Int) {
    private val capacity = capacitySamples.coerceAtLeast(256)
    private val data = FloatArray(capacity)
    private val readIdx = AtomicInteger(0)
    private val writeIdx = AtomicInteger(0)

    fun availableToRead(): Int = writeIdx.get() - readIdx.get()
    fun availableToWrite(): Int = capacity - availableToRead()

    fun write(src: FloatArray, count: Int): Int {
        val toWrite = min(count, availableToWrite())
        var w = writeIdx.get()
        for (i in 0 until toWrite) {
            data[(w + i) % capacity] = src[i]
        }
        writeIdx.set(w + toWrite)
        return toWrite
    }

    fun read(dst: FloatArray, count: Int): Int {
        val toRead = min(count, availableToRead())
        var r = readIdx.get()
        for (i in 0 until toRead) {
            dst[i] = data[(r + i) % capacity]
        }
        readIdx.set(r + toRead)
        return toRead
    }

    fun clear() {
        readIdx.set(0)
        writeIdx.set(0)
    }
}

/**
 * 1-pole high-pass wind/rumble filter (zero allocations).
 */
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
    fun summarize(samplesMs: List<Double>): Triple<Double, Double, Double> {
        if (samplesMs.isEmpty()) return Triple(0.0, 0.0, 0.0)
        val sorted = samplesMs.sorted()
        fun pct(p: Double): Double {
            val idx = ((sorted.size - 1) * p).toInt().coerceIn(0, sorted.lastIndex)
            return sorted[idx]
        }
        return Triple(pct(0.50), pct(0.95), pct(0.99))
    }

    fun classify(medianMs: Double): TransparencyLatencyClass = when {
        medianMs <= 0.0 -> TransparencyLatencyClass.NOT_MEASURED
        medianMs <= 45.0 -> TransparencyLatencyClass.LOW_LATENCY_VERIFIED
        else -> TransparencyLatencyClass.HIGH_LATENCY
    }
}

/**
 * Opt-in Experimental Transparency Monitor.
 * Routes phone microphone -> wind high-pass -> bounded gain/limiter -> active headset output.
 * Explicitly NOT hardware earbud ANC.
 */
class TransparencyMonitorEngine(private val context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val _state = MutableStateFlow(
        TransparencyUiState(hasMicPermission = hasMicPermission()),
    )
    val state: StateFlow<TransparencyUiState> = _state.asStateFlow()

    private val lock = Any()
    private val sessionGen = AtomicLong(0L)
    @Volatile private var cancelFlag: AtomicBoolean? = null
    @Volatile private var activeRecord: AudioRecord? = null
    @Volatile private var activeTrack: AudioTrack? = null
    private var worker: Thread? = null

    fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun refreshPermission() {
        val granted = hasMicPermission()
        _state.value = _state.value.copy(hasMicPermission = granted)
        if (!granted && _state.value.isEnabled) {
            stop("Microphone permission revoked")
        }
    }

    fun setMuted(muted: Boolean) {
        _state.value = _state.value.copy(isMuted = muted)
    }

    fun setWindFilterEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(windFilterEnabled = enabled)
    }

    fun setGainDb(gainDb: Float) {
        if (gainDb.isFinite()) {
            _state.value = _state.value.copy(gainDb = gainDb.coerceIn(-6.0f, 6.0f))
        }
    }

    fun start(userConsented: Boolean) {
        if (!userConsented) return
        synchronized(lock) {
            if (_state.value.isEnabled) return
            if (!hasMicPermission()) {
                _state.value = _state.value.copy(
                    hasMicPermission = false,
                    statusMessage = "Blocked: RECORD_AUDIO permission required.",
                )
                return
            }
            val outputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: emptyArray()
            val headsetOut = outputs.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                    (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
            }
            if (headsetOut == null) {
                _state.value = _state.value.copy(
                    latencyClass = TransparencyLatencyClass.ROUTE_UNSUPPORTED,
                    statusMessage = "Blocked: Connect headphones/earbuds first to avoid speaker feedback.",
                )
                return
            }

            val sr = 48000
            val minIn = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            val minOut = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
            if (minIn <= 0 || minOut <= 0) {
                _state.value = _state.value.copy(statusMessage = "Audio hardware buffer check failed ($minIn/$minOut)")
                return
            }

            var rec: AudioRecord? = null
            var trk: AudioTrack? = null
            try {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    throw SecurityException("RECORD_AUDIO permission not granted")
                }
                rec = AudioRecord.Builder()
                    .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(sr)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(max(minIn, 1024 * 4))
                    .build()

                trk = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(sr)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(max(minOut, 1024 * 4))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                trk.preferredDevice = headsetOut

                if (rec.state != AudioRecord.STATE_INITIALIZED || trk.state != AudioTrack.STATE_INITIALIZED) {
                    throw IllegalStateException("AudioRecord/AudioTrack failed to initialize")
                }

                activeRecord = rec
                activeTrack = trk
                val myGen = sessionGen.incrementAndGet()
                val flag = AtomicBoolean(false)
                cancelFlag = flag

                rec.startRecording()
                trk.play()

                _state.value = _state.value.copy(
                    isEnabled = true,
                    underruns = 0L,
                    overruns = 0L,
                    statusMessage = "Experimental Transparency Monitor active -> ${headsetOut.productName}",
                )

                worker = thread(start = true, name = "HorusTransparencyThread-$myGen") {
                    val block = 256
                    val inBuf = FloatArray(block)
                    val outBuf = FloatArray(block)
                    val ring = SpscFloatRingBuffer(block * 8)
                    val hpf = OnePoleHighPassFilter(cutoffHz = 120.0, sampleRate = sr)
                    val latencySamples = ArrayList<Double>(64)
                    var underruns = 0L
                    var overruns = 0L
                    var ramp = 0.0f
                    try {
                        while (!flag.get() && sessionGen.get() == myGen) {
                            val t0 = System.nanoTime()
                            val read = rec.read(inBuf, 0, block, AudioRecord.READ_BLOCKING)
                            if (read <= 0) break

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
                                10.0.pow(_state.value.gainDb / 20.0).toFloat()
                            }
                            for (i in 0 until popped) {
                                ramp = (ramp + 0.01f).coerceAtMost(1.0f)
                                val s = (outBuf[i] * gainLinear * ramp)
                                // Soft ceiling limiter (-0.95f)
                                outBuf[i] = s.coerceIn(-0.95f, 0.95f)
                            }
                            if (popped > 0) {
                                trk.write(outBuf, 0, popped, AudioTrack.WRITE_BLOCKING)
                            }
                            val dtMs = (System.nanoTime() - t0) / 1_000_000.0 + (block.toDouble() / sr) * 1000.0
                            if (latencySamples.size >= 64) latencySamples.removeAt(0)
                            latencySamples.add(dtMs)
                            if (latencySamples.size % 16 == 0) {
                                val (med, p95, p99) = TransparencyLatencyStats.summarize(latencySamples)
                                _state.value = _state.value.copy(
                                    medianLatencyMs = med,
                                    p95LatencyMs = p95,
                                    p99LatencyMs = p99,
                                    latencyClass = TransparencyLatencyStats.classify(med),
                                    underruns = underruns,
                                    overruns = overruns,
                                )
                            }
                        }
                    } finally {
                        runCatching { rec.stop(); rec.release() }
                        runCatching { trk.pause(); trk.flush(); trk.stop(); trk.release() }
                        if (activeRecord === rec) activeRecord = null
                        if (activeTrack === trk) activeTrack = null
                        _state.value = _state.value.copy(isEnabled = false)
                    }
                }
            } catch (t: Throwable) {
                runCatching { rec?.stop(); rec?.release() }
                runCatching { trk?.stop(); trk?.release() }
                _state.value = _state.value.copy(
                    isEnabled = false,
                    statusMessage = "Failed to start Transparency Monitor: ${t.message}",
                )
            }
        }
    }

    fun stop(reason: String = "Transparency Monitor stopped") {
        val w: Thread?
        synchronized(lock) {
            sessionGen.incrementAndGet()
            cancelFlag?.set(true)
            runCatching { activeRecord?.stop() }
            runCatching { activeTrack?.pause(); activeTrack?.flush(); activeTrack?.stop() }
            w = worker
            worker = null
            _state.value = _state.value.copy(isEnabled = false, statusMessage = reason)
        }
        if (w != null && w !== Thread.currentThread()) {
            runCatching { w.join(600) }
        }
    }
}
