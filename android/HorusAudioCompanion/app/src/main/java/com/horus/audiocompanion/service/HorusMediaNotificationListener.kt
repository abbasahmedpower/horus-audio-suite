package com.horus.audiocompanion.service

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Optional opt-in NotificationListenerService for identifying active media notifications
 * when the user explicitly grants Notification Access in Android Settings.
 */
class HorusMediaNotificationListener : NotificationListenerService() {
    companion object {
        private val _activeMediaPackages = MutableStateFlow<Set<String>>(emptySet())
        val activeMediaPackages: StateFlow<Set<String>> = _activeMediaPackages.asStateFlow()
    }

    override fun onListenerConnected() {
        refreshActiveNotifications()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        refreshActiveNotifications()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        refreshActiveNotifications()
    }

    private fun refreshActiveNotifications() {
        val pkgs = runCatching {
            activeNotifications
                ?.filter { it.notification?.extras?.containsKey("android.mediaSession") == true }
                ?.mapNotNull { it.packageName }
                ?.toSet()
                ?: emptySet()
        }.getOrDefault(emptySet())
        _activeMediaPackages.value = pkgs
    }
}
