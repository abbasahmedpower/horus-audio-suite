package com.horus.audiocompanion.audio.boost

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * R-03 rollback feature flag for [AudioEffectArbitrator].
 * Default `true` so single-owner mutual exclusion prevents ISS-01 double-attachment;
 * can be toggled to `false` for instant rollback without reverting code.
 */
object HorusAudioArbitrationFlags {
    @Volatile
    var enableAudioEffectArbitrator: Boolean = true
}

/**
 * Mutually exclusive HORUS-owned processing/gain engines that may claim an Android `audioSessionId`.
 * Priority order prevents gain stacking and HAL control contention between HORUS's own engines.
 */
enum class HorusEffectOwner(val priority: Int) {
    NONE(0),
    VOLUME_BOOST_ENGINE(10),
    OEM_DUAL_ENGINE(20),
    IN_APP_FLOAT32_PCM_DSP(30),
    BYPASSED_PASSTHROUGH(40),
}

/**
 * Truthful external OEM/system audio effect status.
 * HORUS NEVER claims to have disabled Mi Sound, Dolby Atmos, Dirac, or third-party system EQs
 * that Android does not allow an unprivileged app to inspect or control.
 */
enum class ExternalEffectState {
    UNKNOWN_OR_SYSTEM_MANAGED,
    NONE_DETECTED,
}

data class ArbitrationKey(
    val audioSessionId: Int,
    val routeKey: DeviceRouteKey,
    val routeGeneration: Long,
)

data class ActiveSessionLease(
    val key: ArbitrationKey,
    val owner: HorusEffectOwner,
    val packageName: String? = null,
    val acquiredAtMs: Long = System.currentTimeMillis(),
    val externalEffectState: ExternalEffectState = ExternalEffectState.UNKNOWN_OR_SYSTEM_MANAGED,
)

sealed class ArbitrationDecision {
    data class Granted(
        val lease: ActiveSessionLease,
        val displacedOwner: HorusEffectOwner? = null,
        val reason: String,
    ) : ArbitrationDecision()

    data class DeniedAlreadyOwned(
        val currentOwner: HorusEffectOwner,
        val requestedOwner: HorusEffectOwner,
        val reason: String,
    ) : ArbitrationDecision()

    data class RejectedStaleRouteGeneration(
        val requestedGeneration: Long,
        val activeGeneration: Long,
    ) : ArbitrationDecision()

    data class RejectedInvalidSession(
        val sessionId: Int,
        val reason: String,
    ) : ArbitrationDecision()
}

/**
 * R-03 (ISS-01): Single-Owner AudioEffect Arbitrator keyed by `(audioSessionId, DeviceRouteKey, routeGeneration)`.
 *
 * Guarantees:
 * - At most ONE HORUS engine owns a given `audioSessionId` at any instant:
 *   `IN_APP_FLOAT32_PCM_DSP` vs `OEM_DUAL_ENGINE` vs `VOLUME_BOOST_ENGINE` vs `BYPASSED_PASSTHROUGH`.
 * - Before granting ownership to a higher-priority engine (or explicit handoff), the previous owner's
 *   `releaseCallback` is invoked deterministically so competing Android `AudioEffect` handles are
 *   disabled/released before the winner attaches.
 * - Route transitions advance `routeGeneration` monotonically and release all prior-generation leases;
 *   any delayed callback carrying a stale `routeGeneration` is rejected cleanly.
 * - External OEM/system effects (Mi Sound / Dolby Atmos / third-party EQs) are always reported
 *   truthfully as [ExternalEffectState.UNKNOWN_OR_SYSTEM_MANAGED].
 */
