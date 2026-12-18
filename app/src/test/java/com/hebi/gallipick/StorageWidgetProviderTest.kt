package com.hebi.gallipick

import org.junit.Assert.*
import org.junit.Test

class StorageWidgetProviderTest {
    @Test fun compactLabelsShortenForNarrowCellsOrLargeTextIndependently() {
        assertFalse(compactWidgetNeedsShortLabels(widthDp = 160, fontScale = 1f))
        assertTrue(compactWidgetNeedsShortLabels(widthDp = 110, fontScale = 1f))
        assertTrue(compactWidgetNeedsShortLabels(widthDp = 160, fontScale = 1.6f))
    }

    @Test fun invalidStatsAreUnavailableRatherThanAnEmptyDevice() {
        assertNull(widgetFreePercent(-1, 100))
        assertNull(widgetFreePercent(1, 0))
        assertNull(widgetFreePercent(1, -2))
        assertNull(widgetFreePercent(101, 100))
    }

    @Test fun showsRemainingSpaceAndDoesNotRoundPartialSpaceToEmptyOrFull() {
        assertEquals("25%", widgetFreePercent(1, 4))
        assertEquals("0%", widgetFreePercent(0, 100))
        assertEquals("100%", widgetFreePercent(100, 100))
        assertEquals("1% 미만", widgetFreePercent(1, 1_000))
        assertEquals("99%", widgetFreePercent(Long.MAX_VALUE - 1, Long.MAX_VALUE))
    }
}
