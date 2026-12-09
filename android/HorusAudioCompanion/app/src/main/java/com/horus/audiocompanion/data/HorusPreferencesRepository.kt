package com.horus.audiocompanion.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException

private val Context.horusDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "horus_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

data class LibraryPreferences(
    val audioSortOrder: LibrarySortOrder = LibrarySortOrder.TITLE_ASC,
    val videoSortOrder: LibrarySortOrder = LibrarySortOrder.TITLE_ASC,
    val audioCategory: AudioLibraryCategory = AudioLibraryCategory.ALL_AUDIO,
    val musicTab: MusicLibraryTab = MusicLibraryTab.TRACKS,
    val videoTab: VideoLibraryTab = VideoLibraryTab.VIDEOS,
)

interface LibraryPreferencesStore {
    val libraryPreferences: Flow<LibraryPreferences>
    suspend fun setAudioSortOrder(sortOrder: LibrarySortOrder)
    suspend fun setVideoSortOrder(sortOrder: LibrarySortOrder)
    suspend fun setAudioCategory(category: AudioLibraryCategory)
    suspend fun setMusicTab(tab: MusicLibraryTab)
    suspend fun setVideoTab(tab: VideoLibraryTab)
}

class HorusPreferencesRepository(private val context: Context) : LibraryPreferencesStore {
    private object Keys {
        val OPT_IN_CRASH_REPORTING = booleanPreferencesKey("opt_in_crash_reporting")
        val SELECTED_DEVICE_ADDR = stringPreferencesKey("selected_device_address")
        val SOUND_PROFILE = stringPreferencesKey("sound_profile")
        val CUSTOM_EQ_BANDS = stringPreferencesKey("custom_eq_bands")
        val MAXBOOST_ENABLED = booleanPreferencesKey("maxboost_enabled")
        val MAXBOOST_PERCENT = intPreferencesKey("maxboost_percent")
        val OVERLAY_ENABLED = booleanPreferencesKey("overlay_enabled")
        val LIBRARY_AUDIO_SORT = stringPreferencesKey("library_audio_sort")
        val LIBRARY_VIDEO_SORT = stringPreferencesKey("library_video_sort")
        val LIBRARY_AUDIO_CATEGORY = stringPreferencesKey("library_audio_category")
        val LIBRARY_MUSIC_TAB = stringPreferencesKey("library_music_tab")
        val LIBRARY_VIDEO_TAB = stringPreferencesKey("library_video_tab")
    }

    private val safeData: Flow<Preferences> = context.horusDataStore.data.catch { exc ->
        if (exc is IOException) emit(emptyPreferences()) else throw exc
    }

    override val libraryPreferences: Flow<LibraryPreferences> = safeData.map { prefs ->
        LibraryPreferences(
            audioSortOrder = prefs[Keys.LIBRARY_AUDIO_SORT]
                ?.let { runCatching { LibrarySortOrder.valueOf(it) }.getOrNull() }
                ?: LibrarySortOrder.TITLE_ASC,
            videoSortOrder = prefs[Keys.LIBRARY_VIDEO_SORT]
                ?.let { runCatching { LibrarySortOrder.valueOf(it) }.getOrNull() }
                ?: LibrarySortOrder.TITLE_ASC,
            audioCategory = prefs[Keys.LIBRARY_AUDIO_CATEGORY]
                ?.let { runCatching { AudioLibraryCategory.valueOf(it) }.getOrNull() }
                ?: AudioLibraryCategory.ALL_AUDIO,
            musicTab = prefs[Keys.LIBRARY_MUSIC_TAB]
                ?.let { runCatching { MusicLibraryTab.valueOf(it) }.getOrNull() }
                ?: MusicLibraryTab.TRACKS,
            videoTab = prefs[Keys.LIBRARY_VIDEO_TAB]
                ?.let { runCatching { VideoLibraryTab.valueOf(it) }.getOrNull() }
                ?: VideoLibraryTab.VIDEOS,
        )
    }

    override suspend fun setAudioSortOrder(sortOrder: LibrarySortOrder) {
        context.horusDataStore.edit { it[Keys.LIBRARY_AUDIO_SORT] = sortOrder.name }
    }

    override suspend fun setVideoSortOrder(sortOrder: LibrarySortOrder) {
        context.horusDataStore.edit { it[Keys.LIBRARY_VIDEO_SORT] = sortOrder.name }
    }

    override suspend fun setAudioCategory(category: AudioLibraryCategory) {
        context.horusDataStore.edit { it[Keys.LIBRARY_AUDIO_CATEGORY] = category.name }
    }

    override suspend fun setMusicTab(tab: MusicLibraryTab) {
        context.horusDataStore.edit { it[Keys.LIBRARY_MUSIC_TAB] = tab.name }
    }

    override suspend fun setVideoTab(tab: VideoLibraryTab) {
        context.horusDataStore.edit { it[Keys.LIBRARY_VIDEO_TAB] = tab.name }
    }

    val optInCrashReporting: Flow<Boolean> = safeData.map {
        it[Keys.OPT_IN_CRASH_REPORTING] ?: false
    }

    val selectedDeviceAddress: Flow<String?> = safeData.map {
        it[Keys.SELECTED_DEVICE_ADDR]
    }

    val soundProfileName: Flow<String?> = safeData.map {
        it[Keys.SOUND_PROFILE]
    }

    val customEqBands: Flow<FloatArray?> = safeData.map { prefs ->
        val raw = prefs[Keys.CUSTOM_EQ_BANDS] ?: return@map null
        val parts = raw.split(",").mapNotNull { it.toFloatOrNull() }
        if (parts.size == 10 && parts.all { it.isFinite() }) parts.toFloatArray() else null
    }

    val maxBoostEnabled: Flow<Boolean> = safeData.map {
        it[Keys.MAXBOOST_ENABLED] ?: false
    }

    val maxBoostPercent: Flow<Int> = safeData.map {
        (it[Keys.MAXBOOST_PERCENT] ?: 0).coerceIn(0, 100)
    }

    val overlayEnabled: Flow<Boolean> = safeData.map {
        it[Keys.OVERLAY_ENABLED] ?: false
    }

    suspend fun setOptInCrashReporting(enabled: Boolean) {
        context.horusDataStore.edit { it[Keys.OPT_IN_CRASH_REPORTING] = enabled }
    }

    suspend fun setSelectedDeviceAddress(address: String?) {
        context.horusDataStore.edit {
            if (address == null) it.remove(Keys.SELECTED_DEVICE_ADDR) else it[Keys.SELECTED_DEVICE_ADDR] = address
        }
    }

    suspend fun setSoundProfile(profileName: String) {
        context.horusDataStore.edit { it[Keys.SOUND_PROFILE] = profileName }
    }

    suspend fun setCustomEqBands(bandsDb: FloatArray) {
        if (bandsDb.size == 10 && bandsDb.all { it.isFinite() }) {
            context.horusDataStore.edit {
                it[Keys.CUSTOM_EQ_BANDS] = bandsDb.joinToString(",")
            }
        }
    }

    suspend fun setMaxBoostEnabled(enabled: Boolean) {
        context.horusDataStore.edit { it[Keys.MAXBOOST_ENABLED] = enabled }
    }

    suspend fun setMaxBoostPercent(percent: Int) {
        context.horusDataStore.edit { it[Keys.MAXBOOST_PERCENT] = percent.coerceIn(0, 100) }
    }

    suspend fun setOverlayEnabled(enabled: Boolean) {
        context.horusDataStore.edit { it[Keys.OVERLAY_ENABLED] = enabled }
    }
}
