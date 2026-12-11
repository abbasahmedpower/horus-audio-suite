package com.horus.audiocompanion.audio

import android.bluetooth.BluetoothA2dp
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.provider.Settings
import com.horus.audiocompanion.audio.boost.AcousticMeasurementStatus
import com.horus.audiocompanion.audio.boost.BoostPolicyTier
import com.horus.audiocompanion.audio.boost.BoostTruthSnapshot
import com.horus.audiocompanion.audio.boost.BoostVerificationStage
import com.horus.audiocompanion.audio.boost.HorusBoostPolicy
import com.horus.audiocompanion.audio.boost.HuabeBoostState
import com.horus.audiocompanion.audio.boost.RequestedBoostIntensity
import com.horus.audiocompanion.data.HorusPreferencesRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Pure deterministic math for HORUS MaxBoost gain and Android STREAM_MUSIC bounds.
 * Zero Android Context dependencies so every boundary can be unit-tested on JVM.
 */
object MaxBoostMath {
    const val MAX_GAIN_DB: Float = 64.0f
    const val WARNING_GATE_DB: Float = 20.0f
    const val LIMITER_CEILING_DB: Float = -1.0f

    fun sliderPercentToGainDb(percent: Int): Float {
        val clamped = percent.coerceIn(0, 100)
        return (clamped / 100.0f) * MAX_GAIN_DB
    }

    fun sliderPercentToGainDb(percent: Int, tier: BoostPolicyTier): Float =
        HorusBoostPolicy.intensityToTargetGainDb(RequestedBoostIntensity(percent.coerceIn(0, 100)), tier).db

    fun computeSystemVolumePercent(currentStep: Int, minStep: Int, maxStep: Int): Int {
        if (maxStep <= minStep) return 100
        val clamped = currentStep.coerceIn(minStep, maxStep)
        return (((clamped - minStep).toFloat() / (maxStep - minStep).toFloat()) * 100.0f)
            .roundToInt()
            .coerceIn(0, 100)
    }

    fun percentToStreamStep(percent: Int, minStep: Int, maxStep: Int): Int {
        if (maxStep <= minStep) return minStep
        val clamped = percent.coerceIn(0, 100)
        val step = minStep + ((clamped / 100.0f) * (maxStep - minStep)).roundToInt()
        return step.coerceIn(minStep, maxStep)
    }
}

enum class MaxBoostDspState {
    HORUS_DSP_ACTIVE,
    HORUS_DSP_READY_IDLE,
    HORUS_DSP_DISABLED,
    NOT_APPLIED_TO_EXTERNAL_APP,
}

enum class SystemVolumeCapability {
    SYSTEM_VOLUME_CONTROL_AVAILABLE,
    FIXED_VOLUME_DEVICE,
}

data class MaxBoostUiState(
    val volumeBoostEnabled: Boolean = false,
    val volumeBoostPercent: Int = 0,
    val policyTier: BoostPolicyTier = BoostPolicyTier.DEFAULT_SAFE,
    val requestedGainDb: Float = 0.0f,
    val appliedGainDb: Float = 0.0f,
    val limiterCeilingDb: Float = MaxBoostMath.LIMITER_CEILING_DB,
    val systemSoundPercent: Int = 50,
    val systemVolumeStep: Int = 0,
    val systemVolumeMinStep: Int = 0,
    val systemVolumeMaxStep: Int = 15,
    val systemVolumeFixed: Boolean = false,
    val dspState: MaxBoostDspState = MaxBoostDspState.HORUS_DSP_DISABLED,
    val systemVolumeCapability: SystemVolumeCapability = SystemVolumeCapability.SYSTEM_VOLUME_CONTROL_AVAILABLE,
    val activeRouteLabel: String = "Phone Speaker",
    val horusPlayerActive: Boolean = false,
    val overlayEnabled: Boolean = false,
    val canDrawOverlays: Boolean = false,
)

/**
 * Coordinates HORUS-owned SoftwarePcmProcessor Volume Boost (+0..+64 dB request with -1.0 dBTP limiter)
 * and real Android AudioManager STREAM_MUSIC volume synchronization.
 *
 * Truthfulness boundary:
 * - Volume Boost DSP applies ONLY to HORUS-owned playback (`HorusMusicPlayer`).
 * - System Sound controls `AudioManager.STREAM_MUSIC` within OS bounds (never ringer/alarm/call).
 * - External apps (Spotify, YouTube, browsers) are NEVER falsely claimed as DSP-processed.
 */
