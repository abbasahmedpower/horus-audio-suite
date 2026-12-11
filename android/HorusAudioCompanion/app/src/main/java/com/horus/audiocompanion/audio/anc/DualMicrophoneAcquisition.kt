package com.horus.audiocompanion.audio.anc

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.os.Build
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.engine.HorusLog
import kotlin.math.abs

data class MicStreamMetrics(
    val streamRole: String, // "BUILT_IN_REFERENCE" or "HEADSET_ERROR"
    val deviceId: Int?,
    val deviceLabel: String?,
    val deviceType: Int?,
    val sampleRateHz: Int,
    val opened: Boolean,
    val framesCaptured: Long,
    val missingFrames: Long,
    val lastTimestampNs: Long?,
    val estimatedActualRateHz: Double?,
)

data class DualMicCaptureSessionSnapshot(
    val status: DualMicAcquisitionStatus,
    val builtInStream: MicStreamMetrics,
    val headsetStream: MicStreamMetrics,
    val estimatedDriftPpm: Double?,
    val duplicateStreamDetected: Boolean,
    val hfpDroppedA2dp: Boolean,
    val detail: String,
)

/**
 * Pure JVM-testable clock-drift, missing-frame, and duplicate-stream analyzer for Deliverable 1.
 * Guarantees we NEVER present a duplicated single microphone stream as dual independent microphones.
 */
object DualStreamClockAnalyzer {
    fun detectMissingFrames(prevFramePos: Long, currFramePos: Long, expectedBlockFrames: Long): Long {
        if (prevFramePos < 0L || currFramePos <= prevFramePos) return 0L
        val delta = currFramePos - prevFramePos
        return (delta - expectedBlockFrames).coerceAtLeast(0L)
    }

    fun estimateDriftPpm(
        refFramesDelta: Long,
        refElapsedNs: Long,
        errFramesDelta: Long,
        errElapsedNs: Long,
        nominalSampleRateHz: Int,
    ): Double? {
        if (refFramesDelta <= 0L || errFramesDelta <= 0L || refElapsedNs <= 1_000_000L || errElapsedNs <= 1_000_000L) {
            return null
        }
        val rateRef = refFramesDelta.toDouble() * 1e9 / refElapsedNs.toDouble()
        val rateErr = errFramesDelta.toDouble() * 1e9 / errElapsedNs.toDouble()
        val ppm = ((rateErr - rateRef) / nominalSampleRateHz.coerceAtLeast(8_000).toDouble()) * 1_000_000.0
        return if (ppm.isFinite()) ppm else null
    }

    /**
     * Returns true if two non-silent buffers are bit-identical (proving stream duplication or
     * OS routing both AudioRecords to the exact same hardware input).
     */
    fun isDuplicateNonSilentStream(a: FloatArray, b: FloatArray, count: Int): Boolean {
        val n = minOf(count, a.size, b.size)
        if (n < 16) return false
        var maxAbs = 0.0f
        var maxDiff = 0.0f
        for (i in 0 until n) {
            val av = abs(a[i])
            if (av > maxAbs) maxAbs = av
            val d = abs(a[i] - b[i])
            if (d > maxDiff) maxDiff = d
        }
        return maxAbs > 1e-4f && maxDiff < 1e-7f
    }
}

/**
 * Deliverable 1 — DualMicrophoneAcquisition:
 * Attempts to open built-in microphone + headset/USB/BLE microphone simultaneously with per-stream
 * monotonic AudioTimestamp tracking, drift PPM estimation, missing-frame counting, and duplicate detection.
 *
 * Rules:
 * - If only one real stream opens (or Android routes both to the same hardware deviceId),
 *   reports `DEGRADED_SINGLE_MIC_ONLY` and NEVER duplicates a stream.
 * - Detects when opening the headset mic drops stereo A2DP into HFP/SCO (`ROUTE_CONFLICT_HFP_DROPS_A2DP`).
 */
