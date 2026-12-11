package com.horus.audiocompanion.audio.boost

import android.content.Context
import android.content.pm.PackageManager
import com.horus.audiocompanion.engine.HorusLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ShizukuDiscoveryState {
    DISABLED_OPT_IN,
    SHIZUKU_NOT_INSTALLED,
    SHIZUKU_NOT_RUNNING,
    PERMISSION_DENIED,
    ACTIVE,
    RATE_LIMITED,
    ERROR,
}

data class DiscoveredAudioSession(
    val packageName: String,
    val uid: Int?,
    val audioSessionId: Int,
    val piid: Int?,
    val usage: String,
)

data class ShizukuDiscoveryUiState(
    val optedIn: Boolean = false,
    val status: ShizukuDiscoveryState = ShizukuDiscoveryState.DISABLED_OPT_IN,
    val detail: String = "Optional opt-in Shizuku session discovery is disabled (never requests root).",
    val discoveredSessions: List<DiscoveredAudioSession> = emptyList(),
    val lastPollAtMs: Long = 0L,
)

/**
 * Pure JVM-testable parser for `dumpsys audio` active player sessions across AOSP,
 * Xiaomi HyperOS/MIUI, OnePlus OxygenOS, and vivo FuntouchOS/OriginOS.
 *
 * Extracts ONLY actively playing (`state:started`) sessions with valid nonzero `sessionId`,
 * excluding HORUS's own package so Tier 1 PCM DSP never double-stacks.
 */
object DumpsysAudioSessionParser {
    private val PIID_REGEX = Regex("""\b(?:piid|ID)[:=]\s*(\d+)""", RegexOption.IGNORE_CASE)
    private val UID_PID_REGEX = Regex("""\bu/pid[:=]\s*(\d+)/\d+""", RegexOption.IGNORE_CASE)
    private val UID_PLAIN_REGEX = Regex("""\buid[:=\s]+(\d+)""", RegexOption.IGNORE_CASE)
    private val SESSION_REGEX = Regex("""\b(?:sessionId|session)[:=\s]+(\d+)""", RegexOption.IGNORE_CASE)
    private val STATE_STARTED_REGEX = Regex("""\bstate[:=]\s*started\b""", RegexOption.IGNORE_CASE)
    private val USAGE_REGEX = Regex("""\busage=(USAGE_[A-Z0-9_]+)""")
    private val PKG_REGEX = Regex("""\b(?:pkg|clientPkg|package|packageName)[:=]\s*([a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z0-9_]+)+)""")

    fun parseActiveSessions(
        dumpsysOutput: String,
        ownPackageName: String = "com.horus.audiocompanion",
        uidToPackage: (Int) -> String? = { null },
    ): List<DiscoveredAudioSession> {
        if (dumpsysOutput.isBlank()) return emptyList()
        val dedup = linkedMapOf<Pair<String, Int>, DiscoveredAudioSession>()

        dumpsysOutput.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach
            val isStarted = STATE_STARTED_REGEX.containsMatchIn(line)
            if (!isStarted) return@forEach

            val sessionId = SESSION_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
            if (sessionId <= 0) return@forEach

            val uid = UID_PID_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull()
                ?: UID_PLAIN_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull()
            val explicitPkg = PKG_REGEX.find(line)?.groupValues?.get(1)?.trim()
            val resolvedPkg = explicitPkg?.takeIf { it.isNotBlank() }
                ?: uid?.let { uidToPackage(it) }?.takeIf { it.isNotBlank() }
                ?: uid?.let { "uid:$it" }
                ?: return@forEach

            if (resolvedPkg == ownPackageName) return@forEach

            val usage = USAGE_REGEX.find(line)?.groupValues?.get(1) ?: "USAGE_UNKNOWN"
            // Skip non-media system clicks/ringtones/alarms when explicitly labelled
            if (usage == "USAGE_ALARM" || usage == "USAGE_NOTIFICATION_RINGTONE" || usage == "USAGE_ASSISTANCE_SONIFICATION") {
                return@forEach
            }

            val piid = PIID_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull()
            val key = resolvedPkg to sessionId
            if (!dedup.containsKey(key)) {
                dedup[key] = DiscoveredAudioSession(
                    packageName = resolvedPkg,
                    uid = uid,
                    audioSessionId = sessionId,
                    piid = piid,
                    usage = usage,
                )
            }
        }
        return dedup.values.toList()
    }
}

