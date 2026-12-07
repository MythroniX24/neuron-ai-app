package com.neuron.ai.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.neuron.ai.MainActivity
import com.neuron.ai.NeuronApplication
import com.neuron.ai.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Android Home Screen widget offering 1-tap quick chat, voice input, and live
 * visibility into active scheduled AI workers.
 */
class NeuronQuickWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val container = (context.applicationContext as? NeuronApplication)?.container
                val tasks = runCatching { container?.scheduledTaskManager?.listTasks() }.getOrNull().orEmpty()
                val activeCount = tasks.count { it.enabled }
                val latest = tasks.firstOrNull { it.enabled } ?: tasks.firstOrNull()
                val badge = if (activeCount > 0) "$activeCount active" else "Ready"
                val summary = latest?.let { t ->
                    val status = t.lastRunSummary?.takeIf { it.isNotBlank() } ?: t.prompt
                    "${t.title}: $status"
                } ?: "Tap below to ask, speak, or open schedules"

                for (id in appWidgetIds) {
                    val views = buildViews(context, badge, summary)
                    appWidgetManager.updateAppWidget(id, views)
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val EXTRA_WIDGET_ACTION = "widget_action"
        const val ACTION_VOICE = "voice"
        const val ACTION_ASK = "ask"

        fun refreshAll(context: Context) {
            runCatching {
                val mgr = AppWidgetManager.getInstance(context)
                val ids = mgr.getAppWidgetIds(ComponentName(context, NeuronQuickWidgetProvider::class.java))
                if (ids.isNotEmpty()) {
                    val intent = Intent(context, NeuronQuickWidgetProvider::class.java).apply {
                        action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                    }
                    context.sendBroadcast(intent)
                }
            }
        }

        private fun buildViews(context: Context, badge: String, summary: String): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.neuron_quick_widget)
            views.setTextViewText(R.id.widget_status_badge, badge)
            views.setTextViewText(R.id.widget_schedule_summary, summary)

            views.setOnClickPendingIntent(
                R.id.btn_widget_ask,
                activityPendingIntent(context, 101, action = ACTION_ASK, route = "home")
            )
            views.setOnClickPendingIntent(
                R.id.btn_widget_voice,
                activityPendingIntent(context, 102, action = ACTION_VOICE, route = "home")
            )
            views.setOnClickPendingIntent(
                R.id.btn_widget_schedules,
                activityPendingIntent(context, 103, action = null, route = "schedules")
            )
            return views
        }

        private fun activityPendingIntent(
            context: Context,
            requestCode: Int,
            action: String?,
            route: String
        ): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("navigate_to", route)
                if (!action.isNullOrBlank()) {
                    putExtra(EXTRA_WIDGET_ACTION, action)
                }
            }
            return PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