class MaxBoostController(
    private val context: Context,
    private val musicPlayer: HorusMusicPlayer,
    private val prefs: HorusPreferencesRepository,
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _state = MutableStateFlow(MaxBoostUiState())
    val state: StateFlow<MaxBoostUiState> = _state.asStateFlow()

    private val _truthSnapshot = MutableStateFlow(BoostTruthSnapshot())
    val truthSnapshot: StateFlow<BoostTruthSnapshot> = _truthSnapshot.asStateFlow()

    private val volumeAndRouteReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                onSafeRouteDisconnect("Headset disconnected (ACTION_AUDIO_BECOMING_NOISY)")
                return
            }
            refreshSystemState()
        }
    }
    private var receiverRegistered = false

    init {
        registerReceivers()
        refreshSystemState()

        scope.launch {
            val savedEnabled = prefs.maxBoostEnabled.first()
            val savedPercent = prefs.maxBoostPercent.first()
            val savedOverlay = prefs.overlayEnabled.first()
            // SafeGain rule: never automatically restore experimental high gain (> +6 dB) after restart.
            val safeTier = BoostPolicyTier.DEFAULT_SAFE
            val reqDb = MaxBoostMath.sliderPercentToGainDb(savedPercent, safeTier)
            musicPlayer.setMaxBoost(savedEnabled, savedPercent)
            _state.value = _state.value.copy(
                volumeBoostEnabled = savedEnabled,
                volumeBoostPercent = savedPercent,
                policyTier = safeTier,
                requestedGainDb = reqDb,
                appliedGainDb = if (savedEnabled) reqDb else 0.0f,
                overlayEnabled = savedOverlay,
            )
            recomputeDspState(musicPlayer.state.value)
        }

        scope.launch {
            musicPlayer.state.collect { playerState ->
                recomputeDspState(playerState)
            }
        }
    }

    private fun registerReceivers() {
        val filter = IntentFilter().apply {
            addAction("android.media.VOLUME_CHANGED_ACTION")
            addAction(AudioManager.ACTION_HEADSET_PLUG)
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(volumeAndRouteReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(volumeAndRouteReceiver, filter)
            }
            receiverRegistered = true
        }
    }

    fun refreshSystemState() {
        val isFixed = audioManager.isVolumeFixed
        val minStep = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { audioManager.getStreamMinVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
        } else {
            0
        }
        val maxStep = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(minStep + 1)
        val curStep = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(minStep, maxStep)
        val sysPercent = MaxBoostMath.computeSystemVolumePercent(curStep, minStep, maxStep)
        val routeLabel = detectActiveOutputRoute()
        val canOverlay = Settings.canDrawOverlays(context)

        _state.value = _state.value.copy(
            systemSoundPercent = sysPercent,
            systemVolumeStep = curStep,
            systemVolumeMinStep = minStep,
            systemVolumeMaxStep = maxStep,
            systemVolumeFixed = isFixed,
            systemVolumeCapability = if (isFixed) {
                SystemVolumeCapability.FIXED_VOLUME_DEVICE
            } else {
                SystemVolumeCapability.SYSTEM_VOLUME_CONTROL_AVAILABLE
            },
            activeRouteLabel = routeLabel,
            canDrawOverlays = canOverlay,
        )
    }

    fun setPolicyTier(tier: BoostPolicyTier) {
        val cur = _state.value
        val reqDb = MaxBoostMath.sliderPercentToGainDb(cur.volumeBoostPercent, tier)
        _state.value = cur.copy(
            policyTier = tier,
            requestedGainDb = reqDb,
            appliedGainDb = if (cur.volumeBoostEnabled) reqDb else 0.0f,
        )
        recomputeDspState(musicPlayer.state.value)
    }

    /**
     * Task 9 Safety: Instantly disable boost and drop to 0 dB on headset disconnect / route change.
     * Never auto-escalates policy tier.
     */
    fun onSafeRouteDisconnect(reason: String = "Output route changed / headset disconnected") {
        val cur = _state.value
        musicPlayer.setMaxBoost(enabled = false, percent = 0)
        _state.value = cur.copy(
            volumeBoostEnabled = false,
            policyTier = BoostPolicyTier.DEFAULT_SAFE,
            requestedGainDb = 0.0f,
            appliedGainDb = 0.0f,
            dspState = MaxBoostDspState.HORUS_DSP_DISABLED,
        )
        refreshSystemState()
        recomputeDspState(musicPlayer.state.value)
        _truthSnapshot.value = _truthSnapshot.value.copy(
            lastTransitionReason = reason,
        )
    }

    fun setVolumeBoostEnabled(enabled: Boolean) {
        val cur = _state.value
        val pct = cur.volumeBoostPercent
        val reqDb = MaxBoostMath.sliderPercentToGainDb(pct, cur.policyTier)
        musicPlayer.setMaxBoost(enabled, pct)
        _state.value = cur.copy(
            volumeBoostEnabled = enabled,
            requestedGainDb = reqDb,
            appliedGainDb = if (enabled) reqDb else 0.0f,
        )
        recomputeDspState(musicPlayer.state.value)
        scope.launch { prefs.setMaxBoostEnabled(enabled) }
    }

    fun setVolumeBoostPercent(percent: Int) {
        val clamped = percent.coerceIn(0, 100)
        val cur = _state.value
        val enabled = cur.volumeBoostEnabled
        val reqDb = MaxBoostMath.sliderPercentToGainDb(clamped, cur.policyTier)
        musicPlayer.setMaxBoost(enabled, clamped)
        _state.value = cur.copy(
            volumeBoostPercent = clamped,
            requestedGainDb = reqDb,
            appliedGainDb = if (enabled) reqDb else 0.0f,
        )
        recomputeDspState(musicPlayer.state.value)
        scope.launch { prefs.setMaxBoostPercent(clamped) }
    }

    fun setSystemSoundPercent(percent: Int) {
        val cur = _state.value
        if (cur.systemVolumeFixed) {
            refreshSystemState()
            return
        }
        val targetStep = MaxBoostMath.percentToStreamStep(percent, cur.systemVolumeMinStep, cur.systemVolumeMaxStep)
        runCatching {
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, 0)
        }
        refreshSystemState()
    }

    fun setOverlayEnabled(enabled: Boolean) {
        val canOverlay = Settings.canDrawOverlays(context)
        val effective = enabled && canOverlay
        _state.value = _state.value.copy(overlayEnabled = effective, canDrawOverlays = canOverlay)
        scope.launch { prefs.setOverlayEnabled(effective) }
    }

    private fun recomputeDspState(playerState: MusicPlayerUiState) {
        val playingHorus = playerState.isPlaying && !playerState.isPaused
        val cur = _state.value
        val enabled = cur.volumeBoostEnabled
        val dspState = when {
            !enabled -> MaxBoostDspState.HORUS_DSP_DISABLED
            playingHorus -> MaxBoostDspState.HORUS_DSP_ACTIVE
            else -> MaxBoostDspState.HORUS_DSP_READY_IDLE
        }
        _state.value = cur.copy(
            horusPlayerActive = playingHorus,
            dspState = dspState,
        )
        val huabeState = when {
            !enabled -> HuabeBoostState.DISABLED
            playingHorus -> HuabeBoostState.HORUS_IN_APP_ACTIVE
            else -> HuabeBoostState.ARMED
        }
        val stage = when {
            !enabled -> BoostVerificationStage.NONE
            playingHorus -> BoostVerificationStage.DIGITAL_OUTPUT_VERIFIED
            else -> BoostVerificationStage.OBJECT_CREATED
        }
        _truthSnapshot.value = BoostTruthSnapshot(
            state = huabeState,
            verificationStage = stage,
            policyTier = cur.policyTier,
            requestedEnabled = enabled,
            requestedGainDb = cur.requestedGainDb,
            configuredTargetGainMb = if (enabled) HorusBoostPolicy.dbToMillibels(cur.requestedGainDb).millibels else 0,
            appliedDigitalGainDb = if (enabled && playingHorus) cur.appliedGainDb else 0.0f,
            limiterGainReductionDb = if (playingHorus) playerState.limiterGainReductionDb else 0.0f,
            acousticMeasurementStatus = AcousticMeasurementStatus.NOT_MEASURED,
            measuredAcousticDeltaDbSpl = null,
            activeEngine = if (playingHorus) "HORUS_MEDIA3_SOFTWARE_PCM_4X_TP" else "STANDBY",
            targetSessionId = playerState.activeAudioSessionId,
            controlOwned = playingHorus,
            effectEnabled = enabled && playingHorus,
            outputRoute = cur.activeRouteLabel,
            lastTransitionReason = "dspState=$dspState, horusPlaying=$playingHorus",
            lastVerifiedAtMs = System.currentTimeMillis(),
        )
    }

    private fun detectActiveOutputRoute(): String {
        val devices = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull()
            ?: return "Phone Speaker"
        val priority = listOf(
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )
        for (type in priority) {
            val match = devices.firstOrNull { it.type == type }
            if (match != null) {
                val product = match.productName?.toString()?.trim()
                val kind = when (type) {
                    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "LE Audio"
                    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
                    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired Headset"
                    AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Audio"
                    else -> "External Output"
                }
                return if (!product.isNullOrBlank()) "$product ($kind)" else kind
            }
        }
        return "Phone Speaker"
    }

    fun release() {
        if (receiverRegistered) {
            runCatching { context.unregisterReceiver(volumeAndRouteReceiver) }
            receiverRegistered = false
        }
        scope.cancel()
    }
}
