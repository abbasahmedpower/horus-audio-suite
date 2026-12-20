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
        """(?i)\b(username|user|password|passwd|pass|pwd|token|auth|api[_-]?key|key|secret|authorization)\s*([=:])\s*([^\s&;,]+)""",
    )
    private val BEARER_RE = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+""")
    private val URL_USERINFO_RE = Regex("""(?i)(https?://)([^/\s@]+)@""")
    private val MAC_RE = Regex("""\b(?:[0-9A-Fa-f]{2}[:-]){5}[0-9A-Fa-f]{2}\b""")
    private val XTREAM_PATH_CRED_RE = Regex("""(?i)(/(?:live|movie|series)/)([^/\s]+)/([^/\s]+)/""")

    fun redactSecrets(message: String): String {
        val pass0 = URL_USERINFO_RE.replace(message) { m ->
            "${m.groupValues[1]}[REDACTED]@"
        }
        val pass1 = SECRET_KEY_VALUE_RE.replace(pass0) { m ->
            "${m.groupValues[1]}${m.groupValues[2]}[REDACTED]"
        }
        val pass2 = BEARER_RE.replace(pass1, "Bearer [REDACTED]")
        val pass3 = XTREAM_PATH_CRED_RE.replace(pass2) { m ->
            "${m.groupValues[1]}[REDACTED]/[REDACTED]/"
        }
        return MAC_RE.replace(pass3) { m ->
            val tail = m.value.takeLast(5).uppercase(Locale.US).replace('-', ':')
            "XX:XX:XX:XX:$tail"
        }
    }

    @Synchronized
    fun log(tag: String, message: String) {
        val ts = fmt.format(Date())
        val safe = redactSecrets(message)
        if (entries.size >= MAX_ENTRIES) entries.removeFirst()
        entries.addLast("$ts [$tag] $safe")
        runCatching { android.util.Log.i(tag, safe) }
    }

    @Synchronized
    fun dump(): List<String> = entries.toList()

    @Synchronized
    fun exportText(): String = entries.joinToString("\n")
}
