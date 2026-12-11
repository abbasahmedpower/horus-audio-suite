package com.horus.audiocompanion.data

import android.content.Context
import com.horus.audiocompanion.bluetooth.BatteryFreshnessStatus
import com.horus.audiocompanion.bluetooth.HorusConnectionState
import com.horus.audiocompanion.bluetooth.IdentityConfidence
import com.horus.audiocompanion.bluetooth.LidEventState
import com.horus.audiocompanion.bluetooth.MonitoringStatus
import com.horus.audiocompanion.bluetooth.TelemetrySource
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AuthoritativeBatterySnapshot(
    val deviceAddress: String? = null,
    val deviceName: String = "No device selected",
    val modelNumber: String? = null,
    val fastPairModelIdHex: String? = null,
    val identityConfidence: IdentityConfidence = IdentityConfidence.UNKNOWN_BLUETOOTH_DEVICE,
    val connectionState: HorusConnectionState = HorusConnectionState.DISCONNECTED,
    val monitoringStatus: MonitoringStatus = MonitoringStatus.MONITORING_STOPPED,
    val leftPercent: Int? = null,
    val leftCharging: Boolean = false,
    val rightPercent: Int? = null,
    val rightCharging: Boolean = false,
    val casePercent: Int? = null,
    val caseCharging: Boolean = false,
    val lidEvent: LidEventState = LidEventState.UNKNOWN,
    val freshness: BatteryFreshnessStatus = BatteryFreshnessStatus.UNAVAILABLE,
    val batterySource: String = "None",
    val batteryTelemetrySource: TelemetrySource = TelemetrySource.UNKNOWN,
    val lastUpdatedEpochMs: Long? = null,
    val lastRefreshAttemptEpochMs: Long? = null,
    val lastRefreshStatus: String? = null,
    val lastError: String? = null,
    val manualCatalogOverrideModelId: String? = null,
)

/**
 * Single authoritative source of truth shared across Main App, Background Service, and Glance Widget.
 * Persists last known valid readings and never overwrites valid previous data with fake live values.
 */