class AudioEffectArbitrator(
    initialRouteKey: DeviceRouteKey = DeviceRouteKey.current("Phone Speaker"),
    initialRouteGeneration: Long = 1L,
) {
    private data class StoredLease(
        val lease: ActiveSessionLease,
        val releaseCallback: (() -> Unit)?,
    )

    private val lock = ReentrantLock()
    private val activeLeasesBySession = linkedMapOf<Int, StoredLease>()

    @Volatile
    var activeRouteKey: DeviceRouteKey = initialRouteKey
        private set

    @Volatile
    var activeRouteGeneration: Long = initialRouteGeneration.coerceAtLeast(1L)
        private set

    fun acquire(
        audioSessionId: Int,
        requestedOwner: HorusEffectOwner,
        routeKey: DeviceRouteKey = activeRouteKey,
        routeGeneration: Long = activeRouteGeneration,
        packageName: String? = null,
        allowSessionZero: Boolean = false,
        allowEqualOrLowerDisplacement: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
        releaseCallback: (() -> Unit)? = null,
    ): ArbitrationDecision {
        if (requestedOwner == HorusEffectOwner.NONE) {
            return ArbitrationDecision.RejectedInvalidSession(audioSessionId, "OWNER_NONE_CANNOT_ACQUIRE")
        }
        if (audioSessionId < 0 || (audioSessionId == 0 && !allowSessionZero)) {
            return ArbitrationDecision.RejectedInvalidSession(
                audioSessionId,
                if (audioSessionId == 0) "SESSION_ZERO_REQUIRES_EXPLICIT_ALLOW" else "NEGATIVE_SESSION_ID",
            )
        }

        var callbackToRelease: (() -> Unit)? = null
        val decision = lock.withLock {
            if (routeGeneration < activeRouteGeneration) {
                return@withLock ArbitrationDecision.RejectedStaleRouteGeneration(
                    requestedGeneration = routeGeneration,
                    activeGeneration = activeRouteGeneration,
                )
            }
            if (routeGeneration > activeRouteGeneration) {
                activeRouteGeneration = routeGeneration
                activeRouteKey = routeKey
            }

            val existing = activeLeasesBySession[audioSessionId]
            val key = ArbitrationKey(audioSessionId, routeKey, activeRouteGeneration)

            if (existing != null) {
                val sameRouteAndGen = existing.lease.key.routeGeneration == activeRouteGeneration &&
                    existing.lease.key.routeKey.storageKey == routeKey.storageKey

                // Idempotent re-acquire by the same owner on the active route/generation
                if (existing.lease.owner == requestedOwner && sameRouteAndGen) {
                    val refreshed = existing.lease.copy(
                        packageName = packageName ?: existing.lease.packageName,
                        acquiredAtMs = nowMs,
                    )
                    activeLeasesBySession[audioSessionId] = StoredLease(
                        lease = refreshed,
                        releaseCallback = releaseCallback ?: existing.releaseCallback,
                    )
                    return@withLock ArbitrationDecision.Granted(
                        lease = refreshed,
                        displacedOwner = null,
                        reason = "IDEMPOTENT_SAME_OWNER_${requestedOwner.name}",
                    )
                }

                val canDisplace = !sameRouteAndGen ||
                    requestedOwner.priority > existing.lease.owner.priority ||
                    allowEqualOrLowerDisplacement

                if (!canDisplace) {
                    return@withLock ArbitrationDecision.DeniedAlreadyOwned(
                        currentOwner = existing.lease.owner,
                        requestedOwner = requestedOwner,
                        reason = "Session $audioSessionId already owned by ${existing.lease.owner.name} (priority ${existing.lease.owner.priority} >= ${requestedOwner.priority})",
                    )
                }

                // Deterministic release of previous owner BEFORE winner binds
                callbackToRelease = existing.releaseCallback
                val displaced = existing.lease.owner
                val newLease = ActiveSessionLease(
                    key = key,
                    owner = requestedOwner,
                    packageName = packageName,
                    acquiredAtMs = nowMs,
                    externalEffectState = ExternalEffectState.UNKNOWN_OR_SYSTEM_MANAGED,
                )
                activeLeasesBySession[audioSessionId] = StoredLease(newLease, releaseCallback)
                return@withLock ArbitrationDecision.Granted(
                    lease = newLease,
                    displacedOwner = displaced,
                    reason = "DISPLACED_${displaced.name}_FOR_${requestedOwner.name}",
                )
            }

            val newLease = ActiveSessionLease(
                key = key,
                owner = requestedOwner,
                packageName = packageName,
                acquiredAtMs = nowMs,
                externalEffectState = ExternalEffectState.UNKNOWN_OR_SYSTEM_MANAGED,
            )
            activeLeasesBySession[audioSessionId] = StoredLease(newLease, releaseCallback)
            ArbitrationDecision.Granted(
                lease = newLease,
                displacedOwner = null,
                reason = "GRANTED_${requestedOwner.name}",
            )
        }

        // Invoke displaced owner's release callback outside lock to prevent deadlock with controlExecutor
        callbackToRelease?.let { cb -> runCatching { cb() } }
        return decision
    }

    /**
     * Releases ownership for [audioSessionId]. If [expectedOwner] is non-null, releases ONLY if that
     * owner currently holds the lease (preventing a stale owner from releasing a newer winner).
     */
    fun releaseSession(
        audioSessionId: Int,
        expectedOwner: HorusEffectOwner? = null,
        invokeReleaseCallback: Boolean = true,
    ): Boolean {
        val removed = lock.withLock {
            val existing = activeLeasesBySession[audioSessionId] ?: return@withLock null
            if (expectedOwner != null && existing.lease.owner != expectedOwner) {
                return@withLock null
            }
            activeLeasesBySession.remove(audioSessionId)
        } ?: return false

        if (invokeReleaseCallback) {
            removed.releaseCallback?.let { cb -> runCatching { cb() } }
        }
        return true
    }

    /**
     * Advances route generation on output route change and releases all leases from the prior route.
     */
    fun advanceRouteGeneration(
        newRouteKey: DeviceRouteKey,
        invokeReleaseCallbacks: Boolean = true,
    ): Long {
        val callbacks = mutableListOf<() -> Unit>()
        val nextGen = lock.withLock {
            activeRouteGeneration += 1L
            activeRouteKey = newRouteKey
            if (invokeReleaseCallbacks) {
                activeLeasesBySession.values.forEach { stored ->
                    stored.releaseCallback?.let { callbacks += it }
                }
            }
            activeLeasesBySession.clear()
            activeRouteGeneration
        }
        callbacks.forEach { cb -> runCatching { cb() } }
        return nextGen
    }

    fun releaseAll(invokeReleaseCallbacks: Boolean = true) {
        val callbacks = mutableListOf<() -> Unit>()
        lock.withLock {
            if (invokeReleaseCallbacks) {
                activeLeasesBySession.values.forEach { stored ->
                    stored.releaseCallback?.let { callbacks += it }
                }
            }
            activeLeasesBySession.clear()
        }
        callbacks.forEach { cb -> runCatching { cb() } }
    }

    fun ownerFor(audioSessionId: Int): HorusEffectOwner = lock.withLock {
        activeLeasesBySession[audioSessionId]?.lease?.owner ?: HorusEffectOwner.NONE
    }

    fun leaseFor(audioSessionId: Int): ActiveSessionLease? = lock.withLock {
        activeLeasesBySession[audioSessionId]?.lease
    }

    fun hasAnyLeaseFor(owner: HorusEffectOwner): Boolean = lock.withLock {
        activeLeasesBySession.values.any { it.lease.owner == owner }
    }

    fun snapshotLeases(): List<ActiveSessionLease> = lock.withLock {
        activeLeasesBySession.values.map { it.lease }
    }

    fun activeLeaseCount(): Int = lock.withLock { activeLeasesBySession.size }
}
