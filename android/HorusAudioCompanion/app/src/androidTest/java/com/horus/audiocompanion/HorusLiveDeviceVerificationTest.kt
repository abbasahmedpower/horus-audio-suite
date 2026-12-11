package com.horus.audiocompanion

import android.content.ContentUris
import android.media.AudioAttributes
import android.media.AudioFormat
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
import androidx.test.platform.app.InstrumentationRegistry
import com.horus.audiocompanion.audio.anc.DualMicrophoneAcquisition
import com.horus.audiocompanion.audio.anc.HorusLatencyLabMeasurer
import com.horus.audiocompanion.audio.anc.LatencyLabStoreCodec
import com.horus.audiocompanion.audio.boost.HorusBoostProbeSuite
import com.horus.audiocompanion.audio.boost.HorusDeviceTruthProbeRunner
import com.horus.audiocompanion.data.HorusTextNormalizer
import com.horus.audiocompanion.data.LocalAudioLibraryFilter
import com.horus.audiocompanion.data.LocalAudioLibraryRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real-hardware verification suite executed on authorized Xiaomi Redmi Note 13 Pro (qwwkus4tca9xvwj7).
 * Produces raw measured numbers (never fabricated) for:
 *  - Phase 1: Per-Device Truth Probe + Session-0 multi-gain ladder (0 / +3 / +6 / +12 dB) + HORUS PCM probe
 *  - Phase 3: Latency Lab loopback impulse + DualMicrophoneAcquisition probe
 *  - Phase 4: >= 10 real device media files inspected via MediaExtractor + MediaCodecList + MediaMetadataRetriever
 *  - Phase 5: Live MediaStore Audio & Video scan + Arabic normalization search verification
 */
class HorusLiveDeviceVerificationTest {

    private val tag = "HORUS_LIVE_VERIFY"

    @Test
    fun phase1_boostTruthProbeAndSessionZeroLadder() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val out = StringBuilder()
        out.appendLine("DEVICE=${Build.MANUFACTURER}|${Build.MODEL}|Android${Build.VERSION.RELEASE}|SDK${Build.VERSION.SDK_INT}|${Build.DISPLAY}")

        // 1A. Owned HORUS PCM DSP Probe (0, +3, +6, +12 dB) + ISP True-Peak
        val pcmPoints = HorusBoostProbeSuite.runOwnedPcmProbe(listOf(0.0f, 3.0f, 6.0f, 12.0f))
        val isp = HorusBoostProbeSuite.runTruePeakIntersampleProbe()
        pcmPoints.forEach { p ->
            val line = String.format(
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
            )
            Log.i(tag, line)
            out.appendLine(line)
        }
        val ispLine = String.format(
            Locale.US,
            "HORUS_PCM_ISP req=%.1fdB peak=%.2fdBFS tp=%.2fdBTP ispOver=%.2fdB gr=%.2fdB clip=%s pass=%s",
            isp.requestedGainDb,
            isp.samplePeakDbfs,
            isp.truePeakDbfs,
            isp.intersampleOvershootDb,
            isp.limiterGainReductionDb,
            isp.clippingDetected,
            isp.passed,
        )
        Log.i(tag, ispLine)
        out.appendLine(ispLine)

        // 1B. Official Per-Device Truth Probe (ownSession LE, Session-0 LE, ownSession DynamicsProcessing)
        val rec = HorusDeviceTruthProbeRunner.runForCurrentRoute(ctx, "Phone Speaker", 6.0f)
        listOf(rec.ownSessionLoudness, rec.globalSessionZeroLoudness, rec.dynamicsProcessing).forEach { ev ->
            val line = String.format(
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
            )
            Log.i(tag, line)
            out.appendLine(line)
        }

        // 1C. Explicit Session-0 multi-gain ladder (0, +3, +6, +12 dB) on safe -30 dBFS 997 Hz sine
        val ladderLines = measureSessionZeroLadder(listOf(0.0f, 3.0f, 6.0f, 12.0f))
        ladderLines.forEach {
            Log.i(tag, it)
            out.appendLine(it)
        }

