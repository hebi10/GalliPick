package com.hebi.gallipick.ui

import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.domain.*
import org.junit.Assert.assertEquals
import org.junit.Test

class StorageOverviewTest {
    private val movie = MediaItem("one", 1, "external_primary", "ScreenRecording.mp4",
        MediaKind.VIDEO, "video/mp4", "Movies/", 700L * 1024 * 1024, 100, 200, 4000, 1, 1, 1)

    @Test fun overlappingCategoriesDoNotDoubleCountOrReofferKeepers() {
        val copy = movie.copy(uri = "two", id = 2)
        val fav = movie.copy(uri = "three", id = 3, isFavorite = true, volume = "SD")
        val state = AppUiState(items = listOf(movie, copy, fav),
            scan = ScanState(ScanPhase.COMPLETE), duplicates = listOf(DuplicateGroup("hash", listOf(movie, copy))),
            duplicateKeepers = mapOf("hash" to movie.uri))
        val summary = storageOverview(state)
        assertEquals(listOf(copy), summary.review)
        assertEquals(2, summary.usage.size)
        assertEquals(3 * movie.sizeBytes, summary.usage.sumOf { it.bytes })
    }
}
