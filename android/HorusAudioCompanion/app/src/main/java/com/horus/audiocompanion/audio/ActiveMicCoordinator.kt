package com.horus.audiocompanion.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

enum class ActiveMicMode {
    OFF,
    TRANSPARENCY,
    VIRTUAL_NOISE_SHIELD,
}

/**
 * Alias representing the unified single-owner microphone arbiter (H2).
 */
typealias ExclusiveMicArbiter = ActiveMicCoordinator

/**
 * Strict single-owner microphone arbiter shared between HorusBoosterForegroundService and DspViewModel.
 * - Guarantees that switching between Transparency and Virtual Noise Shield stops and
 *   releases the previous AudioRecord completely BEFORE starting the next one.
 * - Provides [switchToAsync] on a serialized single-thread daemon executor so stop/join/open
 *   operations never block the Android Main thread (preventing ANRs).
 * - Never gets stuck if a target engine failed to start or stopped asynchronously.
 */
class ActiveMicCoordinator(
    private val onStopTransparency: (String) -> Unit,
    private val onStartTransparency: () -> Unit,
    private val onStopVirtualShield: () -> Unit,
    private val onStartVirtualShield: () -> Unit,
    private val isTransparencyRunning: () -> Boolean = { true },
    private val isVirtualShieldRunning: () -> Boolean = { true },
    private val transitionExecutor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "HorusMicArbiter").apply { isDaemon = true }
    },
) {
    private val lock = Any()
    private val _mode = MutableStateFlow(ActiveMicMode.OFF)
    val mode: StateFlow<ActiveMicMode> = _mode.asStateFlow()

    /**
     * Non-blocking serialized transition off the caller (Main) thread.
     */
    fun switchToAsync(
        target: ActiveMicMode,
        reason: String = "Mic arbiter switched",
        onComplete: ((ActiveMicMode) -> Unit)? = null,
    ) {
        transitionExecutor.execute {
            val result = switchTo(target, reason)
            onComplete?.invoke(result)
        }
    }

    fun switchTo(target: ActiveMicMode, reason: String = "Mic coordinator switched OFF"): ActiveMicMode = synchronized(lock) {
        val current = _mode.value
        val alreadyRunning = when (target) {
            ActiveMicMode.OFF -> false
            ActiveMicMode.TRANSPARENCY -> current == ActiveMicMode.TRANSPARENCY && isTransparencyRunning()
            ActiveMicMode.VIRTUAL_NOISE_SHIELD -> current == ActiveMicMode.VIRTUAL_NOISE_SHIELD && isVirtualShieldRunning()
        }
        if (alreadyRunning) {
            return current
        }
        when (target) {
            ActiveMicMode.OFF -> {
                onStopTransparency(reason)
                onStopVirtualShield()
                _mode.value = ActiveMicMode.OFF
            }
            ActiveMicMode.TRANSPARENCY -> {
                val shieldWasRunning = isVirtualShieldRunning()
                // MUST stop Virtual Noise Shield & release its AudioRecord BEFORE starting Transparency
                onStopVirtualShield()
                if (shieldWasRunning) {
                    // Brief yield only when tearing down an active AudioRecord on OEM HALs
                    try {
                        Thread.sleep(30L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }
                onStartTransparency()
                _mode.value = if (isTransparencyRunning()) ActiveMicMode.TRANSPARENCY else ActiveMicMode.OFF
            }
            ActiveMicMode.VIRTUAL_NOISE_SHIELD -> {
                val transpWasRunning = isTransparencyRunning()
                // MUST stop Transparency & release its AudioRecord BEFORE starting Virtual Noise Shield
                onStopTransparency("Switched to HORUS Virtual Noise Shield")
                if (transpWasRunning) {
                    try {
                        Thread.sleep(30L)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }
                onStartVirtualShield()
                _mode.value = if (isVirtualShieldRunning()) ActiveMicMode.VIRTUAL_NOISE_SHIELD else ActiveMicMode.OFF
            }
        }
        return _mode.value
    }
}
