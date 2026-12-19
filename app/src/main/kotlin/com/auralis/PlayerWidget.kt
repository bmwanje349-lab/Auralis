package com.auralis

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.widget.RemoteViews

/** The home-screen player. */
class PlayerWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        ids.forEach { manager.updateAppWidget(it, views(context, saved.getString("title", null),
            saved.getString("artist", null), null, false)) }
    }

    internal companion object {
        private const val PREFS = "auralis.widget"

        fun update(context: Context, title: String?, artist: String?, art: Bitmap?, playing: Boolean) {
            runCatching {
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString("title", title).putString("artist", artist).apply()
                val manager = AppWidgetManager.getInstance(context) ?: return
                val ids = manager.getAppWidgetIds(ComponentName(context, PlayerWidget::class.java))
                if (ids.isEmpty()) return
                val view = views(context, title, artist, art, playing)
                ids.forEach { manager.updateAppWidget(it, view) }
            }
        }

        private fun views(context: Context, title: String?, artist: String?, art: Bitmap?, playing: Boolean): RemoteViews {
            val v = RemoteViews(context.packageName, R.layout.widget)
            v.setTextViewText(R.id.widget_title, title ?: "MBS Player")
            v.setTextViewText(R.id.widget_artist, artist ?: "Tap play to listen")
            if (art != null) {
                val side = 180
                v.setImageViewBitmap(R.id.widget_art, if (art.width > side || art.height > side)
                    Bitmap.createScaledBitmap(art, side, side * art.height / art.width, true) else art)
            } else v.setImageViewResource(R.id.widget_art, R.mipmap.ic_launcher)
            v.setImageViewResource(R.id.widget_play, if (playing) R.drawable.ic_pause else R.drawable.ic_play)
            fun send(action: String, code: Int) = PendingIntent.getForegroundService(context, code,
                Intent(context, PlaybackService::class.java).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            v.setOnClickPendingIntent(R.id.widget_previous, send(PlaybackService.ACTION_PREVIOUS, 21))
            v.setOnClickPendingIntent(R.id.widget_play, send(PlaybackService.ACTION_TOGGLE, 22))
            v.setOnClickPendingIntent(R.id.widget_next, send(PlaybackService.ACTION_NEXT, 23))
            v.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 24,
                Intent(context, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            return v
        }
    }
}
