package com.horus.audiocompanion.di

import android.content.Context
import com.horus.audiocompanion.audio.AcousticLocatorEngine
import com.horus.audiocompanion.audio.AndroidAudioInspector
import com.horus.audiocompanion.audio.AudioSessionCoordinator
import com.horus.audiocompanion.audio.HorusDspEngine
import com.horus.audiocompanion.audio.HorusMusicPlayer
import com.horus.audiocompanion.audio.HorusPcmPlayer
import com.horus.audiocompanion.audio.MaxBoostController
import com.horus.audiocompanion.audio.TransparencyMonitorEngine
import com.horus.audiocompanion.bluetooth.BleScannerManager
import com.horus.audiocompanion.data.AuthoritativeDeviceRepository
import com.horus.audiocompanion.data.HorusPreferencesRepository
import com.horus.audiocompanion.data.LocalAudioLibraryRepository
import com.horus.audiocompanion.multipoint.AndroidMultipointRepository
import com.horus.audiocompanion.multipoint.MultipointStatusManager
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
    fun provideHorusMusicPlayer(@ApplicationContext context: Context): HorusMusicPlayer =
        HorusMusicPlayer(context)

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
}