class DualMicrophoneAcquisition(private val context: Context) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    fun hasRecordPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /**
     * Performs a short, bounded (~400 ms) live dual-microphone acquisition probe on the active route.
     * Must be called on a background IO dispatcher.
     */
    @SuppressLint("MissingPermission")
    fun probeSimultaneousCapture(sampleRateHz: Int = 48_000, blocksToCapture: Int = 16): DualMicCaptureSessionSnapshot {
        if (!hasRecordPermission()) {
            return DualMicCaptureSessionSnapshot(
                status = DualMicAcquisitionStatus.PERMISSION_REQUIRED,
                builtInStream = emptyMetrics("BUILT_IN_REFERENCE", sampleRateHz),
                headsetStream = emptyMetrics("HEADSET_ERROR", sampleRateHz),
                estimatedDriftPpm = null,
                duplicateStreamDetected = false,
                hfpDroppedA2dp = false,
                detail = "RECORD_AUDIO permission missing.",
            )
        }

        val inputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS) }.getOrDefault(emptyArray())
        val outputsBefore = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrDefault(emptyArray())
        val hadA2dpBefore = outputsBefore.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }

        val builtInDev = inputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
        val headsetDev = inputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }

        if (builtInDev == null || headsetDev == null) {
            val singleLabel = builtInDev?.productName?.toString() ?: headsetDev?.productName?.toString()
            return DualMicCaptureSessionSnapshot(
                status = DualMicAcquisitionStatus.DEGRADED_SINGLE_MIC_ONLY,
                builtInStream = MicStreamMetrics("BUILT_IN_REFERENCE", builtInDev?.id, builtInDev?.productName?.toString(), builtInDev?.type, sampleRateHz, builtInDev != null, 0L, 0L, null, null),
                headsetStream = MicStreamMetrics("HEADSET_ERROR", headsetDev?.id, headsetDev?.productName?.toString(), headsetDev?.type, sampleRateHz, false, 0L, 0L, null, null),
                estimatedDriftPpm = null,
                duplicateStreamDetected = false,
                hfpDroppedA2dp = false,
                detail = "DEGRADED_SINGLE_MIC_ONLY: Only one physical mic found (${singleLabel ?: "none"}); never duplicating stream.",
            )
        }

        val minBuf = AudioRecord.getMinBufferSize(sampleRateHz, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val blockFrames = 256
        val bufBytes = maxOf(minBuf, blockFrames * 4 * 4)

        var recBuiltIn: AudioRecord? = null
        var recHeadset: AudioRecord? = null
        try {
            recBuiltIn = buildLowLatencyRecord(sampleRateHz, bufBytes, MediaRecorder.AudioSource.UNPROCESSED, builtInDev)
            recHeadset = buildLowLatencyRecord(sampleRateHz, bufBytes, MediaRecorder.AudioSource.VOICE_RECOGNITION, headsetDev)

            val builtInReady = recBuiltIn?.state == AudioRecord.STATE_INITIALIZED
            val headsetReady = recHeadset?.state == AudioRecord.STATE_INITIALIZED
            if (!builtInReady || !headsetReady) {
                return DualMicCaptureSessionSnapshot(
                    status = DualMicAcquisitionStatus.DEGRADED_SINGLE_MIC_ONLY,
                    builtInStream = MicStreamMetrics("BUILT_IN_REFERENCE", builtInDev.id, builtInDev.productName?.toString(), builtInDev.type, sampleRateHz, builtInReady, 0L, 0L, null, null),
                    headsetStream = MicStreamMetrics("HEADSET_ERROR", headsetDev.id, headsetDev.productName?.toString(), headsetDev.type, sampleRateHz, headsetReady, 0L, 0L, null, null),
                    estimatedDriftPpm = null,
                    duplicateStreamDetected = false,
                    hfpDroppedA2dp = false,
                    detail = "DEGRADED_SINGLE_MIC_ONLY: OS could not open both mic streams simultaneously (builtIn=$builtInReady, headset=$headsetReady).",
                )
            }

            recBuiltIn!!.startRecording()
            recHeadset!!.startRecording()

            val aBuf = FloatArray(blockFrames)
            val bBuf = FloatArray(blockFrames)
            val tsA = AudioTimestamp()
            val tsB = AudioTimestamp()

            var aFrames = 0L; var bFrames = 0L
            var aMissing = 0L; var bMissing = 0L
            var aFirstFrame = -1L; var aFirstNs = -1L; var aLastFrame = -1L; var aLastNs = -1L
            var bFirstFrame = -1L; var bFirstNs = -1L; var bLastFrame = -1L; var bLastNs = -1L
            var duplicateHits = 0

            for (i in 0 until blocksToCapture) {
                val rA = recBuiltIn.read(aBuf, 0, blockFrames, AudioRecord.READ_BLOCKING)
                val rB = recHeadset.read(bBuf, 0, blockFrames, AudioRecord.READ_BLOCKING)
                if (rA > 0) aFrames += rA
                if (rB > 0) bFrames += rB

                if (recBuiltIn.getTimestamp(tsA, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                    if (aFirstFrame < 0L) { aFirstFrame = tsA.framePosition; aFirstNs = tsA.nanoTime }
                    else aMissing += DualStreamClockAnalyzer.detectMissingFrames(aLastFrame, tsA.framePosition, blockFrames.toLong())
                    aLastFrame = tsA.framePosition; aLastNs = tsA.nanoTime
                }
                if (recHeadset.getTimestamp(tsB, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                    if (bFirstFrame < 0L) { bFirstFrame = tsB.framePosition; bFirstNs = tsB.nanoTime }
                    else bMissing += DualStreamClockAnalyzer.detectMissingFrames(bLastFrame, tsB.framePosition, blockFrames.toLong())
                    bLastFrame = tsB.framePosition; bLastNs = tsB.nanoTime
                }
                if (rA == blockFrames && rB == blockFrames && DualStreamClockAnalyzer.isDuplicateNonSilentStream(aBuf, bBuf, blockFrames)) {
                    duplicateHits++
                }
            }

            val actualRoutedA = recBuiltIn.routedDevice?.id
            val actualRoutedB = recHeadset.routedDevice?.id
            val sameHardwareDevice = actualRoutedA != null && actualRoutedA == actualRoutedB
            val duplicateDetected = sameHardwareDevice || duplicateHits >= (blocksToCapture / 2)

            val outputsAfter = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrDefault(emptyArray())
            val hasA2dpAfter = outputsAfter.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
            val hfpDropped = hadA2dpBefore && (!hasA2dpAfter || headsetDev.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO)

            val driftPpm = DualStreamClockAnalyzer.estimateDriftPpm(
                refFramesDelta = (aLastFrame - aFirstFrame).coerceAtLeast(0L),
                refElapsedNs = (aLastNs - aFirstNs).coerceAtLeast(0L),
                errFramesDelta = (bLastFrame - bFirstFrame).coerceAtLeast(0L),
                errElapsedNs = (bLastNs - bFirstNs).coerceAtLeast(0L),
                nominalSampleRateHz = sampleRateHz,
            )

            val status = when {
                hfpDropped -> DualMicAcquisitionStatus.ROUTE_CONFLICT_HFP_DROPS_A2DP
                duplicateDetected -> DualMicAcquisitionStatus.BYPASSED_DUPLICATE_STREAM
                aFrames == 0L || bFrames == 0L -> DualMicAcquisitionStatus.DEGRADED_SINGLE_MIC_ONLY
                else -> DualMicAcquisitionStatus.UNMEASURED // Still requires Latency Lab measurement before ANC!
            }

            val snap = DualMicCaptureSessionSnapshot(
                status = status,
                builtInStream = MicStreamMetrics("BUILT_IN_REFERENCE", actualRoutedA ?: builtInDev.id, builtInDev.productName?.toString(), builtInDev.type, sampleRateHz, true, aFrames, aMissing, aLastNs.takeIf { it > 0L }, null),
                headsetStream = MicStreamMetrics("HEADSET_ERROR", actualRoutedB ?: headsetDev.id, headsetDev.productName?.toString(), headsetDev.type, sampleRateHz, true, bFrames, bMissing, bLastNs.takeIf { it > 0L }, null),
                estimatedDriftPpm = driftPpm,
                duplicateStreamDetected = duplicateDetected,
                hfpDroppedA2dp = hfpDropped,
                detail = "Probe complete: status=${status.name}, builtInFrames=$aFrames (missing=$aMissing), headsetFrames=$bFrames (missing=$bMissing), driftPpm=${driftPpm?.let { "%.1f".format(it) } ?: "N/A"}",
            )
            HorusLog.log("HorusAncLab", snap.detail)
            return snap
        } catch (t: Throwable) {
            return DualMicCaptureSessionSnapshot(
                status = DualMicAcquisitionStatus.DEGRADED_SINGLE_MIC_ONLY,
                builtInStream = emptyMetrics("BUILT_IN_REFERENCE", sampleRateHz),
                headsetStream = emptyMetrics("HEADSET_ERROR", sampleRateHz),
                estimatedDriftPpm = null,
                duplicateStreamDetected = false,
                hfpDroppedA2dp = false,
                detail = "DEGRADED_SINGLE_MIC_ONLY: Simultaneous capture failed (${t.javaClass.simpleName}: ${t.message}).",
            )
        } finally {
            runCatching { recBuiltIn?.stop(); recBuiltIn?.release() }
            runCatching { recHeadset?.stop(); recHeadset?.release() }
        }
    }

    @SuppressLint("MissingPermission")
    private fun buildLowLatencyRecord(
        sampleRateHz: Int,
        bufferSizeBytes: Int,
        source: Int,
        preferredDevice: AudioDeviceInfo,
    ): AudioRecord? = runCatching {
        AudioRecord.Builder()
            .setAudioSource(source)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRateHz)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(bufferSizeBytes)
            .build()
            .also { it.preferredDevice = preferredDevice }
    }.getOrNull()

    private fun emptyMetrics(role: String, sr: Int) = MicStreamMetrics(
        streamRole = role, deviceId = null, deviceLabel = null, deviceType = null,
        sampleRateHz = sr, opened = false, framesCaptured = 0L, missingFrames = 0L,
        lastTimestampNs = null, estimatedActualRateHz = null,
    )
}
