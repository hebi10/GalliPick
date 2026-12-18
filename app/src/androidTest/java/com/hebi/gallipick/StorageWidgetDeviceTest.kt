package com.hebi.gallipick

import android.text.format.DateFormat
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StorageWidgetDeviceTest {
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
}
