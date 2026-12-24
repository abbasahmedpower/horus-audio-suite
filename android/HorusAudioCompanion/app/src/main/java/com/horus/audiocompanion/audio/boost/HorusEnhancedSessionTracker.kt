package com.horus.audiocompanion.audio.boost

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.horus.audiocompanion.engine.HorusLog
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

enum class EnhancedDiscoverySource {
    STANDARD_BROADCAST,
    DUMP_AUDIO,
    MEDIA_NOTIFICATION_CORRELATION,
}

enum class SessionIdentityConfidence {
    VERIFIED_UID_AND_PACKAGE,
    CORRELATED_MEDIA_SESSION,
    SESSION_IDENTITY_UNVERIFIED,
}

enum class DumpParseStatus {
    OK,
    EMPTY_OR_NO_ACTIVE_MEDIA,
    UNSUPPORTED_DUMP_FORMAT,
    SELINUX_OR_DUMP_DENIED,
    TIMEOUT_OR_EXEC_FAILED,
}

enum class EnhancedMultiSessionPolicy {
    CURRENT_ELIGIBLE_MEDIA,
    SELECTED_APP_ONLY,
    MULTIPLE_ELIGIBLE_SAFE,
}

data class EnhancedAudioSessionRecord(
    val sessionId: Int,
    val uid: Int?,
    val packageName: String?,
    val discoverySource: EnhancedDiscoverySource,
    val identityConfidence: SessionIdentityConfidence,
    val playbackState: String,
    val audioUsage: String?,
    val contentType: String?,
    val outputRoute: String?,
    val firstSeenAtMs: Long,
    val lastSeenAtMs: Long,
    val lastReconciledAtMs: Long,
    val effectAttachmentState: ProductionSessionStatus = ProductionSessionStatus.SESSION_FOUND,
)

data class DumpParseResult(
    val status: DumpParseStatus,
    val sessions: List<EnhancedAudioSessionRecord>,
    val detail: String,
)

data class EnhancedTrackingUiState(
    val enabled: Boolean = false,
    val dumpPermissionGranted: Boolean = false,
    val notificationAccessGranted: Boolean = false,
    val batteryOptimizationIgnored: Boolean? = null,
    val multiSessionPolicy: EnhancedMultiSessionPolicy = EnhancedMultiSessionPolicy.CURRENT_ELIGIBLE_MEDIA,
    val lastStatus: DumpParseStatus = DumpParseStatus.EMPTY_OR_NO_ACTIVE_MEDIA,
    val lastDetail: String = "DISABLED_OPT_IN",
    val discoveredSessions: List<EnhancedAudioSessionRecord> = emptyList(),
    val lastReconciledAtMs: Long? = null,
)

/**
 * Pure JVM-testable, bounded, version-aware parser for `dumpsys audio` active playback sessions.
 * - Bounds input length (256 KiB) and line count.
 * - Rejects unknown/unrecognized formats explicitly as [DumpParseStatus.UNSUPPORTED_DUMP_FORMAT].
 * - Never guesses session IDs.
 * - Excludes calls, alarms, emergency, sonification, and HORUS's own package.
 * - Detects SELinux / permission denial strings explicitly as [DumpParseStatus.SELINUX_OR_DUMP_DENIED].
 */
object HorusBoundedDumpsysParser {
    const val MAX_INPUT_BYTES = 256 * 1024
    private const val MAX_LINES = 4000

