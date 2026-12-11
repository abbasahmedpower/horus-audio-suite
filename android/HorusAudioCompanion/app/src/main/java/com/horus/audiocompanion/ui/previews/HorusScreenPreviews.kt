package com.horus.audiocompanion.ui.previews

import android.content.res.Configuration
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import com.horus.audiocompanion.audio.AcousticLocatorUiState
import com.horus.audiocompanion.audio.MaxBoostDspState
import com.horus.audiocompanion.audio.MaxBoostUiState
import com.horus.audiocompanion.audio.MusicPlayerUiState
import com.horus.audiocompanion.audio.MusicTrackItem
import com.horus.audiocompanion.audio.SessionBrainUiState
import com.horus.audiocompanion.audio.TransparencyUiState
import com.horus.audiocompanion.audio.boost.BoostPolicyTier
import com.horus.audiocompanion.audio.boost.PerAppBoostOutcome
import com.horus.audiocompanion.audio.boost.PerAppExternalBoostUiModel
import com.horus.audiocompanion.audio.boost.SessionDiscoverySource
import com.horus.audiocompanion.bluetooth.BatteryFreshnessStatus
import com.horus.audiocompanion.bluetooth.HorusConnectionState
import com.horus.audiocompanion.bluetooth.IdentityConfidence
import com.horus.audiocompanion.data.AuthoritativeBatterySnapshot
import com.horus.audiocompanion.data.HorusSettingsSnapshot
import com.horus.audiocompanion.multipoint.MultipointUiState
import com.horus.audiocompanion.ui.BoostHeroScreen
import com.horus.audiocompanion.ui.EarbudsHubScreen
import com.horus.audiocompanion.ui.LabSettingsHubScreen
import com.horus.audiocompanion.ui.LibraryHubScreen
import com.horus.audiocompanion.ui.LibrarySegment
import com.horus.audiocompanion.ui.components.HorusPersistentMiniPlayer
import com.horus.audiocompanion.ui.components.HorusScreenStateCard
import com.horus.audiocompanion.ui.components.HorusScreenStateKind
import com.horus.audiocompanion.ui.components.HorusSwitch
import com.horus.audiocompanion.ui.theme.HorusAudioTheme
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.ui.theme.ThemeMode
import com.horus.audiocompanion.viewmodel.HorusDashboardUiState
import com.horus.audiocompanion.viewmodel.LibraryUiState

/**
 * Mandatory 4-configuration preview annotation (Light/Dark × EN/AR RTL) + 200% font scaling check.
 */
@Preview(name = "Light_EN", uiMode = Configuration.UI_MODE_NIGHT_NO, locale = "en", showBackground = true)
@Preview(name = "Dark_EN", uiMode = Configuration.UI_MODE_NIGHT_YES, locale = "en", showBackground = true)
@Preview(name = "Light_AR", uiMode = Configuration.UI_MODE_NIGHT_NO, locale = "ar", showBackground = true)
@Preview(name = "Dark_AR", uiMode = Configuration.UI_MODE_NIGHT_YES, locale = "ar", showBackground = true)
@Preview(name = "FontScale_200_AR", uiMode = Configuration.UI_MODE_NIGHT_YES, locale = "ar", fontScale = 2.0f, showBackground = true)
annotation class HorusFourConfigPreviews

private val sampleBoostState = MaxBoostUiState(
    volumeBoostEnabled = true,
    volumeBoostPercent = 50,
    policyTier = BoostPolicyTier.DEFAULT_SAFE,
    requestedGainDb = 3.0f,
    appliedGainDb = 3.0f,
    systemSoundPercent = 72,
    systemVolumeStep = 11,
    systemVolumeMaxStep = 15,
    dspState = MaxBoostDspState.HORUS_DSP_ACTIVE,
    activeRouteLabel = "Redmi Buds 4 Lite (Bluetooth A2DP)",
)

private val sampleSessionBrain = SessionBrainUiState(
    activePlaybackCount = 2,
    perAppResults = listOf(
        PerAppExternalBoostUiModel(
            packageName = "com.spotify.music",
            audioSessionId = 88,
            outcome = PerAppBoostOutcome.APPLIED,
            configuredGainDb = 3.0f,
            measuredDeltaDb = 2.9f,
            discoverySource = SessionDiscoverySource.BROADCAST_OPEN_EFFECT_SESSION,
            reason = "Verified LoudnessEnhancer active",
        ),
        PerAppExternalBoostUiModel(
            packageName = "com.google.android.youtube",
            audioSessionId = null,
            outcome = PerAppBoostOutcome.NOT_ANNOUNCED,
            reason = "Playback detected, but app did not announce OPEN_AUDIO_EFFECT_CONTROL_SESSION",
        ),
    ),
)

private val samplePlayerState = MusicPlayerUiState(
    playlist = listOf(
        MusicTrackItem("content://media/1", "Horus Acoustic Suite", "CyberHorus", 214_000L),
    ),
    currentIndex = 0,
    isPlaying = true,
    positionMs = 64_000L,
    durationMs = 214_000L,
    limiterGainReductionDb = 0.45f,
    activeAudioSessionId = 42,
)

private val sampleBatterySnap = AuthoritativeBatterySnapshot(
    deviceName = "Redmi Buds 4 Lite",
    modelNumber = "08C750",
    connectionState = HorusConnectionState.CONNECTED,
    identityConfidence = IdentityConfidence.CONFIRMED_REDMI_BUDS_4_LITE,
    leftPercent = 85,
    rightPercent = 80,
    casePercent = null,
    freshness = BatteryFreshnessStatus.FRESH,
)