        File(ctx.cacheDir, "phase1_boost_truth.txt").writeText(out.toString(), Charsets.UTF_8)
        assertTrue("HORUS owned PCM probe must pass on physical device", pcmPoints.all { it.passed } && isp.passed)
    }

    @Test
    fun phase3_latencyLabAndDualMicPhoneSpeaker() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val out = StringBuilder()

        val measurer = HorusLatencyLabMeasurer(ctx)
        val record = measurer.measureActiveRouteLoopback(sampleRateHz = 48_000)
        val json = LatencyLabStoreCodec.encodeMap(mapOf(record.storageKey to record))
        Log.i(tag, "LATENCY_LAB_SUMMARY ${record.honestySummary}")
        Log.i(tag, "LATENCY_LAB_JSON $json")
        out.appendLine("LATENCY_LAB_JSON=$json")

        val dual = DualMicrophoneAcquisition(ctx).probeSimultaneousCapture(sampleRateHz = 48_000)
        val dualLine = "DUAL_MIC status=${dual.status.name} builtIn=${dual.builtInStream.deviceLabel}(id=${dual.builtInStream.deviceId},opened=${dual.builtInStream.opened}) headset=${dual.headsetStream.deviceLabel}(id=${dual.headsetStream.deviceId},opened=${dual.headsetStream.opened}) dup=${dual.duplicateStreamDetected} hfpDrop=${dual.hfpDroppedA2dp} detail=${dual.detail}"
        Log.i(tag, dualLine)
        out.appendLine(dualLine)

        File(ctx.cacheDir, "phase3_latency_lab.txt").writeText(out.toString(), Charsets.UTF_8)
    }

    @Test
    fun phase4_videoMatrixTenRealFiles() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val out = StringBuilder()
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
        )
        val codecs = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder }
        val rows = mutableListOf<String>()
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
            var count = 0
            while (c.moveToNext() && count < 12) {
                val id = c.getLong(idIdx)
                val name = c.getString(nameIdx) ?: "unknown_$id"
                val containerMime = c.getString(mimeIdx) ?: "unknown"
                val sizeBytes = c.getLong(sizeIdx)
                val durMs = c.getLong(durIdx)
                if (sizeBytes <= 0L) continue
                val uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)

                var videoMime = "none"
                var audioMime = "none"
                var width = 0
                var height = 0
                var sampleRate = 0
                var channels = 0
                var extractOk = false
                var extractErr = ""
                val ex = MediaExtractor()
                try {
                    ex.setDataSource(ctx, uri, null)
                    extractOk = true
                    for (t in 0 until ex.trackCount) {
                        val fmt = ex.getTrackFormat(t)
                        val m = fmt.getString(MediaFormat.KEY_MIME) ?: continue
                        if (m.startsWith("video/") && videoMime == "none") {
                            videoMime = m
                            width = if (fmt.containsKey(MediaFormat.KEY_WIDTH)) fmt.getInteger(MediaFormat.KEY_WIDTH) else 0
                            height = if (fmt.containsKey(MediaFormat.KEY_HEIGHT)) fmt.getInteger(MediaFormat.KEY_HEIGHT) else 0
                        } else if (m.startsWith("audio/") && audioMime == "none") {
                            audioMime = m
                            sampleRate = if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) else 0
                            channels = if (fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 0
                        }
                    }
                } catch (t: Throwable) {
                    extractErr = t.message ?: t.javaClass.simpleName
                } finally {
                    runCatching { ex.release() }
                }

                val isSwCodec: (android.media.MediaCodecInfo) -> Boolean = { ci ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ci.isSoftwareOnly else ci.name.startsWith("OMX.google.") || ci.name.startsWith("c2.android.")
                }
                val hwDec = codecs.firstOrNull { ci -> ci.supportedTypes.any { it.equals(videoMime, true) } && !isSwCodec(ci) }?.name ?: "none"
                val swDec = codecs.firstOrNull { ci -> ci.supportedTypes.any { it.equals(videoMime, true) } && isSwCodec(ci) }?.name ?: "none"
                var frameDecoded = false
                val mmr = MediaMetadataRetriever()
                try {
                    mmr.setDataSource(ctx, uri)
                    val bmp = mmr.getFrameAtTime(0L)
                    frameDecoded = bmp != null
                    bmp?.recycle()
                } catch (_: Throwable) {
                } finally {
                    runCatching { mmr.release() }
                }

                val safeName = name.replace("|", "_").replace("\n", " ").take(48)
                val line = "VIDEO_ROW idx=${count + 1}|name=$safeName|container=$containerMime|sizeKB=${sizeBytes / 1024}|durMs=$durMs|vMime=$videoMime|res=${width}x${height}|aMime=$audioMime|aSr=$sampleRate|aCh=$channels|hwDec=$hwDec|swDec=$swDec|extractOk=$extractOk|frameOk=$frameDecoded|err=$extractErr"
                Log.i(tag, line)
                rows += line
                out.appendLine(line)
                count++
            }
        }
        File(ctx.cacheDir, "phase4_video_matrix.txt").writeText(out.toString(), Charsets.UTF_8)
        assertTrue("Expected at least 10 real video files on device, got ${rows.size}", rows.size >= 10)
    }

    @Test
    fun phase5_musicAndVideoLibraryLiveScanAndArabicSearch() = runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val repo = LocalAudioLibraryRepository(ctx)
        val t0 = System.currentTimeMillis()
        val tracks = repo.scanDeviceLibrary()
        val tAudioMs = System.currentTimeMillis() - t0
        val t1 = System.currentTimeMillis()
        val videos = repo.scanDeviceVideos()
        val tVideoMs = System.currentTimeMillis() - t1

        val zeroDurRecovered = tracks.count { it.durationMs == 0L }
        val arabicMatches = LocalAudioLibraryFilter.filterTracks(tracks, "قران").size +
            LocalAudioLibraryFilter.filterTracks(tracks, "سورة").size
        val normCheck1 = HorusTextNormalizer.normalize("أحمد") == HorusTextNormalizer.normalize("احمد")
        val normCheck2 = HorusTextNormalizer.normalize("مدرسة") == HorusTextNormalizer.normalize("مدرسه")
        val normCheck3 = HorusTextNormalizer.normalize("كِتَاب") == HorusTextNormalizer.normalize("كتاب")

        val summary = "LIBRARY_LIVE audioPerm=${repo.hasReadAudioPermission()} videoPerm=${repo.getVideoPermissionState().name} audioCount=${tracks.size} audioScanMs=$tAudioMs zeroDurCount=$zeroDurRecovered videoCount=${videos.size} videoScanMs=$tVideoMs arabicSampleHits=$arabicMatches normChecks=$normCheck1/$normCheck2/$normCheck3"
        Log.i(tag, summary)
        File(ctx.cacheDir, "phase5_library_live.txt").writeText(summary + "\n", Charsets.UTF_8)
        assertTrue(normCheck1 && normCheck2 && normCheck3)
        assertTrue("Expected live MediaStore audio tracks > 0", tracks.isNotEmpty())
    }

    private fun measureSessionZeroLadder(gainsDb: List<Float>): List<String> {
        val results = mutableListOf<String>()
        val sr = 48000
        val minBuf = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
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
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(max(minBuf, 4096))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            val ownSid = track.audioSessionId
            track.play()
            toneThread = Thread({
                val buf = ShortArray(1024)
                var phase = 0
                val amp = 1036.0 // -30 dBFS
                while (keep.get()) {
                    for (i in buf.indices) {
                        buf[i] = (amp * sin(2.0 * PI * 997.0 * (phase + i) / sr)).toInt().toShort()
                    }
                    phase += buf.size
                    runCatching { track.write(buf, 0, buf.size) }
                }
            }, "HorusSession0LadderTone").apply { start() }
            Thread.sleep(200)

            le = LoudnessEnhancer(0)
            vis = Visualizer(0).apply {
                captureSize = Visualizer.getCaptureSizeRange()[1].coerceAtMost(1024)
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
                results += String.format(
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
        } catch (t: Throwable) {
            results += "SESSION0_LADDER_ERROR ${t.javaClass.simpleName}: ${t.message}"
        } finally {
            keep.set(false)
            runCatching { toneThread?.join(300) }
            runCatching { vis?.enabled = false; vis?.release() }
            runCatching { le?.enabled = false; le?.release() }
            runCatching { track?.stop(); track?.release() }
        }
        return results
    }

    private fun measureVisRms(vis: Visualizer): Float? {
        val wave = ByteArray(vis.captureSize)
        var sumSq = 0.0
        var count = 0
        repeat(6) {
            if (vis.getWaveForm(wave) == Visualizer.SUCCESS) {
                for (b in wave) {
                    val norm = ((b.toInt() and 0xFF) - 128) / 128.0
                    sumSq += norm * norm
                    count++
                }
            }
            Thread.sleep(25)
        }
        if (count == 0) return null
        val rms = sqrt(sumSq / count).toFloat()
        return if (rms > 1e-5f) 20f * log10(rms) else -100f
    }
}
