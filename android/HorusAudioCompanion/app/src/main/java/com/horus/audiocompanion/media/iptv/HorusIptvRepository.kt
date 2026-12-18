package com.horus.audiocompanion.media.iptv

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class HorusIptvRepoState(
    val profiles: List<IptvPlaylistProfileEntity> = emptyList(),
    val activeProfileId: String? = null,
    val channels: List<HorusIptvChannel> = emptyList(),
    val favoriteIds: Set<String> = emptySet(),
    val epgPrograms: List<HorusEpgProgram> = emptyList(),
    val activeChannelId: String? = null,
    val backupStreamUrl: String? = null,
    val customUserAgent: String = StoredIptvCredentials.DEFAULT_IPTV_USER_AGENT,
    val connectionState: IptvStreamConnectionState = IptvStreamConnectionState.IDLE,
    val reconnectNotice: String? = null,
) {
    val enrichedChannels: List<HorusIptvChannel>
        get() = channels.map { it.copy(isFavorite = it.id in favoriteIds) }

    val categories: List<String>
        get() = listOf("All") + channels.map { it.groupTitle }.distinct().sorted()

    val activeChannel: HorusIptvChannel?
        get() = enrichedChannels.firstOrNull { it.id == activeChannelId }
}

/**
 * Shared reactive IPTV repository bridging the LIVE tab (`HorusIptvScreen`)
 * and the in-player IPTV Channel & Group Overlay Drawer (`HorusVideoPlayerScreen`).
 * Zero default/pirate channels — only user-loaded playlists are stored.
 */
object HorusIptvRepository {
    private val _state = MutableStateFlow(HorusIptvRepoState())
    val state: StateFlow<HorusIptvRepoState> = _state.asStateFlow()

    fun setProfiles(profiles: List<IptvPlaylistProfileEntity>, activeProfileId: String?) {
        _state.update { it.copy(profiles = profiles, activeProfileId = activeProfileId) }
    }

    fun setChannels(channels: List<HorusIptvChannel>) {
        _state.update { it.copy(channels = channels) }
    }

    fun setEpgPrograms(programs: List<HorusEpgProgram>) {
        _state.update { it.copy(epgPrograms = programs) }
    }

    fun toggleFavorite(channelId: String) {
        _state.update { cur ->
            val nextFavs = if (channelId in cur.favoriteIds) cur.favoriteIds - channelId else cur.favoriteIds + channelId
            cur.copy(favoriteIds = nextFavs)
        }
    }

    fun selectActiveChannel(channel: HorusIptvChannel?, backupUrl: String? = null) {
        _state.update {
            it.copy(
                activeChannelId = channel?.id,
                backupStreamUrl = backupUrl?.takeIf { u -> HorusIptvParser.isSafeStreamUrl(u) },
                connectionState = if (channel != null) IptvStreamConnectionState.CONNECTING else IptvStreamConnectionState.IDLE,
                reconnectNotice = null,
            )
        }
    }

    fun setCustomUserAgent(userAgent: String?) {
        _state.update { it.copy(customUserAgent = IptvPlaybackPolicy.sanitizeUserAgent(userAgent)) }
    }

    fun updateConnectionStatus(state: IptvStreamConnectionState, notice: String? = null) {
        _state.update { it.copy(connectionState = state, reconnectNotice = notice) }
    }

    fun clear() {
        _state.value = HorusIptvRepoState()
    }
}