@HorusFourConfigPreviews
@Composable
fun BoostHeroScreenPreview() {
    HorusAudioTheme(themeMode = ThemeMode.SYSTEM) {
        BoostHeroScreen(
            boostState = sampleBoostState,
            sessionBrainState = sampleSessionBrain,
            playerState = samplePlayerState,
            showDualPane = false,
            onToggleBoost = {},
            onBoostPercentChange = {},
            onSystemVolumePercentChange = {},
            onSelectSoundProfile = {},
            onToggleAbOriginal = {},
            onUpdateCustomBand = { _, _ -> },
            onResetEqFlat = {},
            onUndoEq = {},
            onRestoreSavedEq = {},
        )
    }
}

@HorusFourConfigPreviews
@Composable
fun EarbudsHubScreenPreview() {
    HorusAudioTheme(themeMode = ThemeMode.SYSTEM) {
        EarbudsHubScreen(
            snap = sampleBatterySnap,
            dashState = HorusDashboardUiState(),
            signalHistoryState = remember { mutableStateOf(floatArrayOf(65f, 70f, 68f, 74f)) },
            mpState = MultipointUiState(),
            transparencyState = TransparencyUiState(),
            locatorState = AcousticLocatorUiState(),
            hasBluetoothPermissions = true,
            showDualPane = false,
            onRequestPermissions = {},
            onRefresh = {},
            onStartTransparency = {},
            onStopTransparency = {},
            onRequestMicPermission = {},
            onSelectLocatorMode = {},
            onSelectLocatorChannel = {},
            onRefreshLocatorRoute = {},
            onStartLocator = {},
            onStopLocator = {},
            onToggleBgMonitoring = {},
            onToggleCrashReporting = {},
            onToggleScan = {},
            onSelectDevice = {},
            onRefreshMultipointLink = {},
            onToggleCallPriority = {},
        )
    }
}

@HorusFourConfigPreviews
@Composable
fun LibraryHubScreenPreview() {
    HorusAudioTheme(themeMode = ThemeMode.SYSTEM) {
        LibraryHubScreen(
            activeSegment = LibrarySegment.MUSIC,
            onSelectSegment = {},
            playerState = samplePlayerState,
            libraryState = LibraryUiState(hasAudioPermission = true, hasScannedOnce = true),
            onRequestAudioPermission = {},
            onRequestVideoPermission = {},
            onScanLibrary = {},
            onScanVideos = {},
            onSearchQueryChange = {},
            onClearSearchAndFilters = {},
            onPlayLibraryTrack = {},
            onImportMusic = {},
            onPlayTrack = {},
            onTogglePlayPause = {},
            onSeek = {},
            onNext = {},
            onPrevious = {},
            onToggleRepeat = {},
            onToggleShuffle = {},
            onSelectLibraryTab = {},
            onSelectAudioCategory = {},
            onSelectAudioSortOrder = {},
            onSelectVideoTab = {},
            onSelectVideoSortOrder = {},
            onMoveQueueItem = { _, _ -> },
            onSetPlaybackSpeed = {},
            onSetSleepTimerMinutes = {},
            onOpenVideoPlayer = {},
            onPlayLocalVideo = {},
            onPlayIptvStream = {},
        )
    }
}

@HorusFourConfigPreviews
@Composable
fun LabSettingsHubScreenPreview() {
    HorusAudioTheme(themeMode = ThemeMode.SYSTEM) {
        LabSettingsHubScreen(
            sessionBrainState = sampleSessionBrain,
            guardStatuses = emptyList(),
            settingsSnapshot = HorusSettingsSnapshot(),
            backgroundMonitoring = false,
            crashReportingOptIn = false,
            selectedDeviceAddress = null,
            updateStatusText = "stable",
            onRequestMicPermission = {},
            onRunTruthProbe = {},
            onToggleMeasuredSessionZero = {},
            onToggleShizukuDiscovery = {},
            onPollShizuku = {},
            onToggleExperimentalCapture = {},
            onSelectThemeMode = {},
            onSelectAppLanguage = {},
            onUpdateBoostLimits = { _, _ -> },
            onToggleGuard = { _, _ -> },
            onRestoreBackupSettings = {},
            onDismissRatingPrompt = {},
            onToggleBackgroundMonitoring = {},
            onToggleCrashReporting = {},
            onResetHighGainConfirmation = {},
            onCheckUpdates = {},
            onExportBenchmark = {},
        )
    }
}

@HorusFourConfigPreviews
@Composable
fun HorusCoreComponentsPreview() {
    HorusAudioTheme(themeMode = ThemeMode.SYSTEM) {
        Column(
            modifier = Modifier.padding(HorusDesignTokens.SpaceLg),
            verticalArrangement = Arrangement.spacedBy(HorusDesignTokens.SpaceMd),
        ) {
            HorusPersistentMiniPlayer(
                playerState = samplePlayerState,
                boostEnabled = true,
                effectiveBoostDb = 3.0f,
                onTogglePlayPause = {},
                onNextTrack = {},
                onOpenLibrary = {},
            )
            HorusSwitch(checked = true, onCheckedChange = {})
            HorusSwitch(checked = false, onCheckedChange = {})
            HorusScreenStateCard(kind = HorusScreenStateKind.LOADING)
            HorusScreenStateCard(kind = HorusScreenStateKind.OFFLINE, actionLabel = "Retry", onAction = {})
        }
    }
}