    private val KNOWN_HEADER_REGEX = Regex(
        """(AudioPlaybackConfiguration|AudioPlaybackMonitor|AudioTrack|u/pid[:=]|piid[:=]|Players:|sessionId[:=]|session[:=])""",
        RegexOption.IGNORE_CASE,
    )
    private val DENIAL_REGEX = Regex(
        """(Permission Denial|SecurityException|avc:\s*denied|Operation not permitted|Can't find service:\s*audio)""",
        RegexOption.IGNORE_CASE,
    )
    private val STATE_STARTED_REGEX = Regex("""\bstate[:=]\s*started\b""", RegexOption.IGNORE_CASE)
    private val SESSION_REGEX = Regex("""\b(?:sessionId|session)[:=\s]+(\d+)\b""", RegexOption.IGNORE_CASE)
    private val UID_PID_REGEX = Regex("""\bu/pid[:=]\s*(\d+)/\d+""", RegexOption.IGNORE_CASE)
    private val UID_PLAIN_REGEX = Regex("""\buid[:=\s]+(\d+)\b""", RegexOption.IGNORE_CASE)
    private val PKG_REGEX = Regex("""\b(?:pkg|clientPkg|package|packageName)[:=]\s*([a-zA-Z][a-zA-Z0-9_]*(?:\.[a-zA-Z0-9_]+)+)""")
    private val USAGE_REGEX = Regex("""\busage=(USAGE_[A-Z0-9_]+)""")
    private val CONTENT_REGEX = Regex("""\bcontent=(CONTENT_TYPE_[A-Z0-9_]+)""")

    private val EXCLUDED_USAGES = setOf(
        "USAGE_ALARM",
        "USAGE_NOTIFICATION_RINGTONE",
        "USAGE_ASSISTANCE_SONIFICATION",
        "USAGE_VOICE_COMMUNICATION",
        "USAGE_VOICE_COMMUNICATION_SIGNALLING",
        "USAGE_EMERGENCY",
        "USAGE_SAFETY",
    )

    fun parse(
        rawDump: String,
        ownPackageName: String = "com.horus.audiocompanion",
        uidToPackage: (Int) -> String? = { null },
        correlatedMediaPackages: Set<String> = emptySet(),
        currentOutputRoute: String? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): DumpParseResult {
        val bounded = if (rawDump.length > MAX_INPUT_BYTES) rawDump.substring(0, MAX_INPUT_BYTES) else rawDump
        if (bounded.isBlank()) {
            return DumpParseResult(DumpParseStatus.EMPTY_OR_NO_ACTIVE_MEDIA, emptyList(), "Empty dumpsys output")
        }
        if (DENIAL_REGEX.containsMatchIn(bounded)) {
            return DumpParseResult(
                DumpParseStatus.SELINUX_OR_DUMP_DENIED,
                emptyList(),
                "SELINUX_OR_DUMP_DENIED: Android/SELinux denied dumpsys audio access",
            )
        }
        if (!KNOWN_HEADER_REGEX.containsMatchIn(bounded)) {
            return DumpParseResult(
                DumpParseStatus.UNSUPPORTED_DUMP_FORMAT,
                emptyList(),
                "UNSUPPORTED_DUMP_FORMAT: No recognized audio playback headers found",
            )
        }

        val dedup = linkedMapOf<Int, EnhancedAudioSessionRecord>()
        var lineCount = 0
        for (rawLine in bounded.lineSequence()) {
            lineCount++
            if (lineCount > MAX_LINES) break
            val line = rawLine.trim()
            if (line.isEmpty() || !STATE_STARTED_REGEX.containsMatchIn(line)) continue

            val sid = SESSION_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: continue
            if (sid <= 0) continue

            val usage = USAGE_REGEX.find(line)?.groupValues?.get(1)
            if (usage != null && usage in EXCLUDED_USAGES) continue

            val contentType = CONTENT_REGEX.find(line)?.groupValues?.get(1)
            val uid = UID_PID_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull()
                ?: UID_PLAIN_REGEX.find(line)?.groupValues?.get(1)?.toIntOrNull()
            val explicitPkg = PKG_REGEX.find(line)?.groupValues?.get(1)?.trim()
            val uidPkg = uid?.let { uidToPackage(it) }?.trim()?.takeIf { HorusOemSessionOrchestrator.isValidPackageName(it) }
            val resolvedPkg = explicitPkg?.takeIf { HorusOemSessionOrchestrator.isValidPackageName(it) } ?: uidPkg

            if (resolvedPkg == ownPackageName) continue

            val confidence = when {
                resolvedPkg != null && uid != null -> SessionIdentityConfidence.VERIFIED_UID_AND_PACKAGE
                resolvedPkg != null && resolvedPkg in correlatedMediaPackages -> SessionIdentityConfidence.CORRELATED_MEDIA_SESSION
                resolvedPkg == null && correlatedMediaPackages.size == 1 -> SessionIdentityConfidence.CORRELATED_MEDIA_SESSION
                else -> SessionIdentityConfidence.SESSION_IDENTITY_UNVERIFIED
            }
            val finalPkg = resolvedPkg ?: correlatedMediaPackages.singleOrNull()
            if (finalPkg == ownPackageName) continue

            if (!dedup.containsKey(sid)) {
                dedup[sid] = EnhancedAudioSessionRecord(
                    sessionId = sid,
                    uid = uid,
                    packageName = finalPkg,
                    discoverySource = EnhancedDiscoverySource.DUMP_AUDIO,
                    identityConfidence = confidence,
                    playbackState = "STARTED",
                    audioUsage = usage,
                    contentType = contentType,
                    outputRoute = currentOutputRoute,
                    firstSeenAtMs = nowMs,
                    lastSeenAtMs = nowMs,
                    lastReconciledAtMs = nowMs,
                )
            }
        }

        val list = dedup.values.toList()
        val status = if (list.isEmpty()) DumpParseStatus.EMPTY_OR_NO_ACTIVE_MEDIA else DumpParseStatus.OK
        return DumpParseResult(
            status = status,
            sessions = list,
            detail = if (list.isEmpty()) "No active eligible external media sessions in dump" else "Discovered ${list.size} active eligible session(s)",
        )
    }
}

