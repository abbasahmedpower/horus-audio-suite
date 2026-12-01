package com.horus.audiocompanion.multipoint

data class ConnectionHistoryEntry(
    val timestampMs: Long,
    val eventType: String,
    val details: String,
)

class ConnectionHistoryRepository {
    private val entries = mutableListOf<ConnectionHistoryEntry>()

    fun record(eventType: String, details: String) {
        entries.add(ConnectionHistoryEntry(System.currentTimeMillis(), eventType, details))
        if (entries.size > 200) {
            entries.removeAt(0)
        }
    }

    fun recent(limit: Int = 20): List<ConnectionHistoryEntry> = entries.takeLast(limit).reversed()
}