/**
 * Injectable bridge for Shizuku so permission denied, not running, session churn,
 * and rate limiting are 100% unit-testable on JVM without a rooted/Shizuku device.
 *
 * Safety guarantee: NEVER calls `su` or requests root silently.
 */
interface ShizukuBridge {
    fun isShizukuInstalled(): Boolean
    fun isShizukuRunning(): Boolean
    fun hasShizukuPermission(): Boolean
    fun executeDumpsysAudio(): Result<String>
    fun resolvePackageForUid(uid: Int): String?
}

/**
 * Clean reflective Shizuku bridge: works seamlessly when Shizuku manager (`moe.shizuku.privileged.api`)
 * is installed and running, with zero silent root fallback.
 */
class AndroidReflectiveShizukuBridge(private val context: Context) : ShizukuBridge {
    companion object {
        private const val SHIZUKU_MANAGER_PKG = "moe.shizuku.privileged.api"
    }

    override fun isShizukuInstalled(): Boolean = runCatching {
        context.packageManager.getPackageInfo(SHIZUKU_MANAGER_PKG, 0)
        true
    }.getOrDefault(false)

    override fun isShizukuRunning(): Boolean = runCatching {
        val cls = Class.forName("rikka.shizuku.Shizuku")
        val ping = cls.getMethod("pingBinder")
        (ping.invoke(null) as? Boolean) == true
    }.getOrDefault(false)

