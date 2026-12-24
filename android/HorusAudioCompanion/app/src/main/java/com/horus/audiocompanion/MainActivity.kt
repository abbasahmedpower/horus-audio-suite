package com.horus.audiocompanion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.horus.audiocompanion.audio.ActiveMicMode
import com.horus.audiocompanion.data.LocalAudioLibraryFilter
import com.horus.audiocompanion.engine.HorusLog
import com.horus.audiocompanion.media.video.HorusVideoPlayerScreen
import com.horus.audiocompanion.media.video.SrtVttSubtitleParser
import com.horus.audiocompanion.media.video.SubtitleCue
import com.horus.audiocompanion.service.HorusAudioService
import com.horus.audiocompanion.service.HorusBoosterForegroundService
import com.horus.audiocompanion.service.QuickBoostOverlayService
import com.horus.audiocompanion.ui.HorusApp
import com.horus.audiocompanion.ui.HorusNavTab
import com.horus.audiocompanion.ui.HorusSection
import com.horus.audiocompanion.ui.LibrarySegment
import com.horus.audiocompanion.ui.QuickBoostScreen
import com.horus.audiocompanion.ui.theme.HorusAudioTheme
import com.horus.audiocompanion.viewmodel.DspViewModel
import com.horus.audiocompanion.viewmodel.HorusViewModel
import com.horus.audiocompanion.viewmodel.MaxBoostViewModel
import com.horus.audiocompanion.viewmodel.MultipointViewModel
import com.horus.audiocompanion.viewmodel.PlayerViewModel
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private val horusVm: HorusViewModel by viewModels()
    private val dspVm: DspViewModel by viewModels()
    private val multipointVm: MultipointViewModel by viewModels()
    private val playerVm: PlayerViewModel by viewModels()
    private val maxBoostVm: MaxBoostViewModel by viewModels()

    private var hasBluetoothPermissions by mutableStateOf(false)
    private var showQuickBoost by mutableStateOf(false)
    private var openSettingsRequested by mutableStateOf(false)
    private var requestedLibrarySegment by mutableStateOf(LibrarySegment.MUSIC)
    private var showVideoPlayer by mutableStateOf(false)
    private var selectedVideoUri by mutableStateOf<Uri?>(null)
    private var videoSubtitleCues by mutableStateOf<List<SubtitleCue>>(emptyList())
    private var pendingBenchmarkJson: String? = null

    private val safVideoLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            selectedVideoUri = uri
            showVideoPlayer = true
        }
    }

    private val safSubtitleLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch {
                val cues = withContext(Dispatchers.IO) {
                    val text = runCatching {
                        contentResolver.openInputStream(uri)?.use { stream ->
                            val buf = ByteArray(SrtVttSubtitleParser.MAX_SUBTITLE_BYTES + 1)
                            val read = stream.read(buf)
                            if (read <= 0 || read > SrtVttSubtitleParser.MAX_SUBTITLE_BYTES) "" else SrtVttSubtitleParser.decodeBytes(buf, read)
                        }
                    }.getOrNull().orEmpty()
                    SrtVttSubtitleParser.parse(text)
                }
                videoSubtitleCues = cues
            }
        }
    }

    private val safMusicLauncher = registerForActivityResult(
        ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            playerVm.importMusicUris(uris)
        }
    }

    private val safExportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val json = pendingBenchmarkJson ?: return@registerForActivityResult
        if (uri != null) {
            contentResolver.openOutputStream(uri)?.use { out ->
                out.write(json.toByteArray(Charsets.UTF_8))
            }
        }
        pendingBenchmarkJson = null
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasBluetoothPermissions = checkBluetoothPermissionsGranted()
        if (hasBluetoothPermissions) {
            multipointVm.refreshObservedLink(true)
            horusVm.onLifecycleStart(true)
        }
    }

    private val audioPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        playerVm.refreshAudioPermissionAndScan()
    }

    private val videoPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        playerVm.refreshVideoPermissionAndScan()
    }

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        dspVm.refreshTransparencyPermission()
        if (granted) {
            maxBoostVm.ensureRouteCalibrated("mic_permission_granted")
            when (dspVm.consumePendingMicMode()) {
                ActiveMicMode.TRANSPARENCY -> {
                    sendBoosterServiceAction(HorusBoosterForegroundService.ACTION_START_TRANSPARENCY)
                }
                ActiveMicMode.VIRTUAL_NOISE_SHIELD -> {
                    sendBoosterServiceAction(HorusBoosterForegroundService.ACTION_START_VIRTUAL_ANC)
                }
                ActiveMicMode.OFF -> Unit
            }
        } else {
            dspVm.onMicPermissionDenied()
        }
    }

    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) {
        maxBoostVm.refreshSystemState()
        if (Settings.canDrawOverlays(this)) {
            setOverlayServiceRunning(true)
            maxBoostVm.setOverlayEnabled(true)
        }
    }

    private fun setOverlayServiceRunning(enabled: Boolean) {
        val intent = Intent(this, QuickBoostOverlayService::class.java)
        if (enabled && Settings.canDrawOverlays(this)) {
            startService(intent)
        } else {
            stopService(intent)
        }
    }

    private fun requiredPermissions(): Array<String> = buildList {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    private fun checkBluetoothPermissionsGranted(): Boolean {
        val btPerms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return btPerms.all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }
    }

    private fun setBackgroundMonitoring(enabled: Boolean) {
        val intent = Intent(this, HorusAudioService::class.java)
        if (enabled) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) else startService(intent)
        } else {
            stopService(intent)
        }
    }

    private fun sendBoosterServiceAction(action: String) {
        val svc = Intent(this, HorusBoosterForegroundService::class.java).apply {
            this.action = action
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc) else startService(svc)
        }.onFailure { err ->
            val safeMsg = HorusLog.redactSecrets(err.message ?: err.javaClass.simpleName)
            if (BuildConfig.DEBUG) {
                android.util.Log.e("HorusMain", "Failed to start booster FGS action=$action: $safeMsg", err)
            } else {
                android.util.Log.e("HorusMain", "Failed to start booster FGS action=$action: $safeMsg")
            }
            if (action == HorusBoosterForegroundService.ACTION_START_TRANSPARENCY ||
                action == HorusBoosterForegroundService.ACTION_TOGGLE_TRANSPARENCY
            ) {
                dspVm.reportTransparencyStartRefused(
                    HorusLog.redactSecrets(err.message?.takeIf { it.isNotBlank() }
                        ?: "Failed to start Transparency foreground service"),
                )
            } else if (action == HorusBoosterForegroundService.ACTION_START_VIRTUAL_ANC) {
                dspVm.reportVirtualAncStartRefused()
            }
        }
    }

    private fun setBoosterServiceRunning(enabled: Boolean) {
        val svc = Intent(this, HorusBoosterForegroundService::class.java).apply {
            action = if (enabled) {
                HorusBoosterForegroundService.ACTION_START_BOOSTER
            } else {
                HorusBoosterForegroundService.ACTION_STOP_SERVICE
            }
        }
        if (enabled) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc) else startService(svc)
            }
        } else {
            runCatching { stopService(svc) }
        }
    }

    private fun handleNavigationIntent(incoming: Intent?) {
        if (incoming == null) return
        val decision = HorusNavigationIntentRouter.resolve(
            skipQuickBoostExtra = incoming.getBooleanExtra(QuickPanelActivity.EXTRA_SKIP_QUICK_BOOST, false),
            targetTab = incoming.getStringExtra(QuickPanelActivity.EXTRA_TARGET_TAB),
        )
        if (decision.skipQuickBoost) {
            showQuickBoost = false
        }
        if (decision.openSettings) {
            openSettingsRequested = true
        }
        decision.targetSection?.let { section ->
            section.toLibrarySegmentOrNull()?.let { seg -> requestedLibrarySegment = seg }
            horusVm.selectTab(section.toNavTab().ordinal)
        }
        // Security (S2 / R12-SEC02): Exported MainActivity MUST NOT let third-party apps trigger live mic capture
        // in release builds, and even in DEBUG builds rejects external app callers/referrers.
        if (BuildConfig.DEBUG && incoming.getBooleanExtra(EXTRA_START_TRANSPARENCY, false)) {
            val callerPkg = callingPackage
            val refHost = referrer?.host
            val isExternalCaller = (callerPkg != null && callerPkg != packageName) ||
                (refHost != null && refHost != packageName && refHost != "com.android.shell")
            if (isExternalCaller) {
                HorusLog.log("HorusMain", "BLOCKED_EXTERNAL_TRANSPARENCY_INTENT")
                return
            }
            dspVm.refreshTransparencyPermission()
            val nsEnabled = incoming.getBooleanExtra(HorusBoosterForegroundService.EXTRA_NS_ENABLED, false)
            val aecEnabled = incoming.getBooleanExtra(HorusBoosterForegroundService.EXTRA_AEC_ENABLED, false)
            val svc = Intent(this, HorusBoosterForegroundService::class.java).apply {
                action = HorusBoosterForegroundService.ACTION_START_TRANSPARENCY
                putExtra(HorusBoosterForegroundService.EXTRA_NS_ENABLED, nsEnabled)
                putExtra(HorusBoosterForegroundService.EXTRA_AEC_ENABLED, aecEnabled)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svc) else startService(svc)
            }.onFailure { err ->
                val safeMsg = HorusLog.redactSecrets(err.message ?: err.javaClass.simpleName)
                if (BuildConfig.DEBUG) {
                    android.util.Log.e("HorusMain", "Failed to start booster FGS action=START_TRANSPARENCY: $safeMsg", err)
                } else {
                    android.util.Log.e("HorusMain", "Failed to start booster FGS action=START_TRANSPARENCY: $safeMsg")
                }
                dspVm.reportTransparencyStartRefused(
                    HorusLog.redactSecrets(err.message?.takeIf { it.isNotBlank() }
                        ?: "Failed to start Transparency foreground service"),
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNavigationIntent(intent)
    }

    companion object {
        const val EXTRA_START_TRANSPARENCY = "horus_start_transparency"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        setTheme(R.style.Theme_Horus)
        if (savedInstanceState == null) {
            horusVm.incrementSessionLaunchCount()
        }
        handleNavigationIntent(intent)
        hasBluetoothPermissions = checkBluetoothPermissionsGranted()
        if (hasBluetoothPermissions) multipointVm.refreshObservedLink(true)

        lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> {
                        horusVm.onLifecycleStart(checkBluetoothPermissionsGranted())
                        maxBoostVm.refreshSystemState()
                    }
                    Lifecycle.Event.ON_RESUME -> {
                        playerVm.onAppResumed()
                        maxBoostVm.refreshSystemState()
                        dspVm.refreshTransparencyPermission()
                    }
                    Lifecycle.Event.ON_STOP -> horusVm.onLifecycleStop()
                    else -> Unit
                }
            },
        )

        setContent {
            val settingsSnap by horusVm.settingsSnapshot.collectAsStateWithLifecycle()
            HorusAudioTheme(
                themeMode = settingsSnap.themeMode,
                appLanguage = settingsSnap.appLanguage,
            ) {
                val quickBoostState by maxBoostVm.state.collectAsStateWithLifecycle()
                val sessionBrainState by maxBoostVm.sessionBrainState.collectAsStateWithLifecycle()
                LaunchedEffect(quickBoostState.volumeBoostEnabled) {
                    if (quickBoostState.volumeBoostEnabled) {
                        setBoosterServiceRunning(true)
                    }
                }
                LaunchedEffect(showVideoPlayer) {
                    if (showVideoPlayer) {
                        maxBoostVm.setHorusOwnPlaybackActive(true)
                    } else if (!quickBoostState.horusPlayerActive) {
                        maxBoostVm.setHorusOwnPlaybackActive(false)
                    }
                }
                if (showVideoPlayer) {
                    val libState by playerVm.libraryState.collectAsStateWithLifecycle()
                    val videoQueue = remember(libState.videos, libState.filteredVideos, selectedVideoUri) {
                        val list = libState.filteredVideos.ifEmpty { libState.videos }.map { Uri.parse(it.uriString) }
                        val sel = selectedVideoUri
                        when {
                            sel == null -> list
                            list.contains(sel) -> list
                            else -> listOf(sel) + list
                        }
                    }
                    HorusVideoPlayerScreen(
                        videoUri = selectedVideoUri,
                        subtitleCues = videoSubtitleCues,
                        horusAudioProcessor = playerVm.media3AudioProcessor,
                        systemVolumePercent = quickBoostState.systemSoundPercent,
                        onSystemVolumeChange = maxBoostVm::setSystemSoundPercent,
                        onPickVideo = { safVideoLauncher.launch(arrayOf("video/*")) },
                        onPickSubtitle = { safSubtitleLauncher.launch(arrayOf("*/*")) },
                        onSelectStreamUri = { streamUri ->
                            selectedVideoUri = streamUri
                        },
                        onAudioSessionBound = dspVm::bindActivePlayerSession,
                        externalBoostEnabled = quickBoostState.volumeBoostEnabled,
                        externalBoostDb = quickBoostState.requestedGainDb,
                        onExternalBoostEnabledChange = { enabled ->
                            maxBoostVm.setVolumeBoostEnabled(enabled)
                            setBoosterServiceRunning(enabled)
                        },
                        onExternalBoostDbChange = { db ->
                            val maxDb = quickBoostState.policyTier.maxGainDb.coerceAtLeast(1f)
                            val pct = ((db / maxDb) * 100f).toInt().coerceIn(0, 100)
                            maxBoostVm.setVolumeBoostPercent(pct)
                        },
                        videoQueue = videoQueue,
                        onBack = {
                            playerVm.onVideoPlaybackClosed()
                            showVideoPlayer = false
                        },
                    )
                } else if (showQuickBoost) {
                    QuickBoostScreen(
                        state = quickBoostState,
                        sessionBrainState = sessionBrainState,
                        onToggleVolumeBoost = { enabled ->
                            maxBoostVm.setVolumeBoostEnabled(enabled)
                            setBoosterServiceRunning(enabled)
                        },
                        onVolumeBoostPercentChange = maxBoostVm::setVolumeBoostPercent,
                        onSystemSoundPercentChange = maxBoostVm::setSystemSoundPercent,
                        onProbeTier3 = { maxBoostVm.probeTier3GlobalSessionZero() },
                        onOpenFullApp = { showQuickBoost = false },
                        onOpenPlayer = {
                            requestedLibrarySegment = LibrarySegment.MUSIC
                            horusVm.selectTab(HorusNavTab.LIBRARY.ordinal)
                            showQuickBoost = false
                        },
                        onOpenSettings = {
                            openSettingsRequested = true
                            showQuickBoost = false
                        },
                        onToggleOverlay = { enable ->
                            maxBoostVm.setOverlayEnabled(enable)
                            setOverlayServiceRunning(enable)
                        },
                        onRequestOverlayPermission = {
                            val intent = Intent(
                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:$packageName"),
                            )
                            overlayPermissionLauncher.launch(intent)
                        },
                        onDismissPanel = { moveTaskToBack(true) },
                    )
                } else {
                    HorusApp(
                        horusVm = horusVm,
                        dspVm = dspVm,
                        multipointVm = multipointVm,
                        playerVm = playerVm,
                        maxBoostState = quickBoostState,
                        sessionBrainState = sessionBrainState,
                        onToggleBoost = { enabled ->
                            maxBoostVm.setVolumeBoostEnabled(enabled)
                            val keepAlive = enabled ||
                                sessionBrainState.nightModeEnabled ||
                                sessionBrainState.systemMuted ||
                                sessionBrainState.bassStrength > 0 ||
                                dspVm.transparencyState.value.isEnabled ||
                                dspVm.transparencyState.value.isSuspendedForInterruption ||
                                dspVm.noiseCompensationState.value.isEnabled
                            setBoosterServiceRunning(keepAlive)
                        },
                        onEnsureBoosterServiceRunning = { setBoosterServiceRunning(true) },
                        onStartTransparencyService = {
                            sendBoosterServiceAction(HorusBoosterForegroundService.ACTION_START_TRANSPARENCY)
                        },
                        onStopTransparencyService = {
                            sendBoosterServiceAction(HorusBoosterForegroundService.ACTION_STOP_TRANSPARENCY)
                        },
                        onStartVirtualAncService = {
                            sendBoosterServiceAction(HorusBoosterForegroundService.ACTION_START_VIRTUAL_ANC)
                        },
                        onStopVirtualAncService = {
                            sendBoosterServiceAction(HorusBoosterForegroundService.ACTION_STOP_VIRTUAL_ANC)
                        },
                        onBoostPercentChange = maxBoostVm::setVolumeBoostPercent,
                        onSelectPolicyTier = maxBoostVm::setPolicyTier,
                        onUnlockExtremeBoost = maxBoostVm::setExtremeBoostUnlocked,
                        onSystemVolumePercentChange = maxBoostVm::setSystemSoundPercent,
                        initialLibrarySegment = requestedLibrarySegment,
                        onRunTruthProbe = maxBoostVm::runPerDeviceTruthProbe,
                        onAcceptCalibrationConsent = maxBoostVm::acceptCalibrationConsent,
                        onDeclineCalibrationConsent = maxBoostVm::declineCalibrationConsent,
                        onToggleMeasuredSessionZero = { maxBoostVm.setTier3GlobalMixOptIn(it) },
                        onToggleShizukuDiscovery = { maxBoostVm.setShizukuDiscoveryOptIn(it) },
                        onPollShizuku = { maxBoostVm.pollShizukuSessionsOnce() },
                        onToggleExperimentalCapture = { maxBoostVm.setExperimentalCaptureOptIn(it) },
                        onLimiterExperimentChanged = { maxBoostVm.setExperimentalDynamicsLimiterEnabled(it) },
                        onBuildOemDiagnosticsReport = { maxBoostVm.buildOemAudioDiagnosticsReport() },
                        onToggleEnhancedTracking = { maxBoostVm.setEnhancedSessionTrackingEnabled(it) },
                        onReconcileEnhancedSessions = { maxBoostVm.reconcileEnhancedSessionsOnce() },
                        hasBluetoothPermissions = hasBluetoothPermissions,
                        onToggleBackgroundMonitoring = ::setBackgroundMonitoring,
                        onRequestPermissions = { permissionLauncher.launch(requiredPermissions()) },
                        onRequestAudioPermission = {
                            audioPermissionLauncher.launch(LocalAudioLibraryFilter.requiredAudioPermission())
                        },
                        onRequestVideoPermission = {
                            videoPermissionLauncher.launch(LocalAudioLibraryFilter.requiredVideoPermissions())
                        },
                        onRequestMicPermission = {
                            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        },
                        onOpenQuickBoost = {
                            startActivity(Intent(this, QuickPanelActivity::class.java))
                        },
                        onOpenVideoPlayer = {
                            playerVm.onVideoPlaybackStarted()
                            showVideoPlayer = true
                        },
                        onPlayLocalVideo = { uri ->
                            selectedVideoUri = uri
                            playerVm.onVideoPlaybackStarted()
                            showVideoPlayer = true
                        },
                        onPlayIptvStream = { streamUri ->
                            selectedVideoUri = streamUri
                            playerVm.onVideoPlaybackStarted()
                            showVideoPlayer = true
                        },
                        initialShowSettings = openSettingsRequested,
                        onSettingsDismissed = { openSettingsRequested = false },
                        onImportMusic = { safMusicLauncher.launch(arrayOf("audio/*")) },
                        onExportBenchmarkSaf = { json ->
                            pendingBenchmarkJson = json
                            safExportLauncher.launch("horus_benchmark_report.json")
                        },
                    )
                }
            }
        }
    }
}
