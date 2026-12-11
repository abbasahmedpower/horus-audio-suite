package com.horus.audiocompanion

import com.horus.audiocompanion.ui.HorusSection

sealed class ExternalAudioUriResolution {
    data class Allowed(
        val uriString: String,
        val scheme: String,
        val requiresStoragePermission: Boolean,
        val displayFallbackTitle: String,
    ) : ExternalAudioUriResolution()

    data class Rejected(val reason: String) : ExternalAudioUriResolution()
}

/**
 * Pure JVM-testable validator for ACTION_VIEW external audio intents (`content://` & `file://`).
 * `content://` URIs rely strictly on Android's per-URI `FLAG_GRANT_READ_URI_PERMISSION`
 * and NEVER require `READ_EXTERNAL_STORAGE` or `READ_MEDIA_AUDIO`.
 */
object ExternalAudioIntentResolver {
    private const val MAX_URI_LENGTH = 2048
    private val FORBIDDEN_FILE_PREFIXES = listOf("/data/data/", "/data/user/", "/proc/", "/sys/")

    fun isSafeMediaUri(uriString: String?): Boolean {
        val raw = uriString?.trim().orEmpty()
        if (raw.isEmpty() || raw.length > MAX_URI_LENGTH) return false
        if (raw.any { it.code < 0x20 || it.code == 0x7F }) return false
        val scheme = raw.substringBefore(':', missingDelimiterValue = "").lowercase()
        if (scheme !in setOf("content", "file", "http", "https")) return false
        if (scheme == "file") {
            val lower = raw.lowercase()
            if (lower.contains("/../") || lower.endsWith("/..") || lower.contains("%2e%2e")) return false
            val pathPart = lower.removePrefix("file://")
            if (FORBIDDEN_FILE_PREFIXES.any { pathPart.startsWith(it) }) return false
        }
        return true
    }

    fun resolve(action: String?, uriString: String?, mimeType: String?): ExternalAudioUriResolution {
        if (action != "android.intent.action.VIEW") {
            return ExternalAudioUriResolution.Rejected("Unsupported action: ${action ?: "<null>"}")
        }
        val raw = uriString?.trim().orEmpty()
        if (raw.isEmpty()) {
            return ExternalAudioUriResolution.Rejected("Missing audio URI")
        }
        if (raw.length > MAX_URI_LENGTH) {
            return ExternalAudioUriResolution.Rejected("URI exceeds maximum safe length ($MAX_URI_LENGTH)")
        }
        if (raw.any { it.code < 0x20 || it.code == 0x7F }) {
            return ExternalAudioUriResolution.Rejected("Control characters in URI")
        }
        val scheme = raw.substringBefore(':', missingDelimiterValue = "").lowercase()
        if (scheme != "content" && scheme != "file") {
            return ExternalAudioUriResolution.Rejected("Unsupported URI scheme '$scheme' (only content:// and file:// allowed)")
        }
        if (scheme == "file" && !isSafeMediaUri(raw)) {
            return ExternalAudioUriResolution.Rejected("Unsafe or restricted file:// path rejected")
        }
        if (!mimeType.isNullOrBlank() && !mimeType.startsWith("audio/", ignoreCase = true) && mimeType != "*/*") {
            return ExternalAudioUriResolution.Rejected("Unsupported MIME type: $mimeType")
        }
        val fallbackTitle = raw.substringAfterLast('/')
            .substringBefore('?')
            .ifBlank { "External Audio" }
        return ExternalAudioUriResolution.Allowed(
            uriString = raw,
            scheme = scheme,
            requiresStoragePermission = false,
            displayFallbackTitle = fallbackTitle,
        )
    }

    fun shouldDismissSheet(dragOffsetPx: Float, dismissThresholdPx: Float): Boolean =
        dragOffsetPx.isFinite() && dismissThresholdPx > 0f && dragOffsetPx >= dismissThresholdPx
}

data class NavigationIntentDecision(
    val skipQuickBoost: Boolean,
    val openSettings: Boolean,
    val targetSection: HorusSection?,
)

/**
 * Pure JVM-testable router for `QuickPanelActivity.EXTRA_TARGET_TAB` -> `MainActivity`.
 * Guarantees QuickPanel Settings gear opens Settings (`openSettings = true`), never Home.
 */
object HorusNavigationIntentRouter {
    fun resolve(skipQuickBoostExtra: Boolean, targetTab: String?): NavigationIntentDecision =
        when (targetTab?.trim()?.lowercase()) {
            "settings" -> NavigationIntentDecision(
                skipQuickBoost = true,
                openSettings = true,
                targetSection = null,
            )
            "music", "player" -> NavigationIntentDecision(
                skipQuickBoost = true,
                openSettings = false,
                targetSection = HorusSection.MUSIC,
            )
            "video" -> NavigationIntentDecision(
                skipQuickBoost = true,
                openSettings = false,
                targetSection = HorusSection.VIDEO,
            )
            "studio", "boost", "home" -> NavigationIntentDecision(
                skipQuickBoost = true,
                openSettings = false,
                targetSection = HorusSection.STUDIO,
            )
            "live" -> NavigationIntentDecision(
                skipQuickBoost = true,
                openSettings = false,
                targetSection = HorusSection.LIVE,
            )
            "devices", "earbuds" -> NavigationIntentDecision(
                skipQuickBoost = true,
                openSettings = false,
                targetSection = HorusSection.DEVICES,
            )
            else -> NavigationIntentDecision(
                skipQuickBoost = skipQuickBoostExtra,
                openSettings = false,
                targetSection = null,
            )
        }
}
