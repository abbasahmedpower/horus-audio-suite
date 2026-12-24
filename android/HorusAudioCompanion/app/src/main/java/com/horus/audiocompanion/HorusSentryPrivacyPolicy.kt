package com.horus.audiocompanion

import android.content.Context
import com.horus.audiocompanion.engine.HorusLog

/**
 * R12-SEC01: Privacy-first telemetry consent & PII scrubbing policy for Sentry.
 * - Crash reporting defaults to OPT-OUT (`false`) until explicitly enabled by the user.
 * - Scrubs credentials, bearer tokens, MAC addresses, sensitive headers, and private storage paths.
 */
object HorusSentryPrivacyPolicy {
    const val PREFS_NAME: String = "horus_privacy_prefs"
    const val KEY_OPT_IN_CRASH_REPORTING: String = "opt_in_crash_reporting"

    private val PRIVATE_PATH_REGEX = Regex(
        """(/data/(?:user/\d+|data)/[^\s"'<>]+|/storage/emulated/\d+/[^\s"'<>]+)""",
        RegexOption.IGNORE_CASE,
    )

    private val SENSITIVE_KEY_REGEX = Regex(
        """(authorization|cookie|set-cookie|token|password|passwd|pass|secret|api[_-]?key|dsn|mac|address|xtream)""",
        RegexOption.IGNORE_CASE,
    )

    fun isCrashReportingOptedIn(context: Context): Boolean = runCatching {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_OPT_IN_CRASH_REPORTING, false)
    }.getOrDefault(false)

    fun setCrashReportingOptIn(context: Context, optedIn: Boolean) {
        runCatching {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_OPT_IN_CRASH_REPORTING, optedIn)
                .apply()
        }
    }

    fun isSensitiveKey(key: String?): Boolean {
        if (key.isNullOrBlank()) return false
        return SENSITIVE_KEY_REGEX.containsMatchIn(key)
    }

    fun scrubString(input: String?): String? {
        if (input == null) return null
        val afterSecrets = HorusLog.redactSecrets(input)
        return PRIVATE_PATH_REGEX.replace(afterSecrets, "[REDACTED_PATH]")
    }

    fun scrubHeaders(headers: Map<String, String>?): Map<String, String> {
        if (headers.isNullOrEmpty()) return emptyMap()
        return buildMap {
            headers.forEach { (k, v) ->
                if (isSensitiveKey(k)) {
                    put(k, "[REDACTED]")
                } else {
                    put(k, scrubString(v).orEmpty())
                }
            }
        }
    }
}
