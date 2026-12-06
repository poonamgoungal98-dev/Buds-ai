package com.example.budsai.services

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.example.R

/**
 * 1-Tap Headless Home Screen Widget.
 * Fires [HeadlessTriggerReceiver.ACTION_ON_DEMAND_TRIGGER] directly in the background
 * WITHOUT EVER opening `MainActivity`.
 */
class BudsAiWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (widgetId in appWidgetIds) {
            val pendingIntent = buildHeadlessTriggerPendingIntent(context, widgetId)
            val views = RemoteViews(context.packageName, R.layout.widget_buds_ai).apply {
                setOnClickPendingIntent(R.id.widget_root, pendingIntent)
                setOnClickPendingIntent(R.id.widget_action_btn, pendingIntent)
            }
            appWidgetManager.updateAppWidget(widgetId, views)
        }
    }

    companion object {
        const val EXTRA_AUTO_LISTEN = "buds_ai_auto_listen"

        fun buildHeadlessTriggerPendingIntent(context: Context, widgetId: Int): PendingIntent {
            val headlessBroadcast = Intent(context, HeadlessTriggerReceiver::class.java).apply {
                action = HeadlessTriggerReceiver.ACTION_ON_DEMAND_TRIGGER
                putExtra(HeadlessTriggerReceiver.EXTRA_TRIGGER_SOURCE, "Home Screen Widget")
            }
            return PendingIntent.getBroadcast(
                context,
                widgetId,
                headlessBroadcast,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
