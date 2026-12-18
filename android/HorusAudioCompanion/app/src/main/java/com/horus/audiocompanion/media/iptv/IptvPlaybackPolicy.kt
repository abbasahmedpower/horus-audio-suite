package com.horus.audiocompanion.media.iptv

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl

sealed class FailoverAction {
    data class RetryCurrent(val url: String, val delayMs: Long, val attempt: Int, val maxAttempts: Int) : FailoverAction()
    data class SwitchToBackup(val backupUrl: String, val candidateIndex: Int) : FailoverAction()
    data class Exhausted(val reason: String) : FailoverAction()
}

/**
 * Pure JVM-testable stream retry + exponential backoff + backup-stream failover coordinator.
 * Filters every candidate URL through [HorusIptvParser.isSafeStreamUrl] (rejects javascript:/file:/data:).
 */
class StreamFailoverCoordinator(
    primaryUrl: String,
    backupUrls: List<String> = emptyList(),
    private val baseDelayMs: Long = 1_500L,
    private val maxDelayMs: Long = 16_000L,
    private val maxAttemptsPerUrl: Int = 3,
) {
    val candidates: List<String> = buildList {
        if (HorusIptvParser.isSafeStreamUrl(primaryUrl)) add(primaryUrl.trim())
        backupUrls.forEach { u ->
            val trimmed = u.trim()
            if (HorusIptvParser.isSafeStreamUrl(trimmed) && trimmed !in this) add(trimmed)
        }
    }

    private var candidateIndex = 0
    private var backoff = StreamReconnectBackoff(baseDelayMs, maxDelayMs, maxAttemptsPerUrl)

    fun currentUrl(): String? = candidates.getOrNull(candidateIndex)

    fun onConnected() {
        backoff.markConnected()
    }

    fun onStreamError(errorSummary: String): FailoverAction {
        val current = currentUrl() ?: return FailoverAction.Exhausted("No valid http/https stream URL")
        val delayMs = backoff.onDisconnect()
        if (delayMs != null) {
            return FailoverAction.RetryCurrent(
                url = current,
                delayMs = delayMs,
                attempt = backoff.attempts,
                maxAttempts = backoff.maxAttempts,
            )
        }
        if (candidateIndex + 1 < candidates.size) {
            candidateIndex += 1
            backoff = StreamReconnectBackoff(baseDelayMs, maxDelayMs, maxAttemptsPerUrl)
            return FailoverAction.SwitchToBackup(
                backupUrl = candidates[candidateIndex],
                candidateIndex = candidateIndex,
            )
        }
        return FailoverAction.Exhausted(
            "All ${candidates.size} stream endpoint(s) exhausted: $errorSummary",
        )
    }
}

/**
 * Live-tuned ExoPlayer LoadControl & HTTP DataSource factory with custom per-playlist User-Agent.
 */
object IptvPlaybackPolicy {
    const val LIVE_MIN_BUFFER_MS = 12_000
    const val LIVE_MAX_BUFFER_MS = 45_000
    const val LIVE_BUFFER_FOR_PLAYBACK_MS = 1_200
    const val LIVE_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 2_500
    const val LIVE_BACK_BUFFER_MS = 5_000
    const val HTTP_CONNECT_TIMEOUT_MS = 12_000
    const val HTTP_READ_TIMEOUT_MS = 15_000

    fun sanitizeUserAgent(raw: String?): String =
        raw?.trim()
            ?.filter { it.code >= 0x20 && it.code != 0x7F && it != '\r' && it != '\n' }
            ?.take(180)
            ?.ifBlank { StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT }
            ?: StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT

    fun sanitizeHeaderValue(raw: String?): String? =
        raw?.trim()
            ?.takeIf { it.isNotEmpty() && !it.contains('\r') && !it.contains('\n') && it.none { c -> c.code < 0x20 || c.code == 0x7F } }
            ?.take(512)

    fun buildChannelRequestHeaders(
        userAgent: String? = null,
        referer: String? = null,
    ): Map<String, String> {
        val out = linkedMapOf<String, String>()
        out["User-Agent"] = sanitizeUserAgent(userAgent)
        sanitizeHeaderValue(referer)?.let { ref ->
            if (HorusIptvParser.isSafeStreamUrl(ref)) {
                out["Referer"] = ref
            }
        }
        return out
    }

    @OptIn(UnstableApi::class)
    fun createLiveLoadControl(): DefaultLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            LIVE_MIN_BUFFER_MS,
            LIVE_MAX_BUFFER_MS,
            LIVE_BUFFER_FOR_PLAYBACK_MS,
            LIVE_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
        )
        .setBackBuffer(LIVE_BACK_BUFFER_MS, /* retainBackBufferFromKeyframe = */ true)
        .build()

    @OptIn(UnstableApi::class)
    fun createHttpDataSourceFactory(
        customUserAgent: String? = null,
        perChannelHeaders: Map<String, String> = emptyMap(),
    ): DefaultHttpDataSource.Factory {
        val factory = DefaultHttpDataSource.Factory()
            .setUserAgent(sanitizeUserAgent(customUserAgent))
            .setConnectTimeoutMs(HTTP_CONNECT_TIMEOUT_MS)
            .setReadTimeoutMs(HTTP_READ_TIMEOUT_MS)
            .setAllowCrossProtocolRedirects(true)
        val safeHeaders = linkedMapOf<String, String>()
        perChannelHeaders.forEach { (k, v) ->
            if (k.equals("User-Agent", ignoreCase = true) || k.equals("Referer", ignoreCase = true)) {
                sanitizeHeaderValue(v)?.let { clean -> safeHeaders[k] = clean }
            }
        }
        if (safeHeaders.isNotEmpty()) {
            factory.setDefaultRequestProperties(safeHeaders)
        }
        return factory
    }

    @OptIn(UnstableApi::class)
    fun createPerChannelDataSourceFactory(
        context: Context,
        customUserAgent: String? = null,
    ): DataSource.Factory {
        val baseFactory = DefaultDataSource.Factory(context, createHttpDataSourceFactory(customUserAgent))
        return DataSource.Factory {
            val delegate = baseFactory.createDataSource()
            object : DataSource {
                override fun addTransferListener(transferListener: TransferListener) {
                    delegate.addTransferListener(transferListener)
                }

                override fun open(dataSpec: DataSpec): Long {
                    val scheme = dataSpec.uri.scheme?.lowercase()
                    val active = HorusIptvRepository.state.value.activeChannel
                    val patched = if ((scheme == "http" || scheme == "https") &&
                        active != null &&
                        active.streamUrl == dataSpec.uri.toString()
                    ) {
                        val headers = buildChannelRequestHeaders(
                            userAgent = active.httpUserAgent,
                            referer = active.httpReferrer,
                        )
                        if (headers.isNotEmpty()) dataSpec.withAdditionalHeaders(headers) else dataSpec
                    } else {
                        dataSpec
                    }
                    return delegate.open(patched)
                }

                override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
                    delegate.read(buffer, offset, length)

                override fun getUri(): Uri? = delegate.uri

                override fun getResponseHeaders(): MutableMap<String, MutableList<String>> =
                    delegate.responseHeaders

                override fun close() = delegate.close()
            }
        }
    }
}
