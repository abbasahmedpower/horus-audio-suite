package com.horus.audiocompanion.touch

import android.content.Context
import android.content.Intent
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.view.KeyEvent
import com.horus.earbudscore.Capability
import com.horus.earbudscore.Reading
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicInteger

enum class TouchGuardDecision {
    ALLOWED,
    BLOCKED_LOCKED,
    BLOCKED_DEBOUNCE,
    IGNORED_VOLUME_OR_NON_MEDIA,
}

enum class TouchGuardSupportScope {
    VERIFIED_DEVICE_CAPABILITY_AND_AVRCP,
    AVRCP_MEDIA_KEYS_ONLY_SAFE_DEFAULT,
}

data class TouchGuardCapabilityAssessment(
    val scope: TouchGuardSupportScope,
    val verifiedCapabilityId: String?,
    val honestNotice: String,
)

data class TouchGuardUiState(
    val guardEnabled: Boolean = false,
    val lockMediaButtons: Boolean = false,
    val debounceWindowMs: Long = DEFAULT_DEBOUNCE_WINDOW_MS,
    val blockedCount: Int = 0,
    val debouncedCount: Int = 0,
    val allowedCount: Int = 0,
    val lastKeyLabel: String = "None",
    val lastDecision: TouchGuardDecision = TouchGuardDecision.ALLOWED,
    val supportScope: TouchGuardSupportScope = TouchGuardSupportScope.AVRCP_MEDIA_KEYS_ONLY_SAFE_DEFAULT,
    val supportNotice: String = DEFAULT_SAFE_AVRCP_NOTICE,
) {
    companion object {
        const val MIN_DEBOUNCE_MS = 300L
        const val MAX_DEBOUNCE_MS = 2000L
        const val DEFAULT_DEBOUNCE_WINDOW_MS = 800L
        const val DEFAULT_SAFE_AVRCP_NOTICE =
            "Standard Android MediaSession AVRCP media-key filter only; firmware-local earbud touch gestures that do not emit Android KEYCODE_MEDIA_* events cannot be intercepted."
    }
}

/**
 * Pure JVM-testable Earbuds Touch Guard filter:
 * - Never touches system volume keys (VOLUME_UP / VOLUME_DOWN / MUTE).
 * - Blocks ALL AVRCP/headset media button presses (Play/Pause/Next/Prev/Hook/Stop)
 *   when [lockMediaButtons] is enabled.
 * - Drops rapid repeat/bounce taps occurring within [debounceWindowMs] (300..2000 ms).
 */
class TouchGuardFilter {
    private var lockMediaButtons: Boolean = false
    private var debounceWindowMs: Long = TouchGuardUiState.DEFAULT_DEBOUNCE_WINDOW_MS
    private var lastAllowedKeyCode: Int = -1
    private var lastAllowedElapsedMs: Long = Long.MIN_VALUE / 4
    private var lastDebouncedKeyCode: Int = -1
    private var lastDebouncedElapsedMs: Long = Long.MIN_VALUE / 4

    fun configure(lockMediaButtons: Boolean, debounceWindowMs: Long) {
        this.lockMediaButtons = lockMediaButtons
        this.debounceWindowMs = debounceWindowMs.coerceIn(
            TouchGuardUiState.MIN_DEBOUNCE_MS,
            TouchGuardUiState.MAX_DEBOUNCE_MS,
        )
    }

    @Synchronized
    fun evaluateKeyEvent(keyCode: Int, action: Int, eventTimeMs: Long): TouchGuardDecision {
        if (!isGuardedMediaKey(keyCode)) {
            return TouchGuardDecision.IGNORED_VOLUME_OR_NON_MEDIA
        }
        if (lockMediaButtons) {
            return TouchGuardDecision.BLOCKED_LOCKED
        }
        // Coalesce ACTION_UP of a debounced ACTION_DOWN so OEMs dispatching on UP don't leak clicks
        if (action == KeyEvent.ACTION_DOWN) {
            val delta = eventTimeMs - lastAllowedElapsedMs
            if (delta in 0 until debounceWindowMs && (lastAllowedKeyCode == keyCode || delta < debounceWindowMs / 2)) {
                lastDebouncedKeyCode = keyCode
                lastDebouncedElapsedMs = eventTimeMs
                return TouchGuardDecision.BLOCKED_DEBOUNCE
            }
            lastAllowedKeyCode = keyCode
            lastAllowedElapsedMs = eventTimeMs
            lastDebouncedKeyCode = -1
        } else if (action == KeyEvent.ACTION_UP &&
            lastDebouncedKeyCode == keyCode &&
            (eventTimeMs - lastDebouncedElapsedMs) in 0 until debounceWindowMs
        ) {
            lastDebouncedKeyCode = -1
            return TouchGuardDecision.BLOCKED_DEBOUNCE
        }
        return TouchGuardDecision.ALLOWED
    }

