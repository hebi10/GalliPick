package com.hebi.gallipick

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.text.format.DateFormat
import android.widget.RemoteViews
import com.hebi.gallipick.ui.bytesLabel
import kotlin.math.roundToInt

internal fun widgetFreePercent(available: Long, total: Long): String? {
    if (total <= 0 || available !in 0L..total) return null
    if (available == 0L) return "0%"
    if (available == total) return "100%"
    val percent = (100.0 * available / total).toInt().coerceAtMost(99)
    return if (percent == 0) "1% 미만" else "$percent%"
}

internal fun compactWidgetNeedsShortLabels(widthDp: Int, fontScale: Float): Boolean =
    widthDp < 120 || fontScale >= 1.3f

/** The launcher sees aggregate storage statistics only. No gallery query or media permission is needed. */
open class StorageWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        refresh(context)
    }

    companion object {
        private fun measureStorage(): StatFs? = try {
            StatFs(Environment.getDataDirectory().path)
        } catch (_: RuntimeException) {
            null
        }

        /** A null measurement explicitly clears stale readings on every installed widget. */
        fun refresh(context: Context, stat: StatFs? = measureStorage()) {
            val app = context.applicationContext
            val manager = AppWidgetManager.getInstance(app) ?: return
            val available = stat?.availableBytes ?: -1L
            val total = stat?.totalBytes ?: 0L
            val measuredAt = System.currentTimeMillis()
            val standardIds = manager.getAppWidgetIds(ComponentName(app, StorageWidgetProvider::class.java))
            if (standardIds.isNotEmpty()) {
                manager.updateAppWidget(standardIds, storageWidgetViews(app, available, total, measuredAt))
            }
            val compactIds = manager.getAppWidgetIds(ComponentName(app, CompactStorageWidgetProvider::class.java))
            for (id in compactIds) {
                val widthDp = manager.getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
                manager.updateAppWidget(id, storageWidgetViews(app, available, total, measuredAt, widthDp))
            }
        }
    }
}

class CompactStorageWidgetProvider : StorageWidgetProvider() {
    override fun onAppWidgetOptionsChanged(
        context: Context, appWidgetManager: AppWidgetManager, appWidgetId: Int, newOptions: Bundle,
    ) {
        StorageWidgetProvider.refresh(context)
    }
}

internal fun storageWidgetViews(
    context: Context, available: Long, total: Long, measuredAt: Long, compactWidthDp: Int? = null,
): RemoteViews {
    val compact = compactWidthDp != null
    val narrow = compactWidthDp != null &&
        compactWidgetNeedsShortLabels(compactWidthDp, context.resources.configuration.fontScale)
    val percent = widgetFreePercent(available, total)
    val amount = if (percent != null) bytesLabel(available) else null
    val time = if (percent != null) DateFormat.format("M/d HH:mm", measuredAt) else null
    val value = when {
        percent == null -> context.getString(R.string.storage_widget_unavailable)
        compact -> context.getString(R.string.storage_widget_compact_remaining, amount)
        else -> context.getString(R.string.storage_widget_remaining, amount, percent)
    }
    val detail = when {
        time != null -> context.getString(R.string.storage_widget_measured, time)
        compact -> context.getString(R.string.storage_widget_compact_retry)
        else -> context.getString(R.string.storage_widget_retry)
    }
    val launch = Intent.makeMainActivity(ComponentName(context, MainActivity::class.java))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
    val layout = if (compact) R.layout.storage_widget_compact else R.layout.storage_widget
    return RemoteViews(context.packageName, layout).apply {
        val abbreviate = narrow && percent != null
        setTextViewText(R.id.storage_widget_value, if (abbreviate) amount else value)
        setTextViewText(R.id.storage_widget_detail, if (abbreviate) time else detail)
        if (compact) {
            // Launchers can reapply the same view tree after a resize.
            val density = context.resources.displayMetrics.density
            val horizontal = ((if (narrow) 3 else 6) * density).roundToInt()
            val vertical = if (narrow) 0 else (2 * density).roundToInt()
            setViewPadding(R.id.storage_widget_root, horizontal, vertical, horizontal, vertical)
        }
        setContentDescription(R.id.storage_widget_root,
            context.getString(R.string.storage_widget_open, value, detail))
        setOnClickPendingIntent(R.id.storage_widget_root,
            PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_IMMUTABLE))
    }
}
