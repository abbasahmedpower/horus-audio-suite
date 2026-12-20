package com.horus.audiocompanion.service

internal object HorusNotificationStateDeduper {
    fun shouldPost(previousKey: String?, nextKey: String): Boolean = previousKey != nextKey
}
