package com.horus.audiocompanion.di

import android.content.Context
import com.horus.audiocompanion.ai.DspHybridNativeBackendAdapter
import com.horus.audiocompanion.ai.HorusAiAudioEnhancementController
import com.horus.audiocompanion.ai.HorusAiBackendType
import com.horus.audiocompanion.ai.HorusAiCapability
import com.horus.audiocompanion.ai.HorusAiRuntimeHub
import com.horus.audiocompanion.ai.LiteRtAiBackend
import com.horus.audiocompanion.ai.OnnxRuntimeAiBackend
import com.horus.audiocompanion.ai.PendingExternalAiBackendAdapter
import com.horus.audiocompanion.audio.AcousticLocatorEngine
import com.horus.audiocompanion.audio.ActiveMicCoordinator
import com.horus.audiocompanion.audio.AndroidAudioInspector
import com.horus.audiocompanion.audio.AudioSessionCoordinator
import com.horus.audiocompanion.audio.HorusDspEngine
import com.horus.audiocompanion.audio.HorusMedia3AudioProcessor
import com.horus.audiocompanion.audio.HorusMusicPlayer
import com.horus.audiocompanion.audio.HorusNoiseCompensationEngine
import com.horus.audiocompanion.audio.HorusPcmPlayer
import com.horus.audiocompanion.audio.HorusSessionBrain
import com.horus.audiocompanion.audio.MaxBoostController
import com.horus.audiocompanion.audio.TransparencyMonitorEngine
import com.horus.audiocompanion.audio.boost.AndroidLoudnessEnhancerFactory
import com.horus.audiocompanion.audio.boost.HorusSystemVolumeController
import com.horus.audiocompanion.audio.boost.HorusVolumeBoostEngine
import com.horus.audiocompanion.audio.guards.HorusGuardsRegistry
import com.horus.audiocompanion.audio.guards.SessionGuard
import com.horus.audiocompanion.bluetooth.BleScannerManager
import com.horus.audiocompanion.data.AuthoritativeDeviceRepository
import com.horus.audiocompanion.data.HorusPreferencesRepository
import com.horus.audiocompanion.data.LocalAudioLibraryRepository
import com.horus.audiocompanion.multipoint.AndroidMultipointRepository
import com.horus.audiocompanion.multipoint.MultipointStatusManager
import com.horus.audiocompanion.touch.HorusTouchGuardController
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides
    @Singleton
    fun provideAuthoritativeDeviceRepository(@ApplicationContext context: Context): AuthoritativeDeviceRepository =
        AuthoritativeDeviceRepository(context)

    @Provides
    @Singleton
    fun provideBleScannerManager(
        @ApplicationContext context: Context,
        authoritativeRepo: AuthoritativeDeviceRepository,
    ): BleScannerManager = BleScannerManager(context, authoritativeRepo)

    @Provides
    @Singleton
    fun provideHorusPcmPlayer(): HorusPcmPlayer = HorusPcmPlayer()

    @Provides
    @Singleton
    fun provideHorusMusicPlayer(
        @ApplicationContext context: Context,
        media3Processor: HorusMedia3AudioProcessor,
    ): HorusMusicPlayer = HorusMusicPlayer(context, media3Processor)

    @Provides
    @Singleton
    fun provideAcousticLocatorEngine(@ApplicationContext context: Context): AcousticLocatorEngine =
        AcousticLocatorEngine(context)

    @Provides
    @Singleton
    fun provideHorusDspEngine(): HorusDspEngine = HorusDspEngine(audioSessionId = 0)

    @Provides
    @Singleton
    fun provideAndroidAudioInspector(@ApplicationContext context: Context): AndroidAudioInspector =
        AndroidAudioInspector(context)

    @Provides
    @Singleton
    fun provideMultipointStatusManager(): MultipointStatusManager = MultipointStatusManager()

    @Provides
    @Singleton
    fun provideAndroidMultipointRepository(
        @ApplicationContext context: Context,
        statusManager: MultipointStatusManager,
    ): AndroidMultipointRepository = AndroidMultipointRepository(context, statusManager)

    @Provides
    @Singleton
    fun providePreferencesRepository(@ApplicationContext context: Context): HorusPreferencesRepository =
        HorusPreferencesRepository(context)

    @Provides
    @Singleton
    fun provideMaxBoostController(
        @ApplicationContext context: Context,
        musicPlayer: HorusMusicPlayer,
        prefs: HorusPreferencesRepository,
    ): MaxBoostController = MaxBoostController(context, musicPlayer, prefs)

    @Provides
    @Singleton
    fun provideLocalAudioLibraryRepository(@ApplicationContext context: Context): LocalAudioLibraryRepository =
        LocalAudioLibraryRepository(context)

    @Provides
    @Singleton
    fun provideTransparencyMonitorEngine(@ApplicationContext context: Context): TransparencyMonitorEngine =
        TransparencyMonitorEngine(context)

    @Provides
    @Singleton
    fun provideAudioSessionCoordinator(): AudioSessionCoordinator = AudioSessionCoordinator()

    @Provides
    @Singleton
    fun provideHorusMedia3AudioProcessor(): HorusMedia3AudioProcessor = HorusMedia3AudioProcessor()

    @Provides
    @Singleton
    fun provideHorusSessionBrain(
        @ApplicationContext context: Context,
        boostEngine: HorusVolumeBoostEngine,
        prefs: HorusPreferencesRepository,
        maxBoostController: MaxBoostController,
    ): HorusSessionBrain = HorusSessionBrain(
        context = context,
        boostEngine = boostEngine,
        prefs = prefs,
        onRouteSafetyDisconnect = { reason -> maxBoostController.onSafeRouteDisconnect(reason) },
    )

    @Provides
    @Singleton
    fun provideHorusVolumeBoostEngine(@ApplicationContext context: Context): HorusVolumeBoostEngine =
        HorusVolumeBoostEngine(
            effectFactory = AndroidLoudnessEnhancerFactory(),
            ownPackageName = context.packageName,
            enableGlobalMixByDefault = false,
        )

    @Provides
    @Singleton
    fun provideHorusSystemVolumeController(@ApplicationContext context: Context): HorusSystemVolumeController =
        HorusSystemVolumeController(context)

    @Provides
    @Singleton
    fun provideHorusGuardsRegistry(@ApplicationContext context: Context): HorusGuardsRegistry =
        HorusGuardsRegistry(
            sessionGuard = SessionGuard(ownPackageName = context.packageName),
        )

    @Provides
    @Singleton
    fun provideHorusNoiseCompensationEngine(@ApplicationContext context: Context): HorusNoiseCompensationEngine =
        HorusNoiseCompensationEngine(context)

    @Provides
    @Singleton
    fun provideHorusTouchGuardController(@ApplicationContext context: Context): HorusTouchGuardController =
        HorusTouchGuardController(context)

    @Provides
    @Singleton
    fun provideActiveMicCoordinator(
        transparencyMonitor: TransparencyMonitorEngine,
        noiseCompensation: HorusNoiseCompensationEngine,
    ): ActiveMicCoordinator = ActiveMicCoordinator(
        onStopTransparency = { reason -> transparencyMonitor.stop(reason) },
        onStartTransparency = { transparencyMonitor.start(userConsented = true) },
        onStopVirtualShield = { noiseCompensation.stop() },
        onStartVirtualShield = { noiseCompensation.start(userConsented = true) },
        isTransparencyRunning = {
            val st = transparencyMonitor.state.value
            st.isEnabled || st.isSuspendedForInterruption
        },
        isVirtualShieldRunning = { noiseCompensation.state.value.isEnabled },
    )

    @Provides
    @Singleton
    fun provideHorusAiRuntimeHub(@ApplicationContext context: Context): HorusAiRuntimeHub {
        val hub = HorusAiRuntimeHub(
            initialAdapters = listOf(
                DspHybridNativeBackendAdapter(),
                OnnxRuntimeAiBackend(),
                LiteRtAiBackend(),
                PendingExternalAiBackendAdapter(
                    backendType = HorusAiBackendType.MEDIAPIPE_AUDIO,
                    supportedCapabilities = setOf(
                        HorusAiCapability.AMBIENT_NOISE_ANALYSIS,
                        HorusAiCapability.SPECTRAL_SCENE_CLASSIFICATION,
                    ),
                ),
                PendingExternalAiBackendAdapter(
                    backendType = HorusAiBackendType.DESKTOP_LAN_BRIDGE,
                    supportedCapabilities = setOf(HorusAiCapability.EXTENSIBLE_TASK_INFERENCE),
                    disabledByDefault = true,
                ),
            ),
        )
        hub.setModelsDirectory(java.io.File(context.filesDir, "ai_models"))
        return hub
    }

    @Provides
    @Singleton
    fun provideHorusAiAudioEnhancementController(
        aiRuntimeHub: HorusAiRuntimeHub,
    ): HorusAiAudioEnhancementController = HorusAiAudioEnhancementController(aiRuntimeHub = aiRuntimeHub)
}
