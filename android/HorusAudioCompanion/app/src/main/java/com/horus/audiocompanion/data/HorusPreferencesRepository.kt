package com.horus.audiocompanion.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.horus.audiocompanion.ai.HorusAudioEnhancementMode
import com.horus.audiocompanion.audio.anc.LatencyLabRecord
import com.horus.audiocompanion.audio.anc.LatencyLabStoreCodec
import com.horus.audiocompanion.audio.dsp.HorusBassMode
import com.horus.audiocompanion.audio.dsp.HorusExplicitAudioMode
import com.horus.audiocompanion.audio.dsp.HorusExplicitAudioModePolicy
import com.horus.audiocompanion.audio.dsp.HorusGenesisMasteringConfig
import com.horus.audiocompanion.audio.dsp.HorusHapticIntensity
import com.horus.audiocompanion.audio.dsp.HorusMasteringEngineMode
import com.horus.audiocompanion.audio.dsp.HorusMasteringRouteProfile
import com.horus.audiocompanion.audio.guards.GuardId
import com.horus.audiocompanion.bluetooth.PerDeviceAudioProfile
import com.horus.audiocompanion.bluetooth.PerDeviceProfileCodec
import com.horus.audiocompanion.media.video.HdmiAudioOutputMode
import com.horus.audiocompanion.media.video.HorusVideoPlayerMode
import com.horus.audiocompanion.media.video.VideoDecoderPreference
import com.horus.audiocompanion.media.video.VideoOutputSettings
import com.horus.audiocompanion.ui.theme.AppLanguage
import com.horus.audiocompanion.ui.theme.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException
import java.util.Locale

/**
 * Pure-JVM codec for HORUS DataStore persistence (Slice 2 — HORUS-PERSIST-001).
 * Uses Locale.US for float serialization so Arabic/comma locales never corrupt saved values,
 * and safely falls back to defaults on corrupted, unknown, or non-finite values.
 */
object HorusPersistenceCodec {
    fun resolveSavedBoostIndex(savedIndex: Int?, legacyPercent: Int?): Int {
        if (savedIndex != null) return savedIndex.coerceIn(0, 1000)
        if (legacyPercent != null) return (legacyPercent.coerceIn(0, 100) * 10).coerceIn(0, 1000)
        return 0
    }

    fun encodeGenesisConfig(config: HorusGenesisMasteringConfig): String {
        val safePunch = if (config.djPunch.isFinite()) config.djPunch.coerceIn(0f, 1f) else 0.65f
        val safeDensity = if (config.loudnessDensity.isFinite()) config.loudnessDensity.coerceIn(0f, 1f) else 0.75f
        return listOf(
            "route=${config.routeProfile.name}",
            "engine=${config.engineMode.name}",
            "mode=${config.explicitMode.name}",
            "punch=${String.format(Locale.US, "%.4f", safePunch)}",
            "density=${String.format(Locale.US, "%.4f", safeDensity)}",
            "bassMgmt=${config.bassManagementEnabled}",
            "dynEq=${config.dynamicEqEnabled}",
            "aiVocal=${config.aiVocalPresenceEnabled}",
            "autoMaxVol=${config.autoMaxSystemVolume}",
            "unleashed=${config.unleashedOverride}",
            "unchainedOptIn=${config.unchainedOptIn}",
            "unchainedArmed=${config.unchainedArmed}",
            "bassMode=${config.bassMode.name}",
            "smartBassLim=${config.smartBassLimiterEnabled}",
            "haptic=${config.hapticIntensity.name}",
        ).joinToString("|")
    }

