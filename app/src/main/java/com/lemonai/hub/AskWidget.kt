package com.lemonai.hub

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/** The bar on the home screen of the phone. A tap opens a new chat, and the microphone starts listening at once. */
class AskWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = RemoteViews(context.packageName, R.layout.widget).apply {
            setOnClickPendingIntent(R.id.widgetBar, open(context, WRITE, 1))
            setOnClickPendingIntent(R.id.widgetTalk, open(context, TALK, 2))
        }
        manager.updateAppWidget(ids, views)
    }

    private fun open(context: Context, what: String, code: Int) = PendingIntent.getActivity(
        context, code, ShareActivity.open(Intent(context, MainActivity::class.java)).putExtra(ASK, what),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    companion object {
        const val ASK = "ask"
        const val WRITE = "write"
        const val TALK = "talk"
    }
}
