package com.hebi.gallipick.domain

import org.junit.Assert.*
import org.junit.Test

class StorageTrendTest {
    private val gb = 1L shl 30
    private fun snapshot(day: Long, free: Long, total: Long = 128) =
        StorageDay(day, total * gb, free * gb, 5 * gb, gb)

    @Test fun dailyRecordReplacesAndExpires() {
        val old = listOf(snapshot(1, 5), snapshot(2, 6), snapshot(91, 18), snapshot(92, 3))
        val latest = snapshot(91, 17)
        assertEquals(listOf(old[1], latest), storageHistory(old, latest))
        assertEquals(listOf(latest), storageHistory(listOf(snapshot(87, 7, 256)), latest))
    }

    @Test fun forecastNeedsEnoughObservationsAndARealDecline() {
        assertNull(lowStorageDays(listOf(snapshot(1, 20), snapshot(10, 14))))
        assertNull(lowStorageDays(listOf(snapshot(1, 20), snapshot(2, 17), snapshot(3, 14))))
        assertNull(lowStorageDays(listOf(snapshot(1, 16), snapshot(6, 14), snapshot(10, 20))))
        assertEquals(5L, lowStorageDays(listOf(snapshot(1, 20), snapshot(5, 16), snapshot(11, 10))))
        assertEquals(0L, lowStorageDays(listOf(snapshot(1, 4))))
    }

    @Test fun handlesCorruptDataAndWrongScope() {
        val day = snapshot(100, 12)
        assertEquals(day, parseStorageDay(day.encode()))
        assertNull(parseStorageDay("0|-1|0|0|0"))
        assertNull(parseStorageDay("1|2|3|1|1"))
        assertNull(parseStorageDay("invalid"))
        assertNull(lowStorageDays(listOf(snapshot(1, 40), snapshot(5, 30), snapshot(90, 10))))
    }
}