    fun decodeGenesisConfig(raw: String?): HorusGenesisMasteringConfig {
        val defaults = HorusGenesisMasteringConfig()
        if (raw.isNullOrBlank()) return defaults
        val map = raw.split("|")
            .mapNotNull { token ->
                val idx = token.indexOf('=')
                if (idx <= 0 || idx >= token.lastIndex) null
                else token.substring(0, idx).trim() to token.substring(idx + 1).trim()
            }
            .toMap()
        if (map.isEmpty()) return defaults

        val route = map["route"]?.let { v -> HorusMasteringRouteProfile.entries.firstOrNull { it.name == v } }
            ?: defaults.routeProfile
        val engine = map["engine"]?.let { v -> HorusMasteringEngineMode.entries.firstOrNull { it.name == v } }
            ?: defaults.engineMode
        val explicitMode = map["mode"]?.let { v -> HorusExplicitAudioMode.entries.firstOrNull { it.name == v } }
            ?: defaults.explicitMode
        val punch = map["punch"]?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
            ?: defaults.djPunch
        val density = map["density"]?.toFloatOrNull()?.takeIf { it.isFinite() }?.coerceIn(0f, 1f)
            ?: defaults.loudnessDensity
        val bassMgmt = map["bassMgmt"]?.toBooleanStrictOrNull() ?: defaults.bassManagementEnabled
        val dynEq = map["dynEq"]?.toBooleanStrictOrNull() ?: defaults.dynamicEqEnabled
        val aiVocal = map["aiVocal"]?.toBooleanStrictOrNull() ?: defaults.aiVocalPresenceEnabled
        val autoMaxVol = map["autoMaxVol"]?.toBooleanStrictOrNull() ?: defaults.autoMaxSystemVolume
        val unleashed = map["unleashed"]?.toBooleanStrictOrNull() ?: defaults.unleashedOverride
        val unchainedOptIn = map["unchainedOptIn"]?.toBooleanStrictOrNull() ?: defaults.unchainedOptIn
        val bassMode = map["bassMode"]?.let { v -> HorusBassMode.entries.firstOrNull { it.name == v } }
            ?: defaults.bassMode
        val smartBassLim = map["smartBassLim"]?.toBooleanStrictOrNull() ?: defaults.smartBassLimiterEnabled
        val haptic = map["haptic"]?.let { v -> HorusHapticIntensity.entries.firstOrNull { it.name == v } }
            ?: defaults.hapticIntensity

        return HorusExplicitAudioModePolicy.sanitize(defaults.copy(
            routeProfile = route,
            engineMode = engine,
            explicitMode = explicitMode,
            djPunch = punch,
            loudnessDensity = density,
            bassManagementEnabled = bassMgmt,
            dynamicEqEnabled = dynEq,
            aiVocalPresenceEnabled = aiVocal,
            autoMaxSystemVolume = autoMaxVol,
            unleashedOverride = unleashed,
            bassMode = bassMode,
            smartBassLimiterEnabled = smartBassLim,
            hapticIntensity = haptic,
            unchainedOptIn = unchainedOptIn,
            // Armed state is intentionally not restored after Process Death.
            unchainedArmed = false,
        ))
    }