class AuthoritativeDeviceRepository(private val context: Context) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 3
        private const val PREFS = "horus_authoritative_state"
        private const val K_SCHEMA = "schema_version"
        private const val K_ADDR = "dev_addr"
        private const val K_NAME = "dev_name"
        private const val K_MODEL = "dev_model"
        private const val K_FP_MODEL_ID = "fp_model_id"
        private const val K_CONF = "dev_conf"
        private const val K_CONN = "conn_state"
        private const val K_MON = "mon_status"
        private const val K_LEFT = "left_pct"
        private const val K_LEFT_CHG = "left_chg"
        private const val K_RIGHT = "right_pct"
        private const val K_RIGHT_CHG = "right_chg"
        private const val K_CASE = "case_pct"
        private const val K_CASE_CHG = "case_chg"
        private const val K_LID = "lid_event"
        private const val K_FRESH = "freshness"
        private const val K_SRC = "source"
        private const val K_TEL_SRC = "telemetry_source"
        private const val K_TS = "last_ts"
        private const val K_REFRESH_TS = "last_refresh_ts"
        private const val K_REFRESH_STATUS = "last_refresh_status"
        private const val K_ERR = "last_err"
        private const val K_MANUAL_MODEL_ID = "manual_catalog_override_model_id"
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val _snapshot = MutableStateFlow(loadPersisted())
    val snapshot: StateFlow<AuthoritativeBatterySnapshot> = _snapshot.asStateFlow()

    private fun <T : Enum<T>> safeParseEnum(
        key: String,
        defaultValue: T,
        values: Array<T>,
    ): Pair<T, Boolean> {
        val raw = prefs.getString(key, null) ?: return defaultValue to true
        val matched = values.firstOrNull { it.name == raw }
        return if (matched != null) {
            matched to false
        } else {
            defaultValue to true
        }
    }

    private fun loadPersisted(): AuthoritativeBatterySnapshot {
        val storedSchema = prefs.getInt(K_SCHEMA, 1)
        val left = if (prefs.contains(K_LEFT)) prefs.getInt(K_LEFT, -1).takeIf { it in 0..100 } else null
        val right = if (prefs.contains(K_RIGHT)) prefs.getInt(K_RIGHT, -1).takeIf { it in 0..100 } else null
        val caseVal = if (prefs.contains(K_CASE)) prefs.getInt(K_CASE, -1).takeIf { it in 0..100 } else null
        val ts = if (prefs.contains(K_TS)) prefs.getLong(K_TS, 0L).takeIf { it > 0L } else null
        val refreshTs = if (prefs.contains(K_REFRESH_TS)) prefs.getLong(K_REFRESH_TS, 0L).takeIf { it > 0L } else null

        val (conf, confRecovered) = safeParseEnum(K_CONF, IdentityConfidence.UNKNOWN_BLUETOOTH_DEVICE, IdentityConfidence.entries.toTypedArray())
        val (conn, connRecovered) = safeParseEnum(K_CONN, HorusConnectionState.DISCONNECTED, HorusConnectionState.entries.toTypedArray())
        val (mon, monRecovered) = safeParseEnum(K_MON, MonitoringStatus.MONITORING_STOPPED, MonitoringStatus.entries.toTypedArray())
        val (fresh, freshRecovered) = safeParseEnum(K_FRESH, BatteryFreshnessStatus.UNAVAILABLE, BatteryFreshnessStatus.entries.toTypedArray())
        val (lid, lidRecovered) = safeParseEnum(K_LID, LidEventState.UNKNOWN, LidEventState.entries.toTypedArray())
        val (telSrc, telRecovered) = safeParseEnum(K_TEL_SRC, TelemetrySource.UNKNOWN, TelemetrySource.entries.toTypedArray())

        // Persist recovered defaults or migrated schema cleanly without crashing
        if (storedSchema < CURRENT_SCHEMA_VERSION || confRecovered || connRecovered || monRecovered || freshRecovered || lidRecovered || telRecovered) {
            prefs.edit()
                .putInt(K_SCHEMA, CURRENT_SCHEMA_VERSION)
                .putString(K_CONF, conf.name)
                .putString(K_CONN, conn.name)
                .putString(K_MON, mon.name)
                .putString(K_FRESH, fresh.name)
                .putString(K_LID, lid.name)
                .putString(K_TEL_SRC, telSrc.name)
                .apply()
        }

        return AuthoritativeBatterySnapshot(
            deviceAddress = prefs.getString(K_ADDR, null),
            deviceName = prefs.getString(K_NAME, "No device selected") ?: "No device selected",
            modelNumber = prefs.getString(K_MODEL, null),
            fastPairModelIdHex = prefs.getString(K_FP_MODEL_ID, null),
            identityConfidence = conf,
            connectionState = conn,
            monitoringStatus = mon,
            leftPercent = left,
            leftCharging = prefs.getBoolean(K_LEFT_CHG, false),
            rightPercent = right,
            rightCharging = prefs.getBoolean(K_RIGHT_CHG, false),
            casePercent = caseVal,
            caseCharging = prefs.getBoolean(K_CASE_CHG, false),
            lidEvent = lid,
            freshness = fresh,
            batterySource = prefs.getString(K_SRC, "None") ?: "None",
            batteryTelemetrySource = telSrc,
            lastUpdatedEpochMs = ts,
            lastRefreshAttemptEpochMs = refreshTs,
            lastRefreshStatus = prefs.getString(K_REFRESH_STATUS, null),
            lastError = prefs.getString(K_ERR, null),
            manualCatalogOverrideModelId = prefs.getString(K_MANUAL_MODEL_ID, null),
        )
    }

    @Synchronized
    fun updateSnapshot(transform: (AuthoritativeBatterySnapshot) -> AuthoritativeBatterySnapshot) {
        val next = transform(_snapshot.value)
        _snapshot.value = next
        val ed = prefs.edit()
            .putInt(K_SCHEMA, CURRENT_SCHEMA_VERSION)
            .putString(K_ADDR, next.deviceAddress)
            .putString(K_NAME, next.deviceName)
            .putString(K_MODEL, next.modelNumber)
            .putString(K_FP_MODEL_ID, next.fastPairModelIdHex)
            .putString(K_CONF, next.identityConfidence.name)
            .putString(K_CONN, next.connectionState.name)
            .putString(K_MON, next.monitoringStatus.name)
            .putBoolean(K_LEFT_CHG, next.leftCharging)
            .putBoolean(K_RIGHT_CHG, next.rightCharging)
            .putBoolean(K_CASE_CHG, next.caseCharging)
            .putString(K_LID, next.lidEvent.name)
            .putString(K_FRESH, next.freshness.name)
            .putString(K_SRC, next.batterySource)
            .putString(K_TEL_SRC, next.batteryTelemetrySource.name)
            .putString(K_REFRESH_STATUS, next.lastRefreshStatus)
            .putString(K_ERR, next.lastError)
            .putString(K_MANUAL_MODEL_ID, next.manualCatalogOverrideModelId)

        if (next.leftPercent != null) ed.putInt(K_LEFT, next.leftPercent) else ed.remove(K_LEFT)
        if (next.rightPercent != null) ed.putInt(K_RIGHT, next.rightPercent) else ed.remove(K_RIGHT)
        if (next.casePercent != null) ed.putInt(K_CASE, next.casePercent) else ed.remove(K_CASE)
        if (next.lastUpdatedEpochMs != null) ed.putLong(K_TS, next.lastUpdatedEpochMs) else ed.remove(K_TS)
        if (next.lastRefreshAttemptEpochMs != null) ed.putLong(K_REFRESH_TS, next.lastRefreshAttemptEpochMs) else ed.remove(K_REFRESH_TS)
        ed.apply()
    }
}