    companion object {
        fun isGuardedMediaKey(keyCode: Int): Boolean = when (keyCode) {
            KeyEvent.KEYCODE_HEADSETHOOK,
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            KeyEvent.KEYCODE_MEDIA_PLAY,
            KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_MEDIA_NEXT,
            KeyEvent.KEYCODE_MEDIA_PREVIOUS,
            KeyEvent.KEYCODE_MEDIA_STOP,
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            KeyEvent.KEYCODE_MEDIA_REWIND -> true
            else -> false
        }

        fun keyLabel(keyCode: Int): String = when (keyCode) {
            KeyEvent.KEYCODE_HEADSETHOOK -> "HEADSETHOOK"
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> "PLAY_PAUSE"
            KeyEvent.KEYCODE_MEDIA_PLAY -> "PLAY"
            KeyEvent.KEYCODE_MEDIA_PAUSE -> "PAUSE"
            KeyEvent.KEYCODE_MEDIA_NEXT -> "NEXT"
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "PREVIOUS"
            KeyEvent.KEYCODE_MEDIA_STOP -> "STOP"
            else -> "KEY_$keyCode"
        }

        fun assessDeviceSupport(capabilities: List<Capability>): TouchGuardCapabilityAssessment {
            val verifiedCap = capabilities.firstOrNull { cap ->
                (cap.id.equals("touch_lock", ignoreCase = true) ||
                    cap.id.equals("touch_gesture_control", ignoreCase = true)) &&
                    (cap.state as? Reading.Verified<Boolean>)?.value == true
            }
            return if (verifiedCap != null) {
                TouchGuardCapabilityAssessment(
                    scope = TouchGuardSupportScope.VERIFIED_DEVICE_CAPABILITY_AND_AVRCP,
                    verifiedCapabilityId = verifiedCap.id,
                    honestNotice = "Verified device touch capability (${verifiedCap.id}) + Android MediaSession AVRCP filter (read-only host guard; zero hardware writes).",
                )
            } else {
                TouchGuardCapabilityAssessment(
                    scope = TouchGuardSupportScope.AVRCP_MEDIA_KEYS_ONLY_SAFE_DEFAULT,
                    verifiedCapabilityId = null,
                    honestNotice = TouchGuardUiState.DEFAULT_SAFE_AVRCP_NOTICE,
                )
            }
        }
    }
}

/**
 * Android MediaSession + Media3 KeyEvent interceptor for standard AVRCP media-button events.
 * Evaluates verified device capability records first and defaults safely to host-side AVRCP
 * `KEYCODE_MEDIA_*` filtering (`KEYCODE_VOLUME_*` untouched; zero GATT/AT writes).
 * Firmware-local earbud touch actions that do not dispatch Android media KeyEvents are not universal
 * and cannot be intercepted on the host.
 */
