package com.horus.audiocompanion

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.horus.audiocompanion.widget.WidgetRefreshWorker
import dagger.hilt.android.HiltAndroidApp
import io.sentry.SentryOptions
import io.sentry.android.core.SentryAndroid
import java.util.concurrent.TimeUnit
import javax.inject.Inject

@HiltAndroidApp
class HorusApplication : Application(), Configuration.Provider {
    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        initPrivacySafeTelemetryIfOptedIn()
        val request = PeriodicWorkRequestBuilder<WidgetRefreshWorker>(15, TimeUnit.MINUTES).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "horus_widget_periodic_refresh",
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    /**
     * R12-SEC01: Privacy-first, crash-safe Sentry initialization.
     * - Never forces data collection without user consent.
     * - Only initializes when user explicitly opted in (`opt_in_crash_reporting == true`, default `false`).
     * - Disables screenshots, view hierarchy capture, default PII, session replay, and tombstones.
     * - Scrubs credentials, tokens, MAC addresses, sensitive headers, and private paths in `beforeSend`.
     * - Wrapped in `runCatching` so telemetry SDK issues can never crash startup on HyperOS/OEM devices.
     */
    private fun initPrivacySafeTelemetryIfOptedIn() {
        if (!HorusSentryPrivacyPolicy.isCrashReportingOptedIn(this)) return
        runCatching {
            SentryAndroid.init(this) { options ->
                options.dsn = "https://cc8cf39548de74b11341924e292e4d91@o4512618183786496.ingest.de.sentry.io/4512618283073616"
                options.environment = if (BuildConfig.DEBUG) "development" else "production"
                options.isSendDefaultPii = false
                options.isAttachScreenshot = false
                options.isAttachViewHierarchy = false
                options.isEnableUserInteractionTracing = false
                options.tracesSampleRate = if (BuildConfig.DEBUG) 0.1 else 0.05
                options.profileSessionSampleRate = 0.0
                options.sessionReplay.sessionSampleRate = 0.0
                options.sessionReplay.onErrorSampleRate = 0.0
                options.logs.isEnabled = false
                options.isTombstoneEnabled = false
                options.beforeSend = SentryOptions.BeforeSendCallback { event, _ ->
                    event.message?.let { msg ->
                        msg.formatted = HorusSentryPrivacyPolicy.scrubString(msg.formatted)
                        msg.message = HorusSentryPrivacyPolicy.scrubString(msg.message)
                    }
                    event.request?.let { req ->
                        req.url = HorusSentryPrivacyPolicy.scrubString(req.url)
                        req.queryString = HorusSentryPrivacyPolicy.scrubString(req.queryString)
                        req.headers = HorusSentryPrivacyPolicy.scrubHeaders(req.headers)
                        req.cookies = null
                    }
                    event.breadcrumbs?.forEach { crumb ->
                        crumb.message = HorusSentryPrivacyPolicy.scrubString(crumb.message)
                    }
                    event
                }
            }
        }
    }
}