/**
 * Injectable narrow runner for `dumpsys audio`.
 * Fixed command only — zero arbitrary shell execution, bounded timeout, bounded output.
 */
interface DumpsysAudioRunner {
    fun hasDumpPermission(): Boolean
    fun hasNotificationListenerAccess(): Boolean
    fun isBatteryOptimizationIgnored(): Boolean?
    fun resolvePackageForUid(uid: Int): String?
    fun executeDumpsysAudio(): Result<String>
}

class AndroidDumpsysAudioRunner(
    private val context: Context,
    private val timeoutMs: Long = 2_500L,
) : DumpsysAudioRunner {

    override fun hasDumpPermission(): Boolean = runCatching {
        ContextCompat.checkSelfPermission(context, Manifest.permission.DUMP) == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    override fun hasNotificationListenerAccess(): Boolean = runCatching {
        val enabled = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
        enabled.contains(context.packageName)
    }.getOrDefault(false)

    override fun isBatteryOptimizationIgnored(): Boolean? = runCatching {
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        pm.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrNull()

    override fun resolvePackageForUid(uid: Int): String? = runCatching {
        context.packageManager.getPackagesForUid(uid)?.firstOrNull()
    }.getOrNull()

    override fun executeDumpsysAudio(): Result<String> {
        if (!hasDumpPermission()) {
            return Result.failure(SecurityException("SELINUX_OR_DUMP_DENIED: android.permission.DUMP not granted"))
        }
        return runCatching {
            val proc = ProcessBuilder("/system/bin/dumpsys", "audio")
                .redirectErrorStream(true)
                .start()
            try {
                val sb = StringBuilder()
                BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                    val buf = CharArray(4096)
                    var total = 0
                    while (total < HorusBoundedDumpsysParser.MAX_INPUT_BYTES) {
                        val read = reader.read(buf)
                        if (read <= 0) break
                        val take = read.coerceAtMost(HorusBoundedDumpsysParser.MAX_INPUT_BYTES - total)
                        sb.append(buf, 0, take)
                        total += take
                    }
                }
                val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    throw IllegalStateException("dumpsys audio timed out after ${timeoutMs}ms")
                }
                sb.toString()
            } finally {
                runCatching { proc.destroyForcibly() }
            }
        }
    }
}

/**
 * WP-02.01D Unified Enhanced Session Tracker.
 * - Opt-in ONLY (disabled by default; never auto-enabled on Xiaomi or any other OEM).
 * - Reconciles discovered sessions into the single production pipeline via [onNormalizedEvent].
 * - Cleans up stale sessions when they disappear or when tracking is disabled / permission revoked.
 */
