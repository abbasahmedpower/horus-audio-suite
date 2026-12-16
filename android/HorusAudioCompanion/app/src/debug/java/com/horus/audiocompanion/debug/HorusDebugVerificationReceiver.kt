package com.horus.audiocompanion.debug

import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Visualizer
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import com.horus.audiocompanion.BuildConfig
import com.horus.audiocompanion.audio.anc.DualMicrophoneAcquisition
import com.horus.audiocompanion.audio.anc.HorusLatencyLabMeasurer
import com.horus.audiocompanion.audio.anc.LatencyLabStoreCodec
import com.horus.audiocompanion.audio.anc.OffThreadEnvironmentAnalyzer
import com.horus.audiocompanion.audio.boost.HorusBoostProbeSuite
import com.horus.audiocompanion.audio.boost.HorusDeviceTruthProbeRunner
import com.horus.audiocompanion.data.HorusTextNormalizer
import com.horus.audiocompanion.data.LocalAudioLibraryFilter
import com.horus.audiocompanion.data.LocalAudioLibraryRepository
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Debug-only (src/debug/) hardware verification harness — NEVER compiled into release APKs.
 * Runs real on-device measurements for Phases 1, 3, 4, and 5 without disrupting user UI.
 */
class HorusDebugVerificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!BuildConfig.DEBUG) return
        if (intent.action == ACTION_RUN_PHASE3_ABBA) {
            val pending = goAsync()
            Thread({
                try {
                    runPhase3AbbaAndP1(context.applicationContext)
                } catch (t: Throwable) {
                    Log.e(TAG, "PHASE3_ABBA_FATAL ${t.javaClass.simpleName}: ${t.message}", t)
                } finally {
                    Log.i(TAG, "PHASE3_ABBA_DONE")
                    pending.finish()
                }
            }, "HorusPhase3AbbaWorker").start()
            return
        }
        if (intent.action != ACTION_RUN) return
        val holdSec = intent.getIntExtra("hold_session0_sec", 4).coerceIn(0, 10)
        val pending = goAsync()
        Thread({
            try {
                runAllMeasurements(context.applicationContext, holdSec)
            } catch (t: Throwable) {
                Log.e(TAG, "VERIFICATION_FATAL ${t.javaClass.simpleName}: ${t.message}", t)
            } finally {
                Log.i(TAG, "VERIFICATION_DONE")
                pending.finish()
            }
        }, "HorusLiveVerifyWorker").start()
    }

    private fun runAllMeasurements(ctx: Context, holdSec: Int) {
        val sb = StringBuilder()
        fun emit(line: String) {
            Log.i(TAG, line)
            sb.appendLine(line)
        }

        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val activeOutputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).joinToString(",") { "${it.productName}(type=${it.type})" }
        val activePlaybacks = am.activePlaybackConfigurations.size
        val measurer = HorusLatencyLabMeasurer(ctx)
        val (routeKind, routeLabel) = measurer.detectActiveRouteKind()

        emit("DEVICE=${Build.MANUFACTURER}|${Build.MODEL}|Android${Build.VERSION.RELEASE}|SDK${Build.VERSION.SDK_INT}|${Build.DISPLAY}")
        emit("ROUTE=${routeKind.name}|label=$routeLabel|outputs=$activeOutputs|activePlaybacks=$activePlaybacks")

        // 1A. Owned HORUS PCM DSP Probe (0, +3, +6, +12 dB) + ISP True-Peak
        HorusBoostProbeSuite.runOwnedPcmProbe(listOf(0.0f, 3.0f, 6.0f, 12.0f)).forEach { p ->
            emit(
                String.format(
                    Locale.US,
                    "HORUS_PCM req=%.1fdB inRms=%.2fdBFS outRms=%.2fdBFS delta=%.2fdB err=%.2fdB peak=%.2fdBFS tp=%.2fdBTP gr=%.2fdB clip=%s time=%.2fms pass=%s",
                    p.requestedGainDb,
                    p.inputRmsDbfs,
                    p.outputRmsDbfs,
                    p.measuredDigitalDeltaDb,
                    p.deltaErrorDb,
                    p.samplePeakDbfs,
                    p.truePeakDbfs,
                    p.limiterGainReductionDb,
                    p.clippingDetected,
                    p.processingTimeMs,
                    p.passed,
                ),
            )
        }
        val isp = HorusBoostProbeSuite.runTruePeakIntersampleProbe()
        emit(
            String.format(
                Locale.US,
                "HORUS_PCM_ISP req=%.1fdB peak=%.2fdBFS tp=%.2fdBTP ispOver=%.2fdB gr=%.2fdB clip=%s pass=%s",
                isp.requestedGainDb,
                isp.samplePeakDbfs,
                isp.truePeakDbfs,
                isp.intersampleOvershootDb,
                isp.limiterGainReductionDb,
                isp.clippingDetected,
                isp.passed,
            ),
        )

        // 1B. Official Per-Device Truth Probe (ownSession LE, Session-0 LE, ownSession DynamicsProcessing)
        val probeRec = HorusDeviceTruthProbeRunner.runForCurrentRoute(ctx, routeLabel, 6.0f)
        listOf(probeRec.ownSessionLoudness, probeRec.globalSessionZeroLoudness, probeRec.dynamicsProcessing).forEach { ev ->
            emit(
                String.format(
                    Locale.US,
                    "TRUTH_PROBE effect=%s sid=%d created=%s hasControl=%s enabled=%s req=%.1fdB base=%s boost=%s delta=%s method=%s verdict=%s detail=%s",
                    ev.effectName,
                    ev.sessionId,
                    ev.created,
                    ev.hasControl,
                    ev.enabledReported,
                    ev.requestedGainDb,
                    ev.baselineRmsDbfs?.let { String.format(Locale.US, "%.2f", it) } ?: "null",
                    ev.boostedRmsDbfs?.let { String.format(Locale.US, "%.2f", it) } ?: "null",
                    ev.measuredDeltaDb?.let { String.format(Locale.US, "%.2f", it) } ?: "null",
                    ev.measurementMethod.name,
                    ev.verdict.name,
                    ev.detail,
                ),
            )
        }

        // 1C. Session-0 Multi-Gain Ladder (0, +3, +6, +12 dB) + hold for live AudioFlinger dump
        measureSessionZeroLadder(listOf(0.0f, 3.0f, 6.0f, 12.0f), holdSec).forEach(::emit)

        // 1D. WP1.6 Stacking Test: LE(0), DP(0), LE(0)+DP(0) on active route
        val stack = HorusDeviceTruthProbeRunner.runSessionZeroStackingProbe(ctx, routeLabel)
        emit("WP1_6_STACK_SUMMARY safeAbove12=${stack.safeToRaiseAbove12Db} summary=${stack.summary}")
        stack.points.forEach { pt ->
            emit("WP1_6_STACK_POINT label=${pt.label} created=${pt.created} enabled=${pt.enabledReported} hasControl=${pt.hasControl} ${pt.detail}")
        }

        // 3A. Phase 3 Latency Lab Loopback Impulse + DualMic Probe
        val latRec = measurer.measureActiveRouteLoopback(48_000)
        emit("LATENCY_LAB_SUMMARY ${latRec.honestySummary}")
        emit("LATENCY_LAB_JSON ${LatencyLabStoreCodec.encodeMap(mapOf(latRec.storageKey to latRec))}")
        val dual = DualMicrophoneAcquisition(ctx).probeSimultaneousCapture(48_000)
        emit("DUAL_MIC status=${dual.status.name} builtIn=${dual.builtInStream.deviceLabel}(id=${dual.builtInStream.deviceId},opened=${dual.builtInStream.opened}) headset=${dual.headsetStream.deviceLabel}(id=${dual.headsetStream.deviceId},opened=${dual.headsetStream.opened}) dup=${dual.duplicateStreamDetected} hfpDrop=${dual.hfpDroppedA2dp} detail=${dual.detail}")

        // 4A. Phase 4 Real Media File Inspection (>= 10 real files on phone)
        inspectRealVideos(ctx).forEach(::emit)

        // 5A. Phase 5 Live MediaStore Audio/Video Scan & Arabic Normalization
        runBlocking {
            val repo = LocalAudioLibraryRepository(ctx)
            val t0 = System.currentTimeMillis()
            val tracks = repo.scanDeviceLibrary()
            val audioMs = System.currentTimeMillis() - t0
            val t1 = System.currentTimeMillis()
            val videos = repo.scanDeviceVideos()
            val videoMs = System.currentTimeMillis() - t1
            val zeroDur = tracks.count { it.durationMs == 0L }
            val arQ1 = LocalAudioLibraryFilter.filterTracks(tracks, "قران").size
            val arQ2 = LocalAudioLibraryFilter.filterTracks(tracks, "سورة").size
            val normOk = HorusTextNormalizer.normalize("أحمد") == HorusTextNormalizer.normalize("احمد") &&
                HorusTextNormalizer.normalize("مدرسة") == HorusTextNormalizer.normalize("مدرسه") &&
                HorusTextNormalizer.normalize("كِتَاب") == HorusTextNormalizer.normalize("كتاب")
            emit("LIBRARY_LIVE audioPerm=${repo.hasReadAudioPermission()} videoPerm=${repo.getVideoPermissionState().name} audioCount=${tracks.size} audioScanMs=$audioMs zeroDurRecovered=$zeroDur videoCount=${videos.size} videoScanMs=$videoMs arHits_quran=$arQ1 arHits_surah=$arQ2 normChecksOk=$normOk")
        }

        runCatching {
            File(ctx.cacheDir, "horus_live_verify_latest.txt").writeText(sb.toString(), Charsets.UTF_8)
        }
    }

    private fun measureSessionZeroLadder(gainsDb: List<Float>, holdSec: Int): List<String> {
        val out = mutableListOf<String>()
        val sr = 48000
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val deepBufBytes = max(minBuf, sr * 4 / 4)
        var track: AudioTrack? = null
        var le: LoudnessEnhancer? = null
        var vis: Visualizer? = null
        val keep = AtomicBoolean(true)
        var toneThread: Thread? = null
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sr)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build(),
                )
                .setBufferSizeInBytes(deepBufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            val ownSid = track.audioSessionId
            track.play()
            toneThread = Thread({
                val buf = ShortArray(2048)
                var phase = 0
                val amp = 3276.0 // -20 dBFS
                while (keep.get()) {
                    var idx = 0
                    while (idx < buf.size) {
                        val s = (amp * sin(2.0 * PI * 997.0 * phase / sr)).toInt().toShort()
                        buf[idx++] = s
                        buf[idx++] = s
                        phase++
                    }
                    runCatching { track.write(buf, 0, buf.size) }
                }
            }, "HorusS0Ladder").apply { start() }
            Thread.sleep(260)

            le = LoudnessEnhancer(0)
            vis = Visualizer(0).apply {
                captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
                scalingMode = Visualizer.SCALING_MODE_AS_PLAYED
                measurementMode = Visualizer.MEASUREMENT_MODE_PEAK_RMS
                enabled = true
            }
            le.enabled = false
            Thread.sleep(180)
            val baseDb = measureVisRms(vis)

            gainsDb.forEach { g ->
                le.setTargetGain((g * 100f).toInt())
                le.enabled = g > 0f
                Thread.sleep(220)
                val measDb = measureVisRms(vis)
                val delta = if (baseDb != null && measDb != null) measDb - baseDb else null
                out += String.format(
                    Locale.US,
                    "SESSION0_LADDER ownSid=%d req=%.1fdB hasControl=%s enabled=%s base=%s meas=%s delta=%s",
                    ownSid,
                    g,
                    le.hasControl(),
                    le.enabled,
                    baseDb?.let { String.format(Locale.US, "%.2f", it) } ?: "null",
                    measDb?.let { String.format(Locale.US, "%.2f", it) } ?: "null",
                    delta?.let { String.format(Locale.US, "%.2f", it) } ?: "null",
                )
            }
            if (holdSec > 0) {
                le.setTargetGain(600)
                le.enabled = true
                Log.i(TAG, "HOLDING_SESSION0_FOR_FLINGER_SNAPSHOT sid=0 ownSid=$ownSid targetMb=600 holdSec=$holdSec")
                Thread.sleep(holdSec * 1000L)
            }
        } catch (t: Throwable) {
            out += "SESSION0_LADDER_ERR ${t.javaClass.simpleName}: ${t.message}"
        } finally {
            keep.set(false)
            runCatching { toneThread?.join(300) }
            runCatching { vis?.enabled = false; vis?.release() }
            runCatching { le?.enabled = false; le?.release() }
            runCatching { track?.stop(); track?.release() }
        }
        return out
    }

    private fun measureVisRms(vis: Visualizer): Float? {
        val peakRms = Visualizer.MeasurementPeakRms()
        var sumMb = 0.0
        var mbCount = 0
        val wave = ByteArray(vis.captureSize)
        var sumSq = 0.0
        var count = 0
        repeat(6) {
            if (vis.getMeasurementPeakRms(peakRms) == Visualizer.SUCCESS && peakRms.mRms > -9600) {
                sumMb += peakRms.mRms / 100.0
                mbCount++
            }
            if (vis.getWaveForm(wave) == Visualizer.SUCCESS) {
                for (b in wave) {
                    val norm = ((b.toInt() and 0xFF) - 128) / 128.0
                    sumSq += norm * norm
                    count++
                }
            }
            Thread.sleep(25)
        }
        if (mbCount > 0) return (sumMb / mbCount).toFloat()
        if (count == 0) return null
        val rms = sqrt(sumSq / count).toFloat()
        return if (rms > 1e-5f) 20f * log10(rms) else -100f
    }

    private fun inspectRealVideos(ctx: Context): List<String> {
        val rows = mutableListOf<String>()
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION,
        )
        ctx.contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            "${MediaStore.Video.Media.SIZE} DESC",
        )?.use { c ->
            val idIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val mimeIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
            val sizeIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val durIdx = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            var n = 0
            while (c.moveToNext() && n < 12) {
                val id = c.getLong(idIdx)
                val name = (c.getString(nameIdx) ?: "video_$id").replace("|", "_").replace("\n", " ").take(44)
                val container = c.getString(mimeIdx) ?: "unknown"
                val sizeBytes = c.getLong(sizeIdx)
                val durMs = c.getLong(durIdx)
                if (sizeBytes <= 0L) continue
                val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)

                var vMime = "none"
                var aMime = "none"
                var w = 0
                var h = 0
                var sr = 0
                var ch = 0
                var exOk = false
                var err = ""
                val ex = MediaExtractor()
                try {
                    ex.setDataSource(ctx, uri, null)
                    exOk = true
                    for (t in 0 until ex.trackCount) {
                        val fmt = ex.getTrackFormat(t)
                        val m = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                        if (m.startsWith("video/") && vMime == "none") {
                            vMime = m
                            w = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else 0
                            h = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else 0
                        } else if (m.startsWith("audio/") && aMime == "none") {
                            aMime = m
                            sr = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0
                            ch = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0
                        }
                    }
                } catch (t: Throwable) {
                    err = t.message ?: t.javaClass.simpleName
                } finally {
                    runCatching { ex.release() }
                }

                val isSwCodec: (android.media.MediaCodecInfo) -> Boolean = { ci ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ci.isSoftwareOnly else ci.name.startsWith("OMX.google.") || ci.name.startsWith("c2.android.")
                }
                val hwDec = codecs.firstOrNull { ci -> ci.supportedTypes.any { it.equals(vMime, true) } && !isSwCodec(ci) }?.name ?: "none"
                val swDec = codecs.firstOrNull { ci -> ci.supportedTypes.any { it.equals(vMime, true) } && isSwCodec(ci) }?.name ?: "none"
                var frameOk = false
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(ctx, uri)
                    val bmp = mmr.getFrameAtTime(0L)
                    frameOk = bmp != null
                    bmp?.recycle()
                } catch (_: Throwable) {
                } finally {
                    runCatching { mmr.release() }
                }
                n++
                rows += "VIDEO_ROW idx=$n|name=$name|container=$container|sizeKB=${sizeBytes / 1024}|durMs=$durMs|vMime=$vMime|res=${w}x${h}|aMime=$aMime|aSr=$sr|aCh=$ch|hwDec=$hwDec|swDec=$swDec|extractOk=$exOk|frameOk=$frameOk|err=$err"
            }
        }
        return rows
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun runPhase3AbbaAndP1(ctx: Context) {
        val measurer = HorusLatencyLabMeasurer(ctx)
        val (routeKind, routeLabel) = measurer.detectActiveRouteKind()
        Log.i(TAG, "PHASE3_START device=${Build.MANUFACTURER}|${Build.MODEL}|SDK${Build.VERSION.SDK_INT} route=${routeKind.name}|$routeLabel")

        // Controlled ABBA ordering: A=44100 Hz, B=48000 Hz, B=48000 Hz, A=44100 Hz
        val schedule = listOf(
            "A1_44100" to 44_100,
            "B1_48000" to 48_000,
            "B2_48000" to 48_000,
            "A2_44100" to 44_100,
        )
        for ((label, reqSr) in schedule) {
            val cpuBeforeNs = android.os.Debug.threadCpuTimeNanos()
            val wallBeforeNs = System.nanoTime()
            val rec = measurer.measureActiveRouteLoopback(sampleRateHz = reqSr)
            val wallMs = (System.nanoTime() - wallBeforeNs) / 1_000_000.0
            val cpuMs = (android.os.Debug.threadCpuTimeNanos() - cpuBeforeNs) / 1_000_000.0
            Log.i(
                TAG,
                String.format(
                    Locale.US,
                    "PHASE3_ABBA trial=%s reqSr=%d grantedSr=%d lowLat=%s identity=%s medianMs=%s madMs=%s iqrMs=%s p95Ms=%s p95Status=%s driftPpm=%s corr=%.3f trials=%d xruns=%d inBufMs=%s outBufMs=%s wallMs=%.1f cpuMs=%.1f routed=%s verdict=%s summary=%s",
                    label,
                    reqSr,
                    rec.grantedSampleRateHz,
                    rec.grantedLowLatency,
                    rec.measurementIdentity,
                    rec.measuredRoundTripMs?.let { String.format(Locale.US, "%.2f", it) } ?: "null",
                    rec.madMs?.let { String.format(Locale.US, "%.2f", it) } ?: "null",
                    rec.iqrMs?.let { String.format(Locale.US, "%.2f", it) } ?: "null",
                    rec.p95RoundTripMs?.let { String.format(Locale.US, "%.2f", it) } ?: "null",
                    rec.p95Status.name,
                    rec.estimatedClockDriftPpm?.let { String.format(Locale.US, "%.1f", it) } ?: "null",
                    rec.correlationPeak,
                    rec.trialCount,
                    rec.xrunCount,
                    rec.measuredInputBufferMs?.let { String.format(Locale.US, "%.2f", it) } ?: "null",
                    rec.measuredOutputBufferMs?.let { String.format(Locale.US, "%.2f", it) } ?: "null",
                    wallMs,
                    cpuMs,
                    rec.actualRoutedDeviceName ?: routeLabel,
                    rec.verdict.name,
                    rec.honestySummary,
                ),
            )
            Thread.sleep(600L)
        }

        // Live P1 Off-Thread Environment Analyzer smoke capture (2.0 s volatile RAM only; zero disk write)
        val p1Sr = 48_000
        val minIn = android.media.AudioRecord.getMinBufferSize(
            p1Sr,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_FLOAT,
        )
        if (minIn > 0) {
            val analyzer = OffThreadEnvironmentAnalyzer(sampleRateHz = p1Sr)
            var rec: android.media.AudioRecord? = null
            val chunk = FloatArray(512)
            try {
                rec = android.media.AudioRecord.Builder()
                    .setAudioSource(android.media.MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                            .setSampleRate(p1Sr)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build(),
                    )
                    .setBufferSizeInBytes(max(minIn, 2048 * 4))
                    .build()
                if (rec.state == android.media.AudioRecord.STATE_INITIALIZED) {
                    analyzer.start()
                    rec.startRecording()
                    val tEnd = System.nanoTime() + 2_000_000_000L
                    while (System.nanoTime() < tEnd) {
                        val n = rec.read(chunk, 0, chunk.size, android.media.AudioRecord.READ_BLOCKING)
                        if (n <= 0) break
                        analyzer.submitFromAudioThread(chunk, n)
                    }
                    Thread.sleep(150L)
                    val snap = analyzer.snapshot.value
                    val inDev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        runCatching { rec.routedDevice?.let { "${it.productName}(type=${it.type})" } }.getOrNull() ?: "unknown"
                    } else {
                        "unknown"
                    }
                    Log.i(
                        TAG,
                        String.format(
                            Locale.US,
                            "PHASE3_P1 sr=%d inDev=%s frames=%d dropped=%d lowDb=%.2f midDb=%.2f highDb=%.2f totalDb=%.2f floorDb=%.2f domHz=%.1f profile=%s spl=%s",
                            snap.sampleRateHz,
                            inDev,
                            snap.framesProcessed,
                            snap.droppedSamplesFromAudioThread,
                            snap.lowBandDbfs,
                            snap.midBandDbfs,
                            snap.highBandDbfs,
                            snap.totalDbfs,
                            snap.estimatedNoiseFloorDbfs,
                            snap.dominantBinHz,
                            snap.profile.name,
                            snap.absoluteSplStatus,
                        ),
                    )
                }
            } finally {
                chunk.fill(0.0f)
                analyzer.stopAndRelease()
                runCatching { rec?.stop(); rec?.release() }
            }
        }
    }

    companion object {
        const val ACTION_RUN = "com.horus.audiocompanion.DEBUG_RUN_LIVE_VERIFICATION"
        const val ACTION_RUN_PHASE3_ABBA = "com.horus.audiocompanion.DEBUG_RUN_PHASE3_ABBA"
        private const val TAG = "HORUS_LIVE_VERIFY"
    }
}
