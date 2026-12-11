package com.horus.audiocompanion.audio.boost

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import com.horus.audiocompanion.service.HorusMediaNotificationListener

data class BroadcastValidationResult(
    val allowed: Boolean,
    val reason: String,
)

/**
 * Pure JVM-testable verifier for third-party `ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION` broadcasts (Task 6).
 *
 * Defends against spoofed / stale broadcasts by requiring:
 *  1) Valid package syntax, non-zero session ID, and != HORUS own package,
 *  2) Installed package on device,
 *  3) Verifiable active OS playback via `AudioManager.getActivePlaybackConfigurations()`
 *     (or explicitly verified active media package), AND
 *  4) Passing the sliding-window [BroadcastRateLimiter].
 */
interface PlaybackActivitySource {
    fun hasActiveAudioPlayback(): Boolean
    fun activeMediaNotificationPackages(): Set<String>
    fun isPackageInstalled(packageName: String): Boolean
}

class AndroidPlaybackActivitySource(private val context: Context) : PlaybackActivitySource {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    override fun hasActiveAudioPlayback(): Boolean = runCatching {
        val configs = audioManager.activePlaybackConfigurations
        if (configs.isEmpty()) return@runCatching false
        configs.any { cfg ->
            val usage = cfg.audioAttributes?.usage ?: AudioAttributes.USAGE_UNKNOWN
            usage == AudioAttributes.USAGE_MEDIA ||
                usage == AudioAttributes.USAGE_GAME ||
                usage == AudioAttributes.USAGE_UNKNOWN ||
                usage == AudioAttributes.USAGE_ASSISTANT ||
                usage == AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
        }
    }.getOrDefault(false)

    override fun activeMediaNotificationPackages(): Set<String> =
        HorusMediaNotificationListener.activeMediaPackages.value

    override fun isPackageInstalled(packageName: String): Boolean = runCatching {
        context.packageManager.getPackageInfo(packageName, 0)
        true
    }.getOrDefault(false)
}

class SpoofedBroadcastValidator(
    private val activitySource: PlaybackActivitySource,
    private val rateLimiter: BroadcastRateLimiter = BroadcastRateLimiter(maxEventsPerWindow = 12, windowMs = 10_000L),
    private val ownPackageName: String = "com.horus.audiocompanion",
) {
    private val validPackageRegex = Regex("""^[a-zA-Z][a-zA-Z0-9_]*(\.[a-zA-Z0-9_]+)+$""")

    fun validateOpenSession(
        packageName: String?,
        sessionId: Int,
        nowMs: Long = System.currentTimeMillis(),
    ): BroadcastValidationResult {
        if (!rateLimiter.allow(nowMs)) {
            return BroadcastValidationResult(
                allowed = false,
                reason = "Rate limited: too many session broadcasts in sliding window",
            )
        }
        val pkg = packageName?.trim().orEmpty()
        if (pkg.isEmpty() || !validPackageRegex.matches(pkg)) {
            return BroadcastValidationResult(
                allowed = false,
                reason = "Malformed package name '$pkg' in session broadcast",
            )
        }
        if (sessionId <= 0) {
            return BroadcastValidationResult(
                allowed = false,
                reason = "Invalid audioSessionId=$sessionId (must be > 0)",
            )
        }
        if (pkg == ownPackageName) {
            return BroadcastValidationResult(
                allowed = false,
                reason = "Own HORUS package uses Tier-1 PCM DSP; skipped native AudioEffect",
            )
        }
        if (!activitySource.isPackageInstalled(pkg)) {
            return BroadcastValidationResult(
                allowed = false,
                reason = "Spoofed broadcast rejected: package '$pkg' is not installed",
            )
        }
        val hasOsPlayback = activitySource.hasActiveAudioPlayback()
        val mediaNotifPkgs = activitySource.activeMediaNotificationPackages()
        val inMediaNotif = pkg in mediaNotifPkgs
        if (!hasOsPlayback && !inMediaNotif) {
            return BroadcastValidationResult(
                allowed = false,
                reason = "Spoofed or stale broadcast rejected: '$pkg' has no active playback in AudioManager.getActivePlaybackConfigurations()",
            )
        }
        val verifySource = when {
            hasOsPlayback && inMediaNotif -> "Verified via activePlaybackConfigurations + active MediaSession notification"
            hasOsPlayback -> "Verified via AudioManager.getActivePlaybackConfigurations()"
            else -> "Verified via active MediaSession notification"
        }
        return BroadcastValidationResult(allowed = true, reason = verifySource)
    }
}