class HorusEnhancedSessionTracker(
    private val runner: DumpsysAudioRunner,
    private val ownPackageName: String = "com.horus.audiocompanion",
    private val minReconcileIntervalMs: Long = 2_000L,
) {
    private val trackedDumpSessions = linkedMapOf<Int, EnhancedAudioSessionRecord>()
    @Volatile private var enabled: Boolean = false
    @Volatile private var policy: EnhancedMultiSessionPolicy = EnhancedMultiSessionPolicy.CURRENT_ELIGIBLE_MEDIA
    @Volatile private var selectedAppFilter: String? = null
    @Volatile private var lastReconcileAtMs: Long = 0L
    @Volatile private var lastStatus: DumpParseStatus = DumpParseStatus.EMPTY_OR_NO_ACTIVE_MEDIA
    @Volatile private var lastDetail: String = "DISABLED_OPT_IN"

    fun isEnabled(): Boolean = enabled

    fun setEnabled(
        optIn: Boolean,
        onNormalizedEvent: (NormalizedExternalSessionEvent) -> Unit,
    ): EnhancedTrackingUiState {
        enabled = optIn
        if (!optIn) {
            clearTrackedSessions(onNormalizedEvent)
            lastStatus = DumpParseStatus.EMPTY_OR_NO_ACTIVE_MEDIA
            lastDetail = "DISABLED_OPT_IN"
        } else {
            lastDetail = if (runner.hasDumpPermission()) "ENABLED_READY" else "AWAITING_DUMP_PERMISSION"
        }
        return currentUiState()
    }

    fun setMultiSessionPolicy(newPolicy: EnhancedMultiSessionPolicy, selectedPackage: String? = null) {
        policy = newPolicy
        selectedAppFilter = selectedPackage?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun reconcileOnce(
        correlatedMediaPackages: Set<String> = emptySet(),
        currentOutputRoute: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        force: Boolean = false,
        onNormalizedEvent: (NormalizedExternalSessionEvent) -> Unit,
    ): EnhancedTrackingUiState {
        if (!enabled) {
            return currentUiState()
        }
        if (!force && lastReconcileAtMs > 0L && (nowMs - lastReconcileAtMs) < minReconcileIntervalMs) {
            return currentUiState()
        }
        lastReconcileAtMs = nowMs

        if (!runner.hasDumpPermission()) {
            clearTrackedSessions(onNormalizedEvent)
            lastStatus = DumpParseStatus.SELINUX_OR_DUMP_DENIED
            lastDetail = "SELINUX_OR_DUMP_DENIED: android.permission.DUMP not granted"
            return currentUiState()
        }

        val execRes = runner.executeDumpsysAudio()
        if (execRes.isFailure) {
            val msg = execRes.exceptionOrNull()?.message ?: "dumpsys execution failed"
            lastStatus = if (msg.contains("DENIED", ignoreCase = true) || msg.contains("Permission", ignoreCase = true)) {
                DumpParseStatus.SELINUX_OR_DUMP_DENIED
            } else {
                DumpParseStatus.TIMEOUT_OR_EXEC_FAILED
            }
            lastDetail = HorusDiagnosticsRedactor.redact(msg)
            HorusLog.log("HorusOemAudio", "ENHANCED_DUMP_FAILED status=${lastStatus.name}")
            return currentUiState()
        }

        val parsed = HorusBoundedDumpsysParser.parse(
            rawDump = execRes.getOrThrow(),
            ownPackageName = ownPackageName,
            uidToPackage = runner::resolvePackageForUid,
            correlatedMediaPackages = correlatedMediaPackages,
            currentOutputRoute = currentOutputRoute,
            nowMs = nowMs,
        )
        lastStatus = parsed.status
        lastDetail = parsed.detail

        if (parsed.status != DumpParseStatus.OK && parsed.status != DumpParseStatus.EMPTY_OR_NO_ACTIVE_MEDIA) {
            return currentUiState()
        }

        val eligible = applyPolicy(parsed.sessions)
        val activeIds = eligible.map { it.sessionId }.toSet()

        // Emit CLOSE for sessions that disappeared since last reconcile
        val disappeared = trackedDumpSessions.keys.filterNot { it in activeIds }
        disappeared.forEach { sid ->
            val old = trackedDumpSessions.remove(sid)
            if (old != null) {
                onNormalizedEvent(
                    NormalizedExternalSessionEvent(
                        kind = ExternalSessionEventKind.CLOSE,
                        packageName = old.packageName,
                        sessionId = old.sessionId,
                        senderUid = old.uid,
                        discoverySource = SessionDiscoverySource.SHIZUKU_DUMPSYS_AUDIO,
                        receivedAtMs = nowMs,
                    ),
                )
            }
        }

        // Emit OPEN for newly discovered eligible sessions into the unified production path
        eligible.forEach { rec ->
            val existing = trackedDumpSessions[rec.sessionId]
            val merged = if (existing != null) {
                rec.copy(firstSeenAtMs = existing.firstSeenAtMs, lastSeenAtMs = nowMs, lastReconciledAtMs = nowMs)
            } else {
                rec
            }
            trackedDumpSessions[rec.sessionId] = merged
            if (existing == null && !merged.packageName.isNullOrBlank()) {
                onNormalizedEvent(
                    NormalizedExternalSessionEvent(
                        kind = ExternalSessionEventKind.OPEN,
                        packageName = merged.packageName,
                        sessionId = merged.sessionId,
                        senderPackage = merged.packageName.takeIf { merged.identityConfidence == SessionIdentityConfidence.VERIFIED_UID_AND_PACKAGE },
                        senderUid = merged.uid,
                        discoverySource = SessionDiscoverySource.SHIZUKU_DUMPSYS_AUDIO,
                        receivedAtMs = nowMs,
                    ),
                )
            }
        }

        return currentUiState()
    }

    fun currentUiState(): EnhancedTrackingUiState = EnhancedTrackingUiState(
        enabled = enabled,
        dumpPermissionGranted = runner.hasDumpPermission(),
        notificationAccessGranted = runner.hasNotificationListenerAccess(),
        batteryOptimizationIgnored = runner.isBatteryOptimizationIgnored(),
        multiSessionPolicy = policy,
        lastStatus = lastStatus,
        lastDetail = lastDetail,
        discoveredSessions = trackedDumpSessions.values.toList(),
        lastReconciledAtMs = lastReconcileAtMs.takeIf { it > 0L },
    )

    private fun applyPolicy(sessions: List<EnhancedAudioSessionRecord>): List<EnhancedAudioSessionRecord> = when (policy) {
        EnhancedMultiSessionPolicy.CURRENT_ELIGIBLE_MEDIA -> sessions.take(1)
        EnhancedMultiSessionPolicy.SELECTED_APP_ONLY -> {
            val target = selectedAppFilter
            if (target == null) emptyList() else sessions.filter { it.packageName == target }
        }
        EnhancedMultiSessionPolicy.MULTIPLE_ELIGIBLE_SAFE -> sessions.take(4)
    }

    private fun clearTrackedSessions(onNormalizedEvent: (NormalizedExternalSessionEvent) -> Unit) {
        val existing = trackedDumpSessions.values.toList()
        trackedDumpSessions.clear()
        existing.forEach { rec ->
            onNormalizedEvent(
                NormalizedExternalSessionEvent(
                    kind = ExternalSessionEventKind.CLOSE,
                    packageName = rec.packageName,
                    sessionId = rec.sessionId,
                    senderUid = rec.uid,
                    discoverySource = SessionDiscoverySource.SHIZUKU_DUMPSYS_AUDIO,
                ),
            )
        }
    }

    companion object {
        const val ADB_GRANT_DUMP_CMD = "adb shell pm grant com.horus.audiocompanion android.permission.DUMP"
        const val ADB_REVOKE_DUMP_CMD = "adb shell pm revoke com.horus.audiocompanion android.permission.DUMP"
    }
}
