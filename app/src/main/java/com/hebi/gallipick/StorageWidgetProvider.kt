package com.hebi.gallipick

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.StatFs
import android.text.format.DateFormat
import android.widget.RemoteViews
import com.hebi.gallipick.ui.bytesLabel

internal fun widgetFreePercent(available: Long, total: Long): String? {
    if (total <= 0 || available !in 0L..total) return null
    if (available == 0L) return "0%"
    if (available == total) return "100%"
    val percent = (100.0 * available / total).toInt().coerceAtMost(99)
    return if (percent == 0) "1% 미만" else "$percent%"
}

/** The launcher sees aggregate storage statistics only. No gallery query or media permission is needed. */
class StorageWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        update(context, appWidgetManager, appWidgetIds)
    }

    companion object {
        fun refresh(context: Context) {
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app) ?: return
            val ids = manager.getAppWidgetIds(ComponentName(app, StorageWidgetProvider::class.java))
            update(app, manager, ids)
        }

        private fun update(context: Context, manager: AppWidgetManager, ids: IntArray) {
            if (ids.isEmpty()) return
            val stats = try {
                val stat = StatFs(Environment.getDataDirectory().path)
                stat.availableBytes to stat.totalBytes
            } catch (_: RuntimeException) {
                null
            }
            val views = storageWidgetViews(context, stats?.first ?: -1L, stats?.second ?: 0L, System.currentTimeMillis())
            manager.updateAppWidget(ids, views)
        }
    }
}

internal fun storageWidgetViews(context: Context, available: Long, total: Long, measuredAt: Long): RemoteViews {
    val percent = widgetFreePercent(available, total)
    val value = if (percent == null) context.getString(R.string.storage_widget_unavailable)
        else context.getString(R.string.storage_widget_remaining, bytesLabel(available), percent)
    val detail = if (percent == null) context.getString(R.string.storage_widget_retry)
        else context.getString(R.string.storage_widget_measured, DateFormat.format("M/d HH:mm", measuredAt))
    val launch = Intent.makeMainActivity(ComponentName(context, MainActivity::class.java))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    return RemoteViews(context.packageName, R.layout.storage_widget).apply {
        setTextViewText(R.id.storage_widget_value, value)
        setTextViewText(R.id.storage_widget_detail, detail)
        setContentDescription(R.id.storage_widget_root,
            context.getString(R.string.storage_widget_open, value, detail))
        setOnClickPendingIntent(R.id.storage_widget_root,
            PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE))
    }
}
