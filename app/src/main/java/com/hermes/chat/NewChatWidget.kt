package com.hermes.chat

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Widget home screen: un tap, nuova chat (deep link hermeschat://new). */
class NewChatWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(Intent.ACTION_VIEW, Uri.parse("hermeschat://new"), context, MainActivity::class.java),
            flags,
        )
        for (id in ids) {
            val view = android.widget.RemoteViews(context.packageName, R.layout.widget_new_chat)
            view.setOnClickPendingIntent(R.id.widget_root, open)
            manager.updateAppWidget(id, view)
        }
    }
}
