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
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject

object WidgetStateStore {
    private const val PREFS = "horus_widget_prefs"

    fun updateTelemetry(context: Context, left: Int?, right: Int?, rssiDbm: Int?, dspStatus: String) {
        val lr = "L: ${left?.let { "$it%" } ?: "N/A"} | R: ${right?.let { "$it%" } ?: "N/A"}"
        val rssi = rssiDbm?.let { "BLE RSSI: $it dBm" } ?: "BLE RSSI: Not Available"
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("lr_battery", lr)
            .putString("ble_rssi", rssi)
            .putString("dsp_status", dspStatus)
            .apply()
    }

    fun getSnapshot(context: Context): Triple<String, String, String> {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lr = p.getString("lr_battery", "L: N/A | R: N/A") ?: "L: N/A | R: N/A"
        val rssi = p.getString("ble_rssi", "BLE RSSI: Not Available") ?: "BLE RSSI: Not Available"
        val dsp = p.getString("dsp_status", "DSP: Idle") ?: "DSP: Idle"
        return Triple(lr, rssi, dsp)
    }
}

class RefreshWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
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
        val (lr, rssi, dspStatus) = WidgetStateStore.getSnapshot(context)
        provideContent { WidgetContent(lr, rssi, dspStatus) }
    }

    @Composable
    private fun WidgetContent(lr: String, rssi: String, dspStatus: String) {
        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .background(ColorProvider(Color(0xFF090B10)))
                .padding(12.dp)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(modifier = GlanceModifier.fillMaxWidth()) {
                Text(
                    text = "HORUS Audio Suite",
                    style = TextStyle(color = ColorProvider(Color(0xFFD4AF37)), fontWeight = FontWeight.Bold, fontSize = 14.sp),
                )
            }
            Spacer(modifier = GlanceModifier.height(4.dp))
            Text(text = lr, style = TextStyle(color = ColorProvider(Color(0xFFDEE2EC)), fontSize = 13.sp))
            Text(text = rssi, style = TextStyle(color = ColorProvider(Color(0xFF00E5FF)), fontSize = 11.sp))
            Spacer(modifier = GlanceModifier.height(6.dp))
            Row(modifier = GlanceModifier.fillMaxWidth()) {
                Text(
                    text = "$dspStatus  [Refresh]",
                    modifier = GlanceModifier.clickable(actionRunCallback<RefreshWidgetAction>()),
                    style = TextStyle(color = ColorProvider(Color(0xFF10B981)), fontSize = 11.sp),
                )
            }
        }
    }
}

class HorusBudsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = HorusBudsWidget()
}
