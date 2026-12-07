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
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

enum class TransparencyLatencyClass {
    UNVERIFIED,
    SOFTWARE_PIPELINE_CYCLE_ESTIMATE,
    HIGH_SOFTWARE_CYCLE,
    ROUTE_UNSUPPORTED,
}

data class TransparencyUiState(
    val isEnabled: Boolean = false,
    val isMuted: Boolean = false,
    val hasMicPermission: Boolean = false,
    val windFilterEnabled: Boolean = true,
    val gainDb: Float = 0.0f,
    val latencyClass: TransparencyLatencyClass = TransparencyLatencyClass.UNVERIFIED,
    val softwarePipelineMedianMs: Double = 0.0,
    val softwarePipelineP95Ms: Double = 0.0,
    val softwarePipelineP99Ms: Double = 0.0,
    val micToEarLatencyVerified: Boolean = false,
    val noiseSuppressorActive: Boolean = false,
    val aecActive: Boolean = false,
    val underruns: Long = 0L,
    val overruns: Long = 0L,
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
 * Opt-in Experimental Transparency Monitor.
 * Routes phone microphone -> wind high-pass -> bounded gain/sample-peak limiter -> active headset output.
 * Explicitly NOT hardware earbud ANC; mic-to-ear latency remains UNVERIFIED without physical loopback.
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
    @Volatile private var worker: Thread? = null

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
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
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
                val ns = if (NoiseSuppressor.isAvailable()) {
                    runCatching { NoiseSuppressor.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
                } else {
                    null
                }
                val aec = if (AcousticEchoCanceler.isAvailable()) {
                    runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
                } else {
                    null
                }
                val myGen = sessionGen.incrementAndGet()
                val flag = AtomicBoolean(false)
                cancelFlag = flag

                rec.startRecording()
                trk.play()

                _state.value = _state.value.copy(
                    isEnabled = true,
                    underruns = 0L,
                    overruns = 0L,
                    micToEarLatencyVerified = false,
                    noiseSuppressorActive = ns?.enabled == true,
                    aecActive = aec?.enabled == true,
                    statusMessage = "Experimental Transparency Monitor active -> ${headsetOut.productName} (mic-to-ear latency UNVERIFIED)",
                )

                worker = thread(start = true, name = "HorusTransparencyThread-$myGen") {
                    val block = 256
                    val inBuf = FloatArray(block)
                    val outBuf = FloatArray(block)
                    val ring = SpscFloatRingBuffer(block * 8)
                    val hpf = OnePoleHighPassFilter(cutoffHz = 120.0, sampleRate = sr)
                    val writer = PcmOutputWriter(channels = 1)
                    // Preallocated fixed ring for cycle timing (no allocations in audio loop)
                    val cycleRing = DoubleArray(64)
                    var cycleWriteIdx = 0
                    var cycleCount = 0
                    var underruns = 0L
                    var overruns = 0L
                    var ramp = 0.0f
                    var lastPublishMs = 0L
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
                                outBuf[i] = s.coerceIn(-0.95f, 0.95f)
                            }
                            if (popped > 0) {
                                val writeRes = writer.writeAll(
                                    sink = { b, off, cnt -> trk.write(b, off, cnt, AudioTrack.WRITE_BLOCKING) },
                                    buffer = outBuf,
                                    sampleCount = popped,
                                    cancelFlag = flag,
                                )
                                if (writeRes is PcmWriteOutcome.Failed) break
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
                    } finally {
                        runCatching { ns?.release() }
                        runCatching { aec?.release() }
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
        sessionGen.incrementAndGet()
        cancelFlag?.set(true)
        runCatching { activeRecord?.stop() }
        runCatching { activeTrack?.pause(); activeTrack?.flush(); activeTrack?.stop() }
        _state.value = _state.value.copy(isEnabled = false, statusMessage = reason)
    }
}
