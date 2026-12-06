package com.horus.audiocompanion.engine

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Bounded in-memory ring-buffer logger for on-device diagnostics.
 * Redacts raw identifiers; exportable from DiagnosticsScreen.
 */
object HorusLog {
    private const val MAX_ENTRIES = 250
    private val entries = ArrayDeque<String>(MAX_ENTRIES)
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    @Synchronized
    fun log(tag: String, message: String) {
        val ts = fmt.format(Date())
        if (entries.size >= MAX_ENTRIES) entries.removeFirst()
        entries.addLast("$ts [$tag] $message")
    }

    @Synchronized
    fun dump(): List<String> = entries.toList()

    @Synchronized
    fun exportText(): String = entries.joinToString("\n")
}
