package com.horus.audiocompanion.engine

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Bounded in-memory ring-buffer logger for on-device diagnostics.
 * Automatically redacts passwords, tokens, and authorization secrets before storage.
 */
object HorusLog {
    private const val MAX_ENTRIES = 250
    private val entries = ArrayDeque<String>(MAX_ENTRIES)
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val SECRET_KEY_VALUE_RE = Regex(
        """(?i)\b(password|passwd|pwd|token|api[_-]?key|secret|authorization)\s*([=:])\s*([^\s&;,]+)""",
    )
    private val BEARER_RE = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+""")

    fun redactSecrets(message: String): String {
        val pass1 = SECRET_KEY_VALUE_RE.replace(message) { m ->
            "${m.groupValues[1]}${m.groupValues[2]}[REDACTED]"
        }
        return BEARER_RE.replace(pass1, "Bearer [REDACTED]")
    }

    @Synchronized
    fun log(tag: String, message: String) {
        val ts = fmt.format(Date())
        val safe = redactSecrets(message)
        if (entries.size >= MAX_ENTRIES) entries.removeFirst()
        entries.addLast("$ts [$tag] $safe")
    }

    @Synchronized
    fun dump(): List<String> = entries.toList()

    @Synchronized
    fun exportText(): String = entries.joinToString("\n")
}
