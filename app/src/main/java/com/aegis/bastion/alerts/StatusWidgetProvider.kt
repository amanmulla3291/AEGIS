package com.aegis.bastion.alerts

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.aegis.bastion.MainActivity
import com.aegis.bastion.R

/** What the widget shows; written by the alert worker, read when the widget draws. */
data class WidgetSummary(
    val critical: Int,
    val warning: Int,
    val info: Int,
    val nodesUp: Int,
    val nodesTotal: Int,
    val jobsRunning: Int,
    val jobsPending: Int,
    val topAlert: String?,
    val updatedHhMm: String,
    val error: String? = null,
)

class StatusWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { manager.updateAppWidget(it, views(context, load(context))) }
    }

    override fun onEnabled(context: Context) {
        AlertScheduler.runNow(context)       // fill a freshly placed widget straight away
    }

    companion object {
        private const val PREFS = "aegis_widget"

        fun save(context: Context, s: WidgetSummary) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("critical", s.critical).putInt("warning", s.warning).putInt("info", s.info)
                .putInt("up", s.nodesUp).putInt("total", s.nodesTotal)
                .putInt("running", s.jobsRunning).putInt("pending", s.jobsPending)
                .putString("top", s.topAlert).putString("updated", s.updatedHhMm)
                .putString("error", s.error)
                .apply()
            refreshAll(context, s)
        }

        fun load(context: Context): WidgetSummary? {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!p.contains("updated")) return null
            return WidgetSummary(
                critical = p.getInt("critical", 0), warning = p.getInt("warning", 0), info = p.getInt("info", 0),
                nodesUp = p.getInt("up", 0), nodesTotal = p.getInt("total", 0),
                jobsRunning = p.getInt("running", 0), jobsPending = p.getInt("pending", 0),
                topAlert = p.getString("top", null), updatedHhMm = p.getString("updated", "—") ?: "—",
                error = p.getString("error", null),
            )
        }

        private fun refreshAll(context: Context, s: WidgetSummary) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(ComponentName(context, StatusWidgetProvider::class.java))
            ids.forEach { manager.updateAppWidget(it, views(context, s)) }
        }

        private fun views(context: Context, s: WidgetSummary?): RemoteViews {
            val v = RemoteViews(context.packageName, R.layout.widget_status)
            val open = PendingIntent.getActivity(
                context, 2,
                Intent(context, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_OPEN_STATUS, s != null && (s.critical + s.warning) > 0)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            v.setOnClickPendingIntent(R.id.widget_root, open)
            if (s == null) return v

            val (headline, color) = when {
                s.error != null -> "Gateway unreachable" to RED
                s.critical > 0 -> "${s.critical} critical · ${s.warning} warning" to RED
                s.warning > 0 -> "${s.warning} warning" to AMBER
                else -> "All clear" to GREEN
            }
            v.setTextViewText(R.id.widget_alerts, headline)
            v.setTextColor(R.id.widget_alerts, color)
            v.setTextViewText(
                R.id.widget_cluster,
                "nodes ${s.nodesUp}/${s.nodesTotal} up  ·  jobs ${s.jobsRunning} running, ${s.jobsPending} pending",
            )
            v.setTextViewText(R.id.widget_top, s.error ?: s.topAlert.orEmpty())
            v.setTextViewText(R.id.widget_updated, s.updatedHhMm)
            return v
        }

        private const val RED = 0xFFEF4444.toInt()
        private const val AMBER = 0xFFF59E0B.toInt()
        private const val GREEN = 0xFF22C55E.toInt()
    }
}