class HorusTouchGuardController(
    private val context: Context,
) {
    private val filter = TouchGuardFilter()
    private val _state = MutableStateFlow(TouchGuardUiState())
    val state: StateFlow<TouchGuardUiState> = _state.asStateFlow()

    private val blockedCounter = AtomicInteger(0)
    private val debouncedCounter = AtomicInteger(0)
    private val allowedCounter = AtomicInteger(0)

    private var guardSession: MediaSession? = null

    fun setGuardEnabled(enabled: Boolean) {
        val nextLock = if (enabled) _state.value.lockMediaButtons else false
        updateConfig(guardEnabled = enabled, lockMediaButtons = nextLock, debounceWindowMs = _state.value.debounceWindowMs)
    }

    fun setLockMediaButtons(locked: Boolean) {
        val nextEnabled = locked || _state.value.guardEnabled
        updateConfig(guardEnabled = nextEnabled, lockMediaButtons = locked, debounceWindowMs = _state.value.debounceWindowMs)
    }

    fun setDebounceWindowMs(windowMs: Long) {
        updateConfig(
            guardEnabled = _state.value.guardEnabled,
            lockMediaButtons = _state.value.lockMediaButtons,
            debounceWindowMs = windowMs,
        )
    }

    fun applyDeviceCapabilities(capabilities: List<Capability>) {
        val assessment = TouchGuardFilter.assessDeviceSupport(capabilities)
        _state.update {
            it.copy(
                supportScope = assessment.scope,
                supportNotice = assessment.honestNotice,
            )
        }
    }

    fun resetCounters() {
        blockedCounter.set(0)
        debouncedCounter.set(0)
        allowedCounter.set(0)
        _state.update {
            it.copy(
                blockedCount = 0,
                debouncedCount = 0,
                allowedCount = 0,
                lastKeyLabel = "None",
            )
        }
    }

    private fun updateConfig(guardEnabled: Boolean, lockMediaButtons: Boolean, debounceWindowMs: Long) {
        val clampedMs = debounceWindowMs.coerceIn(
            TouchGuardUiState.MIN_DEBOUNCE_MS,
            TouchGuardUiState.MAX_DEBOUNCE_MS,
        )
        filter.configure(lockMediaButtons = lockMediaButtons, debounceWindowMs = clampedMs)
        _state.update {
            it.copy(
                guardEnabled = guardEnabled,
                lockMediaButtons = lockMediaButtons,
                debounceWindowMs = clampedMs,
            )
        }
        reconcilePlatformSession(active = guardEnabled)
    }

    /**
     * Returns `true` if the KeyEvent was consumed/blocked by Touch Guard and should NOT pause/skip media.
     */
    fun shouldInterceptMediaButtonIntent(intent: Intent?, nowMs: Long = android.os.SystemClock.elapsedRealtime()): Boolean {
        if (!_state.value.guardEnabled) return false
        val keyEvent = extractKeyEvent(intent) ?: return false
        return shouldBlockKeyEvent(keyEvent, nowMs)
    }

    fun shouldBlockKeyEvent(keyEvent: KeyEvent?, nowMs: Long = android.os.SystemClock.elapsedRealtime()): Boolean {
        if (!_state.value.guardEnabled || keyEvent == null) return false
        val decision = filter.evaluateKeyEvent(keyEvent.keyCode, keyEvent.action, nowMs)
        val label = TouchGuardFilter.keyLabel(keyEvent.keyCode)
        when (decision) {
            TouchGuardDecision.BLOCKED_LOCKED -> {
                val n = if (keyEvent.action == KeyEvent.ACTION_DOWN) blockedCounter.incrementAndGet() else blockedCounter.get()
                _state.update { it.copy(blockedCount = n, lastKeyLabel = label, lastDecision = decision) }
                return true
            }
            TouchGuardDecision.BLOCKED_DEBOUNCE -> {
                val n = debouncedCounter.incrementAndGet()
                _state.update { it.copy(debouncedCount = n, lastKeyLabel = label, lastDecision = decision) }
                return true
            }
            TouchGuardDecision.ALLOWED -> {
                val n = if (keyEvent.action == KeyEvent.ACTION_DOWN) allowedCounter.incrementAndGet() else allowedCounter.get()
                _state.update { it.copy(allowedCount = n, lastKeyLabel = label, lastDecision = decision) }
                return false
            }
            TouchGuardDecision.IGNORED_VOLUME_OR_NON_MEDIA -> return false
        }
    }

    private fun reconcilePlatformSession(active: Boolean) {
        if (!active) {
            release()
            return
        }
        if (guardSession != null) return
        runCatching {
            val session = MediaSession(context, "HorusTouchGuardSession").apply {
                @Suppress("DEPRECATION")
                setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
                setCallback(
                    object : MediaSession.Callback() {
                        override fun onMediaButtonEvent(mediaButtonIntent: Intent): Boolean {
                            val blocked = shouldInterceptMediaButtonIntent(mediaButtonIntent)
                            if (blocked) return true
                            return super.onMediaButtonEvent(mediaButtonIntent)
                        }
                    },
                )
                setPlaybackState(
                    PlaybackState.Builder()
                        .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                        .setState(PlaybackState.STATE_PLAYING, 0L, 1.0f)
                        .build(),
                )
                isActive = true
            }
            guardSession = session
        }
    }

    private fun extractKeyEvent(intent: Intent?): KeyEvent? {
        if (intent == null || intent.action != Intent.ACTION_MEDIA_BUTTON) return null
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
        }
    }

    fun release() {
        runCatching {
            guardSession?.isActive = false
            guardSession?.release()
        }
        guardSession = null
    }
}
