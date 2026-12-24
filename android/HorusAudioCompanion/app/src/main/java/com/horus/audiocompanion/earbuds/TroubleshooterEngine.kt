package com.horus.audiocompanion.earbuds

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import com.horus.earbudscore.DiagnosticHypothesisEngine
import com.horus.earbudscore.DiagnosticObservation
import com.horus.earbudscore.FaultHypothesis
import com.horus.earbudscore.ObservationDomain

class TroubleshooterEngine(
    private val context: Context,
    private val boostCalibration: () -> String? = { null },
    private val activeCodec: () -> String? = { null },
) {
    enum class CheckId { BLUETOOTH_PERMISSIONS, BATTERY_EXEMPTION, AUDIO_ROUTE, MIC_EXCLUSIVITY, BOOST_CALIBRATION, BLUETOOTH_CODEC }
    data class Check(val id: CheckId, val passed: Boolean, val value: String)

    fun inspect(): List<Check> {
        val bt = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else true
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val exempt = runCatching { power?.isIgnoringBatteryOptimizations(context.packageName) == true }.getOrDefault(false)
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val outputs = audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
        val route = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        val micPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val micActive = audio?.getDevices(AudioManager.GET_DEVICES_INPUTS).orEmpty().any { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO }
        return listOf(
            Check(CheckId.BLUETOOTH_PERMISSIONS, bt, if (bt) "BLUETOOTH_SCAN + BLUETOOTH_CONNECT granted" else "Bluetooth scan/connect permission required"),
            Check(CheckId.BATTERY_EXEMPTION, exempt, if (exempt) "Battery optimization exemption observed" else "Battery optimization may suspend background detection"),
            Check(CheckId.AUDIO_ROUTE, route != null, route?.productName?.toString()?.ifBlank { "Bluetooth route" } ?: "No active Bluetooth audio route observed"),
            Check(CheckId.MIC_EXCLUSIVITY, micPermission && !micActive, if (!micPermission) "RECORD_AUDIO permission not granted" else if (micActive) "An input device is active; exclusivity cannot be ruled out" else "No active microphone input observed"),
            Check(CheckId.BOOST_CALIBRATION, !boostCalibration().isNullOrBlank(), boostCalibration() ?: "Boost calibration status not exposed"),
            Check(CheckId.BLUETOOTH_CODEC, !activeCodec().isNullOrBlank(), activeCodec() ?: "Active Bluetooth codec not exposed by Android"),
        )
    }

    /**
     * Wave 2 (WP05) non-breaking alignment with `:earbuds-core` [DiagnosticHypothesisEngine].
     * Converts software-observable checks into truthful [FaultHypothesis] entries that
     * never overclaim [ObservationDomain.PHYSICALLY_VERIFIED_HARDWARE_FAULT].
     */
    fun evaluateHypotheses(
        checks: List<Check> = inspect(),
        engine: DiagnosticHypothesisEngine = DiagnosticHypothesisEngine(),
    ): List<FaultHypothesis> = evaluateChecksToHypotheses(checks, engine)

    companion object {
        fun evaluateChecksToHypotheses(
            checks: List<Check>,
            engine: DiagnosticHypothesisEngine = DiagnosticHypothesisEngine(),
        ): List<FaultHypothesis> = engine.evaluateObservations(
            checks.map { check ->
                DiagnosticObservation(
                    domain = ObservationDomain.SOFTWARE_OBSERVABLE_SYMPTOM,
                    sourceCheckId = check.id.name,
                    summary = check.value,
                    passed = check.passed,
                )
            },
        )
    }
}
