package com.horus.audiocompanion.audio.boost

/**
 * Race-safe, idempotent registry keyed by (packageName, sessionId).
 * Holds at most one HorusEffectHandle per active session key and guarantees single-release cleanup.
 */
class HorusAudioSessionRegistry {
    private data class Key(val pkg: String, val sessionId: Int)
    private data class Slot(var entry: ManagedSessionEntry, var handle: HorusEffectHandle?)

    private val slots = linkedMapOf<Key, Slot>()

    @Synchronized
    fun contains(pkg: AudioPackageIdentity, sessionId: AudioSessionId): Boolean =
        slots.containsKey(Key(pkg.packageName, sessionId.id))

    @Synchronized
    fun registerOrReuse(
        pkg: AudioPackageIdentity,
        sessionId: AudioSessionId,
        entry: ManagedSessionEntry,
        handleProvider: () -> HorusEffectHandle?,
    ): Pair<ManagedSessionEntry, HorusEffectHandle?> {
        val key = Key(pkg.packageName, sessionId.id)
        val existing = slots[key]
        if (existing != null) {
            existing.entry = entry
            return existing.entry to existing.handle
        }
        val handle = handleProvider()
        val slot = Slot(entry, handle)
        slots[key] = slot
        return entry to handle
    }

    @Synchronized
    fun updateEntry(pkg: AudioPackageIdentity, sessionId: AudioSessionId, transform: (ManagedSessionEntry) -> ManagedSessionEntry) {
        val key = Key(pkg.packageName, sessionId.id)
        slots[key]?.let { it.entry = transform(it.entry) }
    }

    @Synchronized
    fun markControlLost(sessionId: AudioSessionId) {
        slots.values.filter { it.entry.sessionId == sessionId }.forEach { slot ->
            slot.entry = slot.entry.copy(
                status = AudioEffectStatus.CONTROL_NOT_GRANTED,
                reason = "Audio effect control lost to another app",
            )
        }
    }

    @Synchronized
    fun closeSession(pkg: AudioPackageIdentity, sessionId: AudioSessionId): ManagedSessionEntry? {
        val removed = slots.remove(Key(pkg.packageName, sessionId.id)) ?: return null
        removed.handle?.release()
        removed.handle = null
        return removed.entry.copy(status = AudioEffectStatus.RELEASED, reason = "Session closed")
    }

    @Synchronized
    fun activeHandles(): List<HorusEffectHandle> = slots.values.mapNotNull { it.handle }

    @Synchronized
    fun forEachActiveSlot(transform: (ManagedSessionEntry, HorusEffectHandle) -> ManagedSessionEntry) {
        slots.values.forEach { slot ->
            val h = slot.handle ?: return@forEach
            slot.entry = transform(slot.entry, h)
        }
    }

    @Synchronized
    fun snapshot(): List<ManagedSessionEntry> = slots.values.map { it.entry }

    @Synchronized
    fun releaseAll() {
        slots.values.forEach { slot ->
            slot.handle?.release()
            slot.handle = null
        }
        slots.clear()
    }
}
