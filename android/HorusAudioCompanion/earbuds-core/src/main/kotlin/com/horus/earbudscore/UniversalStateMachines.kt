package com.horus.earbudscore

/**
 * WP-03.01 Case-Open Popup Deduplication & Neighbor Protection State Machine (Section 12.1)
 * and Smart Battery / Scan Policy State Machine (Section 16).
 */
enum class PopupDecision {
    SHOW_POPUP,
    UPDATE_EXISTING_POPUP,
    SUPPRESS_DUPLICATE,
    SUPPRESS_NEIGHBOR_UNTRUSTED,
    DISMISS_CASE_CLOSED,
}

data class NearbyPopupObservation(
    val ephemeralDeviceKey: String,
    val isBondedOrUserConfirmed: Boolean,
    val lidOpen: Boolean?,
    val observedAtEpochMs: Long,
)

class CaseOpenPopupStateMachine(
    private val reopenCooldownMs: Long = 20_000L,
    private val staleTimeoutMs: Long = 60_000L,
) {
    private data class TrackedPopup(
        var active: Boolean,
        var lastShownAtMs: Long,
        var lastDismissedAtMs: Long,
        var lastLidOpen: Boolean?,
    )

    private val states = linkedMapOf<String, TrackedPopup>()

    fun onObservation(obs: NearbyPopupObservation): PopupDecision {
        if (!obs.isBondedOrUserConfirmed) {
            return PopupDecision.SUPPRESS_NEIGHBOR_UNTRUSTED
        }
        val existing = states[obs.ephemeralDeviceKey]
        if (obs.lidOpen == false) {
            if (existing != null && existing.active) {
                existing.active = false
                existing.lastDismissedAtMs = obs.observedAtEpochMs
                existing.lastLidOpen = false
                return PopupDecision.DISMISS_CASE_CLOSED
            }
            return PopupDecision.SUPPRESS_DUPLICATE
        }
        if (existing == null) {
            states[obs.ephemeralDeviceKey] = TrackedPopup(
                active = true,
                lastShownAtMs = obs.observedAtEpochMs,
                lastDismissedAtMs = 0L,
                lastLidOpen = obs.lidOpen,
            )
            return PopupDecision.SHOW_POPUP
        }
        if (existing.active) {
            if ((obs.observedAtEpochMs - existing.lastShownAtMs) > staleTimeoutMs) {
                existing.lastShownAtMs = obs.observedAtEpochMs
                return PopupDecision.SHOW_POPUP
            }
            return PopupDecision.UPDATE_EXISTING_POPUP
        }
        val sinceDismiss = obs.observedAtEpochMs - existing.lastDismissedAtMs
        return if (sinceDismiss >= reopenCooldownMs || existing.lastLidOpen == false) {
            existing.active = true
            existing.lastShownAtMs = obs.observedAtEpochMs
            existing.lastLidOpen = obs.lidOpen
            PopupDecision.SHOW_POPUP
        } else {
            PopupDecision.SUPPRESS_DUPLICATE
        }
    }

    fun onUserDismissed(ephemeralDeviceKey: String, nowEpochMs: Long) {
        states[ephemeralDeviceKey]?.let {
            it.active = false
            it.lastDismissedAtMs = nowEpochMs
        }
    }
}

enum class PowerActivityContext {
    CONNECTED_PLAYBACK_ACTIVE,
    CONNECTED_IDLE,
    DISCONNECTED_FOREGROUND,
    DISCONNECTED_BACKGROUND,
    CASE_OPEN_EVENT,
    FIND_MY_ACTIVE,
    DIAGNOSTIC_MODE,
}

data class SmartPowerPolicy(
    val bleScanDutyCycle: String,
    val keepPassiveAdvListener: Boolean,
    val gattPollIntervalMs: Long?,
)

object SmartPowerStateMachine {
    fun evaluate(context: PowerActivityContext): SmartPowerPolicy = when (context) {
        // Never stop passive BLE listener merely because playback is active (case events may still arrive)
        PowerActivityContext.CONNECTED_PLAYBACK_ACTIVE ->
            SmartPowerPolicy("LOW_POWER_PASSIVE", keepPassiveAdvListener = true, gattPollIntervalMs = null)
        PowerActivityContext.CONNECTED_IDLE ->
            SmartPowerPolicy("LOW_POWER_EVENT_DRIVEN", keepPassiveAdvListener = true, gattPollIntervalMs = 120_000L)
        PowerActivityContext.DISCONNECTED_FOREGROUND ->
            SmartPowerPolicy("BALANCED_BOUNDED_WINDOW", keepPassiveAdvListener = true, gattPollIntervalMs = null)
        PowerActivityContext.DISCONNECTED_BACKGROUND ->
            SmartPowerPolicy("OPPORTUNISTIC_PENDING_INTENT", keepPassiveAdvListener = true, gattPollIntervalMs = null)
        PowerActivityContext.CASE_OPEN_EVENT ->
            SmartPowerPolicy("SHORT_BURST_10S", keepPassiveAdvListener = true, gattPollIntervalMs = null)
        PowerActivityContext.FIND_MY_ACTIVE ->
            SmartPowerPolicy("LOW_LATENCY_BOUNDED", keepPassiveAdvListener = true, gattPollIntervalMs = 5_000L)
        PowerActivityContext.DIAGNOSTIC_MODE ->
            SmartPowerPolicy("DIAGNOSTIC_MANUAL_REFRESH", keepPassiveAdvListener = true, gattPollIntervalMs = null)
    }
}
