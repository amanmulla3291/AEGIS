package com.aegis.bastion.alerts

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.aegis.bastion.AegisApp
import com.aegis.bastion.data.ApiResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Every 15 minutes (Android's minimum for periodic work): ask the gateway for
 * /alerts and /dashboard, notify about new alert ids, refresh the widget.
 * Runs with the app closed; reads the saved URL and token itself.
 */
class AlertWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as AegisApp
        val settings = app.tokenStore.current()
        if (!settings.isConfigured) return Result.success()
        app.repository.configure(settings)

        val now = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        val alerts = app.repository.alerts()
        val dash = app.repository.dashboard()

        if (alerts !is ApiResult.Success) {
            val old = StatusWidgetProvider.load(applicationContext)
            StatusWidgetProvider.save(
                applicationContext,
                (old ?: WidgetSummary(0, 0, 0, 0, 0, 0, 0, null, now)).copy(
                    updatedHhMm = now, error = alerts.errorText ?: "Gateway unreachable",
                ),
            )
            return Result.success()     // next period retries; no backoff storm
        }

        val list = alerts.value.alerts
        AlertNotifier(applicationContext).notifyNew(list)

        val nodes = (dash as? ApiResult.Success)?.value?.nodes.orEmpty()
        val jobs = (dash as? ApiResult.Success)?.value?.jobs.orEmpty()
        val down = setOf("DOWN", "UNKNOWN")
        StatusWidgetProvider.save(
            applicationContext,
            WidgetSummary(
                critical = alerts.value.counts.critical,
                warning = alerts.value.counts.warning,
                info = alerts.value.counts.info,
                nodesUp = nodes.count { n -> down.none { n.state.uppercase().startsWith(it) } },
                nodesTotal = nodes.size,
                jobsRunning = jobs.count { it.state.uppercase() == "RUNNING" },
                jobsPending = jobs.count { it.state.uppercase() == "PENDING" },
                topAlert = list.firstOrNull { it.severity != "info" }?.title,
                updatedHhMm = now,
            ),
        )
        return Result.success()
    }
}

object AlertScheduler {
    private const val PERIODIC = "aegis-alerts"
    private const val NOW = "aegis-alerts-now"

    private val online = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /** Idempotent: keeps an existing schedule. Called from AegisApp.onCreate. */
    fun schedule(context: Context) {
        val request = PeriodicWorkRequestBuilder<AlertWorker>(15, TimeUnit.MINUTES)
            .setConstraints(online)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    /** One extra check now (app opened, widget placed, settings saved). */
    fun runNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<AlertWorker>().setConstraints(online).build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.REPLACE, request)
    }
}