    fun decodeEnhancementMode(raw: String?): HorusAudioEnhancementMode {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return HorusAudioEnhancementMode.STANDARD_DSP
        return HorusAudioEnhancementMode.entries.firstOrNull { it.name == trimmed }
            ?: HorusAudioEnhancementMode.STANDARD_DSP
    }
}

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
        val BASS_STRENGTH = intPreferencesKey("bass_strength")
        val MAXBOOST_ENABLED = booleanPreferencesKey("maxboost_enabled")
        val MAXBOOST_PERCENT = intPreferencesKey("maxboost_percent")
        val MAXBOOST_INDEX = intPreferencesKey("maxboost_index_0_1000")
        val GENESIS_MASTERING_CONFIG = stringPreferencesKey("genesis_mastering_config_v1")
        val ENHANCEMENT_MODE = stringPreferencesKey("audio_enhancement_mode_v1")
        val OVERLAY_ENABLED = booleanPreferencesKey("overlay_enabled")
        val LIBRARY_AUDIO_SORT = stringPreferencesKey("library_audio_sort")
        val LIBRARY_VIDEO_SORT = stringPreferencesKey("library_video_sort")
        val LIBRARY_AUDIO_CATEGORY = stringPreferencesKey("library_audio_category")
        val LIBRARY_MUSIC_TAB = stringPreferencesKey("library_music_tab")
        val LIBRARY_VIDEO_TAB = stringPreferencesKey("library_video_tab")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val APP_LANGUAGE = stringPreferencesKey("app_language")
        val MAX_BOOST_LIMIT_DB = floatPreferencesKey("max_boost_limit_db")
        val BOOST_WARN_THRESHOLD_DB = floatPreferencesKey("boost_warn_threshold_db")
        val EXTREME_BOOST_UNLOCKED = booleanPreferencesKey("extreme_boost_unlocked")
        val ENABLED_GUARDS = stringPreferencesKey("enabled_guards")
        val SESSION_LAUNCH_COUNT = intPreferencesKey("session_launch_count")
        val RATING_PROMPT_DISMISSED = booleanPreferencesKey("rating_prompt_dismissed")
        val DEVICE_TRUTH_PROBES = stringPreferencesKey("device_truth_probes_v1")
        val CALIBRATION_CONSENT = stringPreferencesKey("calibration_consent_v1")
        val PER_DEVICE_PROFILES = stringPreferencesKey("per_device_audio_profiles_v1")
        val LATENCY_LAB_RECORDS = stringPreferencesKey("latency_lab_records_v1")
        val ALLOW_MOBILE_DATA_IMAGES = booleanPreferencesKey("allow_mobile_data_images")
        val VIDEO_PLAYER_MODE = stringPreferencesKey("video_player_mode")
        val DEFAULT_DECODER_MODE = stringPreferencesKey("default_decoder_mode")
        val SEAMLESS_AUTO_FALLBACK = booleanPreferencesKey("seamless_auto_fallback")
        val HDMI_EXTERNAL_DISPLAY = booleanPreferencesKey("hdmi_external_display")
        val HDMI_AUDIO_MODE = stringPreferencesKey("hdmi_audio_mode")
        val PINNED_EXTERNAL_PA_DEVICES = stringSetPreferencesKey("pinned_external_pa_devices_v1")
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

    val bassStrength: Flow<Int> = safeData.map { (it[Keys.BASS_STRENGTH] ?: 0).coerceIn(0, 1000) }

    val maxBoostEnabled: Flow<Boolean> = safeData.map {
        it[Keys.MAXBOOST_ENABLED] ?: false
    }

    val maxBoostPercent: Flow<Int> = safeData.map {
        (it[Keys.MAXBOOST_PERCENT] ?: 0).coerceIn(0, 100)
    }

    val maxBoostIndex: Flow<Int> = safeData.map { prefs ->
        HorusPersistenceCodec.resolveSavedBoostIndex(
            savedIndex = prefs[Keys.MAXBOOST_INDEX],
            legacyPercent = prefs[Keys.MAXBOOST_PERCENT],
        )
    }

    val genesisMasteringConfig: Flow<HorusGenesisMasteringConfig> = safeData.map { prefs ->
        HorusPersistenceCodec.decodeGenesisConfig(prefs[Keys.GENESIS_MASTERING_CONFIG])
    }

    val enhancementMode: Flow<HorusAudioEnhancementMode> = safeData.map { prefs ->
        HorusPersistenceCodec.decodeEnhancementMode(prefs[Keys.ENHANCEMENT_MODE])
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

    suspend fun setBassStrength(strength: Int) {
        context.horusDataStore.edit { it[Keys.BASS_STRENGTH] = strength.coerceIn(0, 1000) }
    }

    suspend fun setMaxBoostEnabled(enabled: Boolean) {
        context.horusDataStore.edit { it[Keys.MAXBOOST_ENABLED] = enabled }
    }

    suspend fun setMaxBoostPercent(percent: Int) {
        val clampedPct = percent.coerceIn(0, 100)
        context.horusDataStore.edit {
            it[Keys.MAXBOOST_PERCENT] = clampedPct
            it[Keys.MAXBOOST_INDEX] = clampedPct * 10
        }
    }

    suspend fun setMaxBoostIndex(index: Int) {
        val clampedIdx = index.coerceIn(0, 1000)
        context.horusDataStore.edit {
            it[Keys.MAXBOOST_INDEX] = clampedIdx
            it[Keys.MAXBOOST_PERCENT] = (clampedIdx / 10).coerceIn(0, 100)
        }
    }

    suspend fun setGenesisMasteringConfig(config: HorusGenesisMasteringConfig) {
        context.horusDataStore.edit {
            it[Keys.GENESIS_MASTERING_CONFIG] = HorusPersistenceCodec.encodeGenesisConfig(config)
        }
    }

    suspend fun setEnhancementMode(mode: HorusAudioEnhancementMode) {
        context.horusDataStore.edit {
            it[Keys.ENHANCEMENT_MODE] = mode.name
        }
    }

    suspend fun setOverlayEnabled(enabled: Boolean) {
        context.horusDataStore.edit { it[Keys.OVERLAY_ENABLED] = enabled }
    }

    val settingsSnapshot: Flow<HorusSettingsSnapshot> = safeData.map { prefs ->
        val theme = prefs[Keys.THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() } ?: ThemeMode.DARK
        val lang = prefs[Keys.APP_LANGUAGE]?.let { runCatching { AppLanguage.valueOf(it) }.getOrNull() } ?: AppLanguage.SYSTEM
        val extremeUnlocked = prefs[Keys.EXTREME_BOOST_UNLOCKED] ?: false
        val maxLimit = (prefs[Keys.MAX_BOOST_LIMIT_DB] ?: 64.0f).coerceIn(6.0f, if (extremeUnlocked) 120.0f else 120.0f)
        val warnThreshold = (prefs[Keys.BOOST_WARN_THRESHOLD_DB] ?: 20.0f).coerceIn(6.0f, 64.0f)
        val guards = prefs[Keys.ENABLED_GUARDS]?.let { csv ->
            if (csv.isBlank()) emptySet() else csv.split(",").mapNotNull { n -> runCatching { GuardId.valueOf(n) }.getOrNull() }.toSet()
        } ?: GuardId.entries.toSet()
        HorusSettingsSnapshot(
            themeMode = theme,
            appLanguage = lang,
            maxBoostLimitDb = maxLimit,
            boostWarningThresholdDb = warnThreshold,
            extremeBoostUnlocked = extremeUnlocked,
            enabledGuards = guards,
            sessionLaunchCount = (prefs[Keys.SESSION_LAUNCH_COUNT] ?: 0).coerceAtLeast(0),
            ratingPromptDismissed = prefs[Keys.RATING_PROMPT_DISMISSED] ?: false,
        )
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.horusDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setAppLanguage(language: AppLanguage) {
        context.horusDataStore.edit { it[Keys.APP_LANGUAGE] = language.name }
    }

    suspend fun setBoostLimits(maxBoostLimitDb: Float, warningThresholdDb: Float) {
        context.horusDataStore.edit {
            it[Keys.MAX_BOOST_LIMIT_DB] = maxBoostLimitDb.coerceIn(6.0f, 120.0f)
            it[Keys.BOOST_WARN_THRESHOLD_DB] = warningThresholdDb.coerceIn(6.0f, 64.0f)
        }
    }

    suspend fun setExtremeBoostUnlocked(unlocked: Boolean) {
        context.horusDataStore.edit {
            it[Keys.EXTREME_BOOST_UNLOCKED] = unlocked
            if (unlocked) {
                it[Keys.MAX_BOOST_LIMIT_DB] = 120.0f
            } else if ((it[Keys.MAX_BOOST_LIMIT_DB] ?: 64.0f) > 64.0f) {
                it[Keys.MAX_BOOST_LIMIT_DB] = 64.0f
            }
        }
    }

    suspend fun setGuardEnabled(guardId: GuardId, enabled: Boolean) {
        context.horusDataStore.edit { prefs ->
            val current = prefs[Keys.ENABLED_GUARDS]?.let { csv ->
                if (csv.isBlank()) emptySet() else csv.split(",").mapNotNull { n -> runCatching { GuardId.valueOf(n) }.getOrNull() }.toSet()
            } ?: GuardId.entries.toSet()
            val updated = if (enabled) current + guardId else current - guardId
            prefs[Keys.ENABLED_GUARDS] = updated.sortedBy { it.ordinal }.joinToString(",") { it.name }
        }
    }

    suspend fun applyRestoredSettings(snapshot: HorusSettingsSnapshot) {
        context.horusDataStore.edit {
            it[Keys.THEME_MODE] = snapshot.themeMode.name
            it[Keys.APP_LANGUAGE] = snapshot.appLanguage.name
            it[Keys.MAX_BOOST_LIMIT_DB] = snapshot.maxBoostLimitDb.coerceIn(6.0f, 120.0f)
            it[Keys.BOOST_WARN_THRESHOLD_DB] = snapshot.boostWarningThresholdDb.coerceIn(6.0f, 64.0f)
            it[Keys.EXTREME_BOOST_UNLOCKED] = snapshot.extremeBoostUnlocked
            it[Keys.ENABLED_GUARDS] = snapshot.enabledGuards.sortedBy { g -> g.ordinal }.joinToString(",") { g -> g.name }
        }
    }

    suspend fun incrementSessionLaunchCount() {
        context.horusDataStore.edit { prefs ->
            prefs[Keys.SESSION_LAUNCH_COUNT] = (prefs[Keys.SESSION_LAUNCH_COUNT] ?: 0) + 1
        }
    }

    suspend fun dismissRatingPrompt() {
        context.horusDataStore.edit { it[Keys.RATING_PROMPT_DISMISSED] = true }
    }

    val deviceTruthProbesRaw: Flow<String?> = safeData.map { it[Keys.DEVICE_TRUTH_PROBES] }

    suspend fun saveDeviceTruthProbesRaw(encoded: String) {
        context.horusDataStore.edit { it[Keys.DEVICE_TRUTH_PROBES] = encoded }
    }

    /** "UNSET" | "ACCEPTED" | "DECLINED" */
    val calibrationConsentState: Flow<String> = safeData.map { it[Keys.CALIBRATION_CONSENT] ?: "UNSET" }

    suspend fun setCalibrationConsent(accepted: Boolean) {
        context.horusDataStore.edit { it[Keys.CALIBRATION_CONSENT] = if (accepted) "ACCEPTED" else "DECLINED" }
    }

    val perDeviceProfiles: Flow<Map<String, PerDeviceAudioProfile>> = safeData.map { prefs ->
        PerDeviceProfileCodec.decodeMap(prefs[Keys.PER_DEVICE_PROFILES])
    }

    suspend fun savePerDeviceProfile(profile: PerDeviceAudioProfile) {
        val clean = profile.normalized()
        context.horusDataStore.edit { prefs ->
            val current = PerDeviceProfileCodec.decodeMap(prefs[Keys.PER_DEVICE_PROFILES]).toMutableMap()
            current[clean.deviceKey] = clean
            prefs[Keys.PER_DEVICE_PROFILES] = PerDeviceProfileCodec.encodeMap(current)
        }
    }

    val allowMobileDataForImages: Flow<Boolean> = safeData.map { it[Keys.ALLOW_MOBILE_DATA_IMAGES] ?: false }

    suspend fun setAllowMobileDataForImages(allowed: Boolean) {
        context.horusDataStore.edit { it[Keys.ALLOW_MOBILE_DATA_IMAGES] = allowed }
    }

    val latencyLabRecords: Flow<Map<String, LatencyLabRecord>> = safeData.map { prefs ->
        LatencyLabStoreCodec.decodeMap(prefs[Keys.LATENCY_LAB_RECORDS])
    }

    suspend fun saveLatencyLabRecord(record: LatencyLabRecord) {
        context.horusDataStore.edit { prefs ->
            val current = LatencyLabStoreCodec.decodeMap(prefs[Keys.LATENCY_LAB_RECORDS]).toMutableMap()
            current[record.storageKey] = record
            prefs[Keys.LATENCY_LAB_RECORDS] = LatencyLabStoreCodec.encodeMap(current)
        }
    }

    val videoPlayerMode: Flow<HorusVideoPlayerMode> = safeData.map { prefs ->
        prefs[Keys.VIDEO_PLAYER_MODE]
            ?.let { runCatching { HorusVideoPlayerMode.valueOf(it) }.getOrNull() }
            ?: HorusVideoPlayerMode.INTERNAL
    }

    suspend fun setVideoPlayerMode(mode: HorusVideoPlayerMode) {
        context.horusDataStore.edit { it[Keys.VIDEO_PLAYER_MODE] = mode.name }
    }

    val videoOutputSettings: Flow<VideoOutputSettings> = safeData.map { prefs ->
        VideoOutputSettings(
            defaultDecoderMode = prefs[Keys.DEFAULT_DECODER_MODE]
                ?.let { runCatching { VideoDecoderPreference.valueOf(it) }.getOrNull() }
                ?: VideoDecoderPreference.HW,
            seamlessAutoFallback = prefs[Keys.SEAMLESS_AUTO_FALLBACK] ?: true,
            hdmiExternalDisplayEnabled = prefs[Keys.HDMI_EXTERNAL_DISPLAY] ?: true,
            hdmiAudioMode = prefs[Keys.HDMI_AUDIO_MODE]
                ?.let { runCatching { HdmiAudioOutputMode.valueOf(it) }.getOrNull() }
                ?: HdmiAudioOutputMode.PROCESSED_PCM,
        )
    }

    suspend fun setVideoOutputSettings(settings: VideoOutputSettings) {
        context.horusDataStore.edit { prefs ->
            prefs[Keys.DEFAULT_DECODER_MODE] = settings.defaultDecoderMode.name
            prefs[Keys.SEAMLESS_AUTO_FALLBACK] = settings.seamlessAutoFallback
            prefs[Keys.HDMI_EXTERNAL_DISPLAY] = settings.hdmiExternalDisplayEnabled
            prefs[Keys.HDMI_AUDIO_MODE] = settings.hdmiAudioMode.name
        }
    }

    val pinnedExternalPaDevices: Flow<Set<String>> = safeData.map { prefs ->
        prefs[Keys.PINNED_EXTERNAL_PA_DEVICES] ?: emptySet()
    }

    suspend fun setDevicePinnedAsExternalPa(deviceKey: String, pinned: Boolean) {
        val clean = deviceKey.trim()
        if (clean.isEmpty()) return
        context.horusDataStore.edit { prefs ->
            val current = (prefs[Keys.PINNED_EXTERNAL_PA_DEVICES] ?: emptySet()).toMutableSet()
            if (pinned) current.add(clean) else current.remove(clean)
            prefs[Keys.PINNED_EXTERNAL_PA_DEVICES] = current
        }
    }
}
