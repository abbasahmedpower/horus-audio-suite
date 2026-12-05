package com.horus.audiocompanion.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.horus.audiocompanion.MainActivity
import com.horus.audiocompanion.bluetooth.BatteryFreshnessStatus
import com.horus.audiocompanion.bluetooth.BleScannerManager
import com.horus.audiocompanion.bluetooth.ScanStartOutcome
import com.horus.audiocompanion.data.AuthoritativeBatterySnapshot
import com.horus.audiocompanion.data.AuthoritativeDeviceRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@EntryPoint
@InstallIn(SingletonComponent::class)
interface HorusWidgetEntryPoint {
    fun scanner(): BleScannerManager
    fun authoritativeRepo(): AuthoritativeDeviceRepository
}

/**
 * Widget Refresh Action:
 * Uses the SINGLE shared @Singleton BleScannerManager via Hilt EntryPoint (respecting global throttle),
 * awaits real scan completion, and preserves previous valid readings on failure/no-data.
 */
class RefreshWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val ep = EntryPointAccessors.fromApplication(context.applicationContext, HorusWidgetEntryPoint::class.java)
        val repo = ep.authoritativeRepo()
        val scanner = ep.scanner()

        val prevTs = repo.snapshot.value.lastUpdatedEpochMs
        val outcome = scanner.startScanWithOutcome(timeoutMs = 8_000L)
        val nowMs = System.currentTimeMillis()
        when (outcome) {
            ScanStartOutcome.PERMISSION_DENIED -> repo.updateSnapshot {
                it.copy(lastRefreshAttemptEpochMs = nowMs, lastRefreshStatus = "Permission required in app")
            }
            ScanStartOutcome.BLUETOOTH_DISABLED -> repo.updateSnapshot {
                it.copy(lastRefreshAttemptEpochMs = nowMs, lastRefreshStatus = "Bluetooth is turned off")
            }
            ScanStartOutcome.THROTTLED -> repo.updateSnapshot {
                it.copy(lastRefreshAttemptEpochMs = nowMs, lastRefreshStatus = "Scan throttled; try again shortly")
            }
            ScanStartOutcome.UNAVAILABLE -> repo.updateSnapshot {
                it.copy(lastRefreshAttemptEpochMs = nowMs, lastRefreshStatus = "BLE scanner unavailable")
            }
            ScanStartOutcome.STARTED, ScanStartOutcome.ALREADY_RUNNING -> {
                withTimeoutOrNull(9_000L) {
                    scanner.isScanning.first { !it }
                }
                val newTs = repo.snapshot.value.lastUpdatedEpochMs
                val msg = if (newTs != null && newTs != prevTs) {
                    "Refreshed with live data"
                } else {
                    "No new Fast Pair broadcast"
                }
                repo.updateSnapshot {
                    it.copy(lastRefreshAttemptEpochMs = System.currentTimeMillis(), lastRefreshStatus = msg)
                }
            }
        }
        HorusBudsWidget().update(context, glanceId)
    }
}

@HiltWorker
class WidgetRefreshWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        // Redraws persisted state cleanly without pretending to run a fresh BLE scan.
        val manager = GlanceAppWidgetManager(applicationContext)
        val ids = manager.getGlanceIds(HorusBudsWidget::class.java)
        ids.forEach { id -> HorusBudsWidget().update(applicationContext, id) }
        return Result.success()
    }
}

class HorusBudsWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val ep = EntryPointAccessors.fromApplication(context.applicationContext, HorusWidgetEntryPoint::class.java)
        val snap = ep.authoritativeRepo().snapshot.value
        provideContent { WidgetContent(snap) }
    }

    @Composable
    private fun WidgetContent(snap: AuthoritativeBatterySnapshot) {
        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        val updatedStr = snap.lastUpdatedEpochMs?.let { "Observed ${timeFmt.format(Date(it))}" } ?: "No observation yet"
        val lrText = "L: ${snap.leftPercent?.let { "$it%" } ?: "--"}   R: ${snap.rightPercent?.let { "$it%" } ?: "--"}"
        val caseText = snap.casePercent?.let { "Case: $it%" } ?: "Case: Unavailable"
        val freshnessStr = when (snap.freshness) {
            BatteryFreshnessStatus.FRESH -> "Fresh"
            BatteryFreshnessStatus.STALE -> "Stale"
            BatteryFreshnessStatus.UNAVAILABLE -> "Unavailable"
        }
        val statusLine = snap.lastRefreshStatus ?: "$freshnessStr • $updatedStr"

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(ColorProvider(Color(0xFF0A0D14)))
                .padding(12.dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(modifier = GlanceModifier.fillMaxWidth()) {
                Text(
                    text = snap.deviceName,
                    style = TextStyle(color = ColorProvider(Color(0xFFD4AF37)), fontWeight = FontWeight.Bold, fontSize = 14.sp),
                )
            }
            Spacer(modifier = GlanceModifier.height(4.dp))
            Text(
                text = "$lrText  |  $caseText",
                style = TextStyle(color = ColorProvider(Color(0xFFF3F6FC)), fontWeight = FontWeight.Medium, fontSize = 15.sp),
            )
            Spacer(modifier = GlanceModifier.height(4.dp))
            Text(
                text = statusLine,
                style = TextStyle(color = ColorProvider(Color(0xFF9AA4B2)), fontSize = 11.sp),
            )
            Spacer(modifier = GlanceModifier.height(6.dp))
            Row(modifier = GlanceModifier.fillMaxWidth()) {
                Text(
                    text = "Refresh",
                    modifier = GlanceModifier.clickable(actionRunCallback<RefreshWidgetAction>()),
                    style = TextStyle(color = ColorProvider(Color(0xFF38BDF8)), fontWeight = FontWeight.Bold, fontSize = 12.sp),
                )
            }
        }
    }
}

class HorusBudsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = HorusBudsWidget()
}