    override fun hasShizukuPermission(): Boolean = runCatching {
        val cls = Class.forName("rikka.shizuku.Shizuku")
        val check = cls.getMethod("checkSelfPermission")
        (check.invoke(null) as? Int) == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    override fun executeDumpsysAudio(): Result<String> = runCatching {
        if (!isShizukuRunning()) {
            throw IllegalStateException("Shizuku binder is not running")
        }
        if (!hasShizukuPermission()) {
            throw SecurityException("Shizuku permission not granted by user")
        }
        val cls = Class.forName("rikka.shizuku.Shizuku")
        val newProcess = cls.getDeclaredMethod(
            "newProcess",
            Array<String>::class.java,
            Array<String>::class.java,
            String::class.java,
        ).apply { isAccessible = true }
        val proc = newProcess.invoke(null, arrayOf("dumpsys", "audio"), null, null) as Process
        try {
            val out = proc.inputStream.bufferedReader().use { it.readText() }
            proc.waitFor()
            out
        } finally {
            runCatching { proc.destroy() }
        }
    }

    override fun resolvePackageForUid(uid: Int): String? = runCatching {
        context.packageManager.getPackagesForUid(uid)?.firstOrNull()
    }.getOrNull()
}

/**
 * Optional, opt-in Shizuku session discovery coordinator (Task 3):
 * - Disabled by default (`optedIn = false`).
 * - Handles Shizuku not installed, not running, permission denied, session churn, and rate limiting.
 * - Attaches newly discovered active sessions to [HorusVolumeBoostEngine] and detaches vanished sessions.
 */
class HorusShizukuSessionDiscovery(
    private val bridge: ShizukuBridge,
    private val ownPackageName: String = "com.horus.audiocompanion",
    private val minPollIntervalMs: Long = 2_000L,
    private val maxPollsPerMinute: Int = 15,
) {
    private val _state = MutableStateFlow(ShizukuDiscoveryUiState())
    val state: StateFlow<ShizukuDiscoveryUiState> = _state.asStateFlow()

    private val activeKeys = linkedSetOf<Pair<String, Int>>()
    private val pollTimestamps = ArrayDeque<Long>()
    private var lastPollMs: Long = 0L

    @Synchronized
    fun setOptIn(enabled: Boolean): ShizukuDiscoveryUiState {
        if (!enabled) {
            activeKeys.clear()
            _state.value = ShizukuDiscoveryUiState(
                optedIn = false,
                status = ShizukuDiscoveryState.DISABLED_OPT_IN,
                detail = "Optional opt-in Shizuku session discovery disabled.",
                discoveredSessions = emptyList(),
            )
            return _state.value
        }
        val status = evaluateAvailability()
        _state.value = _state.value.copy(
            optedIn = true,
            status = status.first,
            detail = status.second,
        )
        return _state.value
    }

    @Synchronized
    fun pollOnce(
        nowMs: Long = System.currentTimeMillis(),
        onSessionOpened: (DiscoveredAudioSession) -> Unit,
        onSessionClosed: (packageName: String, sessionId: Int) -> Unit,
    ): ShizukuDiscoveryUiState {
        if (!_state.value.optedIn) {
            return _state.value
        }

        // Rate limiting: minimum interval + sliding 60s window
        if (lastPollMs > 0L && (nowMs - lastPollMs) < minPollIntervalMs) {
            _state.value = _state.value.copy(
                status = ShizukuDiscoveryState.RATE_LIMITED,
                detail = "Rate limited (minimum ${minPollIntervalMs}ms between dumpsys audio polls)",
            )
            return _state.value
        }
        while (pollTimestamps.isNotEmpty() && (nowMs - pollTimestamps.first()) > 60_000L) {
            pollTimestamps.removeFirst()
        }
        if (pollTimestamps.size >= maxPollsPerMinute) {
            _state.value = _state.value.copy(
                status = ShizukuDiscoveryState.RATE_LIMITED,
                detail = "Rate limited ($maxPollsPerMinute polls/min cap reached)",
            )
            return _state.value
        }

        val (avail, availReason) = evaluateAvailability()
        if (avail != ShizukuDiscoveryState.ACTIVE) {
            // Detach any previously attached Shizuku sessions cleanly if Shizuku stopped/revoked
            detachAllActive(onSessionClosed)
            _state.value = _state.value.copy(
                status = avail,
                detail = availReason,
                discoveredSessions = emptyList(),
                lastPollAtMs = nowMs,
            )
            return _state.value
        }

        lastPollMs = nowMs
        pollTimestamps.addLast(nowMs)

        val dumpResult = bridge.executeDumpsysAudio()
        if (dumpResult.isFailure) {
            val exc = dumpResult.exceptionOrNull()
            val errState = if (exc is SecurityException) {
                ShizukuDiscoveryState.PERMISSION_DENIED
            } else {
                ShizukuDiscoveryState.ERROR
            }
            val msg = "Shizuku dumpsys failed: ${exc?.message ?: errState.name}"
            HorusLog.log("HorusShizuku", msg)
            _state.value = _state.value.copy(
                status = errState,
                detail = msg,
                lastPollAtMs = nowMs,
            )
            return _state.value
        }

        val parsed = DumpsysAudioSessionParser.parseActiveSessions(
            dumpsysOutput = dumpResult.getOrThrow(),
            ownPackageName = ownPackageName,
            uidToPackage = { uid -> bridge.resolvePackageForUid(uid) },
        )
        val newKeySet = parsed.map { it.packageName to it.audioSessionId }.toSet()

        // Session churn handling: close vanished sessions first, open only genuinely new ones
        val vanished = activeKeys.filter { it !in newKeySet }
        vanished.forEach { (pkg, sid) ->
            activeKeys.remove(pkg to sid)
            onSessionClosed(pkg, sid)
        }
        parsed.forEach { session ->
            val key = session.packageName to session.audioSessionId
            if (activeKeys.add(key)) {
                onSessionOpened(session)
            }
        }

        _state.value = _state.value.copy(
            status = ShizukuDiscoveryState.ACTIVE,
            detail = "Active via Shizuku: ${parsed.size} playing external session(s) discovered",
            discoveredSessions = parsed,
            lastPollAtMs = nowMs,
        )
        return _state.value
    }

    @Synchronized
    fun resetAndDetachAll(onSessionClosed: (packageName: String, sessionId: Int) -> Unit) {
        detachAllActive(onSessionClosed)
        _state.value = _state.value.copy(discoveredSessions = emptyList())
    }

    private fun detachAllActive(onSessionClosed: (packageName: String, sessionId: Int) -> Unit) {
        val snapshot = activeKeys.toList()
        activeKeys.clear()
        snapshot.forEach { (pkg, sid) -> onSessionClosed(pkg, sid) }
    }

    private fun evaluateAvailability(): Pair<ShizukuDiscoveryState, String> {
        if (!bridge.isShizukuInstalled()) {
            return ShizukuDiscoveryState.SHIZUKU_NOT_INSTALLED to
                "Shizuku app is not installed. Install Shizuku to enable non-root session discovery."
        }
        if (!bridge.isShizukuRunning()) {
            return ShizukuDiscoveryState.SHIZUKU_NOT_RUNNING to
                "Shizuku service is not running. Start Shizuku via Wireless Debugging first."
        }
        if (!bridge.hasShizukuPermission()) {
            return ShizukuDiscoveryState.PERMISSION_DENIED to
                "Shizuku permission denied. Grant HORUS access inside the Shizuku app."
        }
        return ShizukuDiscoveryState.ACTIVE to "Shizuku ready for active audio session discovery."
    }
}
