package com.horus.audiocompanion.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.color.ColorProvider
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
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.horus.audiocompanion.MainActivity
import com.horus.audiocompanion.R
import com.horus.audiocompanion.audio.MaxBoostController
import com.horus.audiocompanion.bluetooth.BatteryFreshnessStatus
import com.horus.audiocompanion.bluetooth.BleScannerManager
import com.horus.audiocompanion.bluetooth.ScanStartOutcome
import com.horus.audiocompanion.bluetooth.TelemetrySource
import com.horus.audiocompanion.data.AuthoritativeBatterySnapshot
import com.horus.audiocompanion.data.AuthoritativeDeviceRepository
import com.horus.audiocompanion.ui.theme.DarkColors
import com.horus.audiocompanion.ui.theme.HorusDesignTokens
import com.horus.audiocompanion.ui.theme.LightColors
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
    fun maxBoostController(): MaxBoostController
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
                it.copy(lastRefreshAttemptEpochMs = nowMs, lastRefreshStatus = context.getString(R.string.widget_status_perm))
            }
            ScanStartOutcome.BLUETOOTH_DISABLED -> repo.updateSnapshot {
                it.copy(lastRefreshAttemptEpochMs = nowMs, lastRefreshStatus = context.getString(R.string.widget_status_bt_off))
            }
            ScanStartOutcome.THROTTLED -> repo.updateSnapshot {
                it.copy(lastRefreshAttemptEpochMs = nowMs, lastRefreshStatus = context.getString(R.string.widget_status_throttled))
            }
            ScanStartOutcome.UNAVAILABLE -> repo.updateSnapshot {
                it.copy(lastRefreshAttemptEpochMs = nowMs, lastRefreshStatus = context.getString(R.string.widget_status_unavailable))
            }
            ScanStartOutcome.STARTED, ScanStartOutcome.ALREADY_RUNNING -> {
                withTimeoutOrNull(9_000L) {
                    scanner.isScanning.first { !it }
                }
                val newTs = repo.snapshot.value.lastUpdatedEpochMs
                val msg = if (newTs != null && newTs != prevTs) {
                    context.getString(R.string.widget_status_refreshed)
                } else {
                    context.getString(R.string.widget_status_no_broadcast)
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
        val manager = GlanceAppWidgetManager(applicationContext)
        val ids = manager.getGlanceIds(HorusBudsWidget::class.java)
        ids.forEach { id -> HorusBudsWidget().update(applicationContext, id) }
        return Result.success()
    }
}

/**
 * Glance Home Widget with full Design System parity (Task 6):
 * - Adaptive Light/Dark Stitch palette via Glance `ColorProvider(day, night)`.
 * - Rounded squircle container (`HorusDesignTokens.RadiusCard`).
 * - Shows Boost status (Hero) + Honest Earbuds L/R/Case telemetry (localized EN/AR).
 */
class HorusBudsWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(
            DpSize(120.dp, 80.dp),
            DpSize(200.dp, 110.dp),
            DpSize(280.dp, 180.dp),
        ),
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val ep = EntryPointAccessors.fromApplication(context.applicationContext, HorusWidgetEntryPoint::class.java)
        val snap = ep.authoritativeRepo().snapshot.value
        val boost = ep.maxBoostController().state.value
        provideContent {
            WidgetContent(
                context = context,
                snap = snap,
                boostEnabled = boost.volumeBoostEnabled,
                appliedBoostDb = boost.appliedGainDb,
            )
        }
    }

    @Composable
    private fun WidgetContent(
        context: Context,
        snap: AuthoritativeBatterySnapshot,
        boostEnabled: Boolean,
        appliedBoostDb: Float,
    ) {
        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        val updatedStr = snap.lastUpdatedEpochMs?.let { timeFmt.format(Date(it)) }
            ?: context.getString(R.string.widget_no_observation)
        val hasVerifiedSource = snap.batteryTelemetrySource != TelemetrySource.UNKNOWN
        val lrText = "L: ${if (hasVerifiedSource) snap.leftPercent?.let { "$it%" } ?: "--" else "--"}  R: ${if (hasVerifiedSource) snap.rightPercent?.let { "$it%" } ?: "--" else "--"}"
        val caseText = if (hasVerifiedSource && snap.casePercent != null) {
            context.getString(R.string.widget_case_pct, snap.casePercent)
        } else {
            context.getString(R.string.widget_case_unavailable)
        }
        val freshnessStr = when (snap.freshness) {
            BatteryFreshnessStatus.FRESH -> context.getString(R.string.freshness_fresh)
            BatteryFreshnessStatus.STALE -> context.getString(R.string.freshness_stale)
            BatteryFreshnessStatus.UNAVAILABLE -> context.getString(R.string.unavailable_label)
        }
        val statusLine = snap.lastRefreshStatus ?: "$freshnessStr • ${snap.batteryTelemetrySource.shortCode} • $updatedStr"
        val boostBadge = if (boostEnabled) {
            context.getString(R.string.widget_boost_on, appliedBoostDb)
        } else {
            context.getString(R.string.widget_boost_off)
        }

        val surfaceBg = ColorProvider(day = LightColors.Surface, night = DarkColors.Surface)
        val primaryFg = ColorProvider(day = LightColors.Primary, night = DarkColors.Primary)
        val secondaryFg = ColorProvider(day = LightColors.Secondary, night = DarkColors.Secondary)
        val bodyFg = ColorProvider(day = LightColors.OnSurface, night = DarkColors.OnSurface)
        val mutedFg = ColorProvider(day = LightColors.OnSurfaceVariant, night = DarkColors.OnSurfaceVariant)

        val size = LocalSize.current
        val isCompact = size.width < 180.dp || size.height < 100.dp
        val isExpanded = size.width >= 260.dp && size.height >= 160.dp

        Column(
            modifier = GlanceModifier
                .fillMaxSize()
                .cornerRadius(HorusDesignTokens.RadiusCard)
                .background(surfaceBg)
                .padding(if (isCompact) HorusDesignTokens.SpaceSm else HorusDesignTokens.SpaceLg)
                .clickable(actionStartActivity<MainActivity>()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(modifier = GlanceModifier.fillMaxWidth()) {
                Text(
                    text = snap.deviceName,
                    style = TextStyle(color = primaryFg, fontWeight = FontWeight.Bold, fontSize = if (isCompact) 12.sp else 14.sp),
                )
            }
            Spacer(modifier = GlanceModifier.height(if (isCompact) 2.dp else 4.dp))
            Text(
                text = boostBadge,
                style = TextStyle(color = secondaryFg, fontWeight = FontWeight.Medium, fontSize = if (isCompact) 11.sp else 13.sp),
            )
            if (!isCompact) {
                Spacer(modifier = GlanceModifier.height(4.dp))
                Text(
                    text = "$lrText  |  $caseText",
                    style = TextStyle(color = bodyFg, fontWeight = FontWeight.Medium, fontSize = 14.sp),
                )
            }
            if (isExpanded) {
                Spacer(modifier = GlanceModifier.height(4.dp))
                Text(
                    text = statusLine,
                    style = TextStyle(color = mutedFg, fontSize = 11.sp),
                )
            }
            if (!isCompact) {
                Spacer(modifier = GlanceModifier.height(6.dp))
                Row(modifier = GlanceModifier.fillMaxWidth()) {
                    Text(
                        text = context.getString(R.string.widget_refresh),
                        modifier = GlanceModifier.clickable(actionRunCallback<RefreshWidgetAction>()),
                        style = TextStyle(color = primaryFg, fontWeight = FontWeight.Bold, fontSize = 12.sp),
                    )
                }
            }
        }
    }
}

class HorusBudsWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = HorusBudsWidget()
}
