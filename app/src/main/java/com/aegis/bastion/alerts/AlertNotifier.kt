package com.aegis.bastion.alerts

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.aegis.bastion.MainActivity
import com.aegis.bastion.R
import com.aegis.bastion.model.AlertLevel
import com.aegis.bastion.model.ClusterAlert

/**
 * Posts one notification per NEW alert id. Ids are remembered while the alert
 * stays active; once it clears it is forgotten, so a recurrence notifies again.
 */
class AlertNotifier(private val context: Context) {

    private val prefs = context.getSharedPreferences("aegis_alerts", Context.MODE_PRIVATE)

    fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_CRITICAL, "Critical alerts", NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Node or switch port down, critical Netdata alarms" }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_WARNING, "Warnings", NotificationManager.IMPORTANCE_DEFAULT)
                .apply { description = "Drained nodes, high temperature, failing health checks" }
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_INFO, "Failed jobs", NotificationManager.IMPORTANCE_LOW)
                .apply { description = "Jobs that failed, timed out or ran out of memory" }
        )
    }

    /** Returns how many notifications were posted. */
    fun notifyNew(alerts: List<ClusterAlert>): Int {
        val seen = prefs.getStringSet(KEY_SEEN, emptySet()).orEmpty()
        val firstRun = !prefs.contains(KEY_SEEN)
        val current = alerts.map { it.id }.toSet()
        // First run after install/link: remember what is already wrong, don't flood the shade.
        val fresh = if (firstRun) emptyList() else alerts.filter { it.id !in seen }
        prefs.edit().putStringSet(KEY_SEEN, current).apply()

        if (fresh.isEmpty() || !canPost()) return 0
        ensureChannels()
        val nm = NotificationManagerCompat.from(context)
        fresh.forEach { a ->
            val builder = NotificationCompat.Builder(context, channelFor(a.level))
                .setSmallIcon(R.drawable.ic_stat_aegis)
                .setContentTitle(a.title)
                .setContentText(a.detail?.takeIf { it.isNotBlank() } ?: a.kind)
                .setStyle(NotificationCompat.BigTextStyle().bigText(
                    listOfNotNull(a.detail?.takeIf { it.isNotBlank() }, "since ${a.since ?: "now"}").joinToString("\n")
                ))
                .setPriority(
                    when (a.level) {
                        AlertLevel.CRITICAL -> NotificationCompat.PRIORITY_HIGH
                        AlertLevel.WARNING -> NotificationCompat.PRIORITY_DEFAULT
                        AlertLevel.INFO -> NotificationCompat.PRIORITY_LOW
                    }
                )
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setGroup(GROUP)
                .setAutoCancel(true)
                .setContentIntent(openStatus())
            try {
                nm.notify(a.id.hashCode(), builder.build())
            } catch (e: SecurityException) {
                return@forEach      // permission revoked between the check and the post
            }
        }
        return fresh.size
    }

    private fun canPost(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun openStatus(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(MainActivity.EXTRA_OPEN_STATUS, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context, 1, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun channelFor(level: AlertLevel) = when (level) {
        AlertLevel.CRITICAL -> CH_CRITICAL
        AlertLevel.WARNING -> CH_WARNING
        AlertLevel.INFO -> CH_INFO
    }

    companion object {
        private const val KEY_SEEN = "seen_ids"
        private const val GROUP = "aegis_alerts"
        const val CH_CRITICAL = "aegis_critical"
        const val CH_WARNING = "aegis_warning"
        const val CH_INFO = "aegis_jobs"
    }
}
