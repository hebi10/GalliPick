package com.hebi.gallipick

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.text.format.DateFormat
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.core.view.drawToBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Calendar
import java.util.GregorianCalendar
import kotlin.math.roundToInt

@RunWith(AndroidJUnit4::class)
class StorageWidgetDeviceTest {
    @Test fun launcherOffersCompactTwoLineWidgetAlongsideOriginal() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val providers = requireNotNull(AppWidgetManager.getInstance(context)).installedProviders
            .filter { it.provider.packageName == context.packageName }
        val original = providers.single { it.provider == ComponentName(context, StorageWidgetProvider::class.java) }
        val compact = providers.singleOrNull { it.loadLabel(context.packageManager).orEmpty().contains("소형") }
        assertTrue("The launcher must offer a separate small storage widget", compact != null)
        requireNotNull(compact)
        assertTrue(compact.minWidth < original.minWidth)
        assertTrue(compact.minHeight < original.minHeight)
        assertEquals(3_600_000, compact.updatePeriodMillis)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            assertEquals(3, original.targetCellWidth)
            assertEquals(2, original.targetCellHeight)
            assertEquals(2, compact.targetCellWidth)
            assertEquals(1, compact.targetCellHeight)
        }
        instrumentation.runOnMainSync {
            val root = RemoteViews(context.packageName, compact.initialLayout)
                .apply(context, FrameLayout(context)) as ViewGroup
            assertEquals(2, root.childCount)
            assertEquals(context.getString(R.string.storage_widget_loading),
                root.requireViewById<TextView>(R.id.storage_widget_value).text.toString())
            assertTrue(root.requireViewById<TextView>(R.id.storage_widget_detail).text.isEmpty())
        }
    }

    @Test fun failedMeasurementClearsPreviousAmountTimeAndAccessibilityText() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        instrumentation.runOnMainSync {
            val now = System.currentTimeMillis()
            val measured = storageWidgetViews(context, 1L shl 30, 4L shl 30, now)
            val root = measured.apply(context, FrameLayout(context))
            val value = root.requireViewById<TextView>(R.id.storage_widget_value)
            val detail = root.requireViewById<TextView>(R.id.storage_widget_detail)
            assertEquals(context.getString(R.string.storage_widget_remaining, "1.0 GB", "25%"), value.text.toString())
            assertEquals(context.getString(R.string.storage_widget_measured, DateFormat.format("M/d HH:mm", now)),
                detail.text.toString())
            assertTrue(root.hasOnClickListeners())
            assertTrue(requireNotNull(root.contentDescription).contains("25%"))

            storageWidgetViews(context, -1L, 0L, 0L).reapply(context, root)
            assertEquals(context.getString(R.string.storage_widget_unavailable), value.text.toString())
            assertEquals(context.getString(R.string.storage_widget_retry), detail.text.toString())
            assertFalse(requireNotNull(root.contentDescription).contains("25%"))
        }
    }

    @Test fun compactWidgetClearsBothLinesAndSpokenValuesOnFailureAndAcceptsZeroBytes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext.createConfigurationContext(Configuration().apply { fontScale = 1f })
        instrumentation.runOnMainSync {
            val measuredAt = GregorianCalendar(2026, Calendar.DECEMBER, 18, 18, 42).timeInMillis
            val time = DateFormat.format("M/d HH:mm", measuredAt).toString()
            val measured = storageWidgetViews(context, 1L shl 30, 4L shl 30, measuredAt, compactWidthDp = 160)
            val root = measured.apply(context, FrameLayout(context)) as ViewGroup
            val value = root.requireViewById<TextView>(R.id.storage_widget_value)
            val detail = root.requireViewById<TextView>(R.id.storage_widget_detail)
            assertEquals(2, root.childCount)
            assertEquals("1.0 GB 남음", value.text.toString())
            assertEquals("$time 측정", detail.text.toString())
            assertTrue(root.hasOnClickListeners())
            assertEquals("내부 저장공간 1.0 GB 남음, $time 측정. 갤러리픽 열기", root.contentDescription.toString())
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, value.importantForAccessibility)
            assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, detail.importantForAccessibility)

            val density = context.resources.displayMetrics.density
            val width = (160 * density).roundToInt()
            val height = (64 * density).roundToInt()
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, width, height)
            for (line in listOf(value, detail)) {
                assertEquals(1, line.lineCount)
                assertTrue(line.layout.getLineWidth(0) <= line.width)
                assertTrue(line.layout.height <= line.height)
            }
            val output = File(context.filesDir, "test-screenshots").apply { mkdirs() }
            val bitmap = root.drawToBitmap()
            try {
                File(output, "GP014-widget-compact.png").outputStream().use {
                    assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            } finally {
                bitmap.recycle()
            }

            val normalInset = root.paddingLeft
            storageWidgetViews(context, -1L, 0L, 0L, compactWidthDp = 110).reapply(context, root)
            assertTrue(root.paddingLeft < normalInset)
            assertEquals("공간 확인 불가", value.text.toString())
            assertEquals("앱에서 다시 확인", detail.text.toString())
            val failure = root.contentDescription.toString()
            assertFalse(failure.contains("1.0 GB"))
            assertFalse(failure.contains(time))
            assertTrue(failure.contains("확인 불가"))
            assertTrue(failure.contains("갤러리픽 열기"))

            storageWidgetViews(context, 0L, 4L shl 30, measuredAt, compactWidthDp = 160).reapply(context, root)
            assertEquals(normalInset, root.paddingLeft)
            assertEquals("0 B 남음", value.text.toString())
            assertEquals("$time 측정", detail.text.toString())
        }
    }

    @Test fun compactWidgetFitsSmallCellsWithLargeTextWithoutAbbreviatingSpeech() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext.createConfigurationContext(Configuration().apply { fontScale = 1.6f })
        instrumentation.runOnMainSync {
            val measuredAt = GregorianCalendar(2026, Calendar.DECEMBER, 18, 18, 42).timeInMillis
            val time = DateFormat.format("M/d HH:mm", measuredAt).toString()
            val measured = storageWidgetViews(context, 1_023L shl 30, 1L shl 40, measuredAt, compactWidthDp = 110)
            val root = measured.apply(context, FrameLayout(context))
            val value = root.requireViewById<TextView>(R.id.storage_widget_value)
            val detail = root.requireViewById<TextView>(R.id.storage_widget_detail)
            assertEquals("1023.0 GB", value.text.toString())
            assertEquals(time, detail.text.toString())
            assertEquals("내부 저장공간 1023.0 GB 남음, $time 측정. 갤러리픽 열기", root.contentDescription.toString())

            val density = context.resources.displayMetrics.density
            val width = (110 * density).roundToInt()
            val height = (40 * density).roundToInt()
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, width, height)
            for (line in listOf(value, detail)) {
                assertEquals(1, line.lineCount)
                assertEquals(line.text.length, line.layout.getLineEnd(0))
                assertTrue(line.layout.getLineWidth(0) <= line.width)
                assertTrue(line.layout.height <= line.height)
            }
        }
    }
}
