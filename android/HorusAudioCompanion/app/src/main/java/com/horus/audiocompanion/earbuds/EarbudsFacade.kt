package com.horus.audiocompanion.earbuds

import com.horus.earbudscore.EarbudState

/** Feature-gated strangler facade. V2 is intentionally inert until parity is verified. */
class EarbudsFacade(
    private val featureFlags: EarbudsFeatureFlags = EarbudsFeatureFlags(),
) {
    val earbudsV2: Boolean get() = featureFlags.earbudsV2
    fun currentState(): EarbudState? = if (earbudsV2) EarbudState() else null
}

data class EarbudsFeatureFlags(val earbudsV2: Boolean = false)
