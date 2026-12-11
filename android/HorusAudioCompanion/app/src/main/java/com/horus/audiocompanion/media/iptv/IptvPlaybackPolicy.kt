package com.horus.audiocompanion.media.iptv

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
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
    const val LIVE_MIN_BUFFER_MS = 15_000
    const val LIVE_MAX_BUFFER_MS = 45_000
    const val LIVE_BUFFER_FOR_PLAYBACK_MS = 1_500
    const val LIVE_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 3_000
    const val LIVE_BACK_BUFFER_MS = 5_000

    fun sanitizeUserAgent(raw: String?): String =
        raw?.trim()
            ?.filter { it.code >= 0x20 && it.code != 0x7F }
            ?.take(180)
            ?.ifBlank { StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT }
            ?: StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT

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
    fun createHttpDataSourceFactory(customUserAgent: String? = null): DefaultHttpDataSource.Factory =
        DefaultHttpDataSource.Factory()
            .setUserAgent(sanitizeUserAgent(customUserAgent))
            .setConnectTimeoutMs(10_000)
            .setReadTimeoutMs(15_000)
            .setAllowCrossProtocolRedirects(true)

    fun isCleartextHttpUrl(url: String?): Boolean =
        url?.trim()?.startsWith("http://", ignoreCase = true) == true

    /**
     * Returns true when a valid user IPTV URL uses unencrypted `http://` and the user has
     * not yet opted in to cleartext IPTV playback. `https://` never requires extra consent.
     */
    fun requiresCleartextConsent(url: String?, userConsentedCleartext: Boolean): Boolean {
        val clean = url?.trim().orEmpty()
        if (!HorusIptvParser.isSafeStreamUrl(clean)) return false
        return isCleartextHttpUrl(clean) && !userConsentedCleartext
    }

    fun isAllowedPlaybackUrl(url: String?, userConsentedCleartext: Boolean): Boolean {
        val clean = url?.trim().orEmpty()
        if (!HorusIptvParser.isSafeStreamUrl(clean)) return false
        return !isCleartextHttpUrl(clean) || userConsentedCleartext
    }
}
