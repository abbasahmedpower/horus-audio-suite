package com.horus.audiocompanion.audio

import android.os.Build
import org.json.JSONObject

data class PhoneBenchmarkReport(
    val phoneModel: String,
    val manufacturer: String,
    val androidVersion: String,
    val dspBackend: String,
    val digitalGainDb: Float,
    val summedEqPeakDb: Float,
    val effectivePreampDb: Float,
    val limiterActive: Boolean,
    val limiterThresholdDb: Float?,
    val avSyncMedianMs: Double?,
    val avSyncP95Ms: Double?,
    val leftBatteryPercent: Int?,
    val rightBatteryPercent: Int?,
    val bleRssiDbm: Int?,
) {
    fun toJson(): String {
        val obj = JSONObject()
        obj.put("phone_model", phoneModel)
        obj.put("manufacturer", manufacturer)
        obj.put("android_version", androidVersion)
        obj.put("dsp_backend", dspBackend)
        obj.put("max_boost_db", digitalGainDb.toDouble())
        obj.put("summed_eq_peak_db", summedEqPeakDb.toDouble())
        obj.put("effective_preamp_db", effectivePreampDb.toDouble())
        obj.put("limiter_active", limiterActive)
        obj.put("limiter_threshold_db", limiterThresholdDb?.toDouble() ?: JSONObject.NULL)
        obj.put("av_sync_median_ms", avSyncMedianMs ?: JSONObject.NULL)
        obj.put("av_sync_p95_ms", avSyncP95Ms ?: JSONObject.NULL)
        obj.put("latency_status", if (avSyncMedianMs == null) "NOT_MEASURED" else "MEASURED")
        obj.put("left_battery_percent", leftBatteryPercent ?: JSONObject.NULL)
        obj.put("right_battery_percent", rightBatteryPercent ?: JSONObject.NULL)
        obj.put("ble_rssi_dbm", bleRssiDbm ?: JSONObject.NULL)
        return obj.toString(2)
    }

    companion object {
        fun fromDevice(
            dspConfig: DspAppliedConfig,
            avSyncMedianMs: Double?,
            avSyncP95Ms: Double?,
            leftBattery: Int?,
            rightBattery: Int?,
            bleRssi: Int?,
        ): PhoneBenchmarkReport = PhoneBenchmarkReport(
            phoneModel = Build.MODEL,
            manufacturer = Build.MANUFACTURER,
            androidVersion = Build.VERSION.RELEASE,
            dspBackend = dspConfig.engineBackendLabel,
            digitalGainDb = dspConfig.digitalGainDb,
            summedEqPeakDb = dspConfig.summedEqPeakDb,
            effectivePreampDb = dspConfig.effectivePreampDb,
            limiterActive = dspConfig.limiterActive,
            limiterThresholdDb = dspConfig.limiterThresholdDb,
            avSyncMedianMs = avSyncMedianMs,
            avSyncP95Ms = avSyncP95Ms,
            leftBatteryPercent = leftBattery,
            rightBatteryPercent = rightBattery,
            bleRssiDbm = bleRssi,
        )
    }
}
