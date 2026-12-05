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
import com.horus.audiocompanion.bluetooth.BleScannerManager
import com.horus.audiocompanion.data.AuthoritativeBatterySnapshot
import com.horus.audiocompanion.data.AuthoritativeDeviceRepository
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Widget Refresh Action:
 * Attempts a real bounded BLE scan when permissions and Bluetooth allow.
 * Preserves previous valid battery values on failure and updates status honestly.
 */
class RefreshWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val repo = AuthoritativeDeviceRepository(context)
        val scanner = BleScannerManager(context, repo)
        if (!scanner.hasScanPermission()) {
            repo.updateSnapshot { it.copy(lastError = "Permission required in app to refresh") }
        } else if (!scanner.isBluetoothEnabled()) {
            repo.updateSnapshot { it.copy(lastError = "Bluetooth is turned off") }
        } else {
            scanner.startScan(timeoutMs = 8_000L)
            delay(8_200L)
            scanner.stopScan()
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
        val manager = GlanceAppWidgetManager(applicationContext)
        val ids = manager.getGlanceIds(HorusBudsWidget::class.java)
        ids.forEach { id -> HorusBudsWidget().update(applicationContext, id) }
        return Result.success()
    }
}

class HorusBudsWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snap = AuthoritativeDeviceRepository(context).snapshot.value
        provideContent { WidgetContent(snap) }
    }

    @Composable
    private fun WidgetContent(snap: AuthoritativeBatterySnapshot) {
        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        val updatedStr = snap.lastUpdatedEpochMs?.let { "Updated ${timeFmt.format(Date(it))}" } ?: "No observation yet"
        val lrText = "L: ${snap.leftPercent?.let { "$it%" } ?: "--"}   R: ${snap.rightPercent?.let { "$it%" } ?: "--"}"
        val caseText = snap.casePercent?.let { "Case: $it%" } ?: "Case: Unavailable"
        val statusLine = snap.lastError ?: "${snap.connectionState.name} • $updatedStr"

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
