package com.anowar.syncmusic.service

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.anowar.syncmusic.MainActivity

/** Home-screen widget: song, party status, play/pause (host), tap opens app. */
class SyncWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        ids.forEach { updateOne(ctx, mgr, it) }
    }
    companion object {
        fun refresh(ctx: Context) {
            try {
                val mgr = AppWidgetManager.getInstance(ctx)
                val ids = mgr.getAppWidgetIds(ComponentName(ctx, SyncWidgetProvider::class.java))
                ids.forEach { updateOne(ctx, mgr, it) }
            } catch (e: Exception) {}
        }
        private fun updateOne(ctx: Context, mgr: AppWidgetManager, id: Int) {
            // Manual build has no generated R class; resolve ids by name.
            fun id(name: String, type: String) =
                ctx.resources.getIdentifier(name, type, ctx.packageName)
            val views = RemoteViews(ctx.packageName, id("widget_syncmusic", "layout"))
            views.setTextViewText(id("widget_song", "id"), PartyState.song(ctx))
            views.setTextViewText(id("widget_status", "id"), PartyState.status(ctx))
            views.setTextViewText(id("widget_play", "id"),
                if (PartyState.playing(ctx)) "⏸ Pause" else "▶ Play")
            val open = PendingIntent.getActivity(ctx, 10,
                Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(id("widget_root", "id"), open)
            val control = PendingIntent.getBroadcast(ctx, 11,
                Intent(PartyState.ACTION_CONTROL).setPackage(ctx.packageName)
                    .putExtra(PartyState.EXTRA_ACTION, PartyState.ACT_PLAY_PAUSE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            views.setOnClickPendingIntent(id("widget_play", "id"), control)
            mgr.updateAppWidget(id, views)
        }
    }
}
