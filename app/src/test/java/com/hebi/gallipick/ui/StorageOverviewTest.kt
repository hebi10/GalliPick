package com.hebi.gallipick.ui

import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.domain.*
import org.junit.Assert.assertEquals
import org.junit.Test

class StorageOverviewTest {
    private val movie = MediaItem("one", 1, "external_primary", "ScreenRecording.mp4",
        MediaKind.VIDEO, "video/mp4", "Movies/", 700L * 1024 * 1024, 100, 200, 4000, 1, 1, 1)

    @Test fun scanCountsMatchResultsWithoutReofferingDeferredVideosForAGoal() {
        val copy = movie.copy(id = 2, uri = "copy")
        val group = DuplicateGroup("h", listOf(movie, copy))
        val state = AppUiState(
            items = listOf(movie, copy), duplicates = listOf(group, group), duplicateKeepers = mapOf("h" to movie.uri),
            scan = ScanState(ScanPhase.COMPLETE),
        )
        val summary = storageOverview(state, mapOf(videoReviewKey(copy) to PhotoReviewDecision.DEFER))
        assertEquals(listOf(copy), summary.scanCopies)
        assertEquals(copy.sizeBytes, summary.scanBytes)
        assertEquals(true, summary.hasDuplicateGroups)
        assertEquals(false, summary.hasLargeVideo)
        assertEquals(0L, summary.reviewBytes)
        assertEquals(emptyList<MediaItem>(), summary.duplicateCopies)
        val pending = storageOverview(state.copy(scan = ScanState(ScanPhase.RUNNING)))
        assertEquals(emptyList<MediaItem>(), pending.scanCopies)
        assertEquals(false, pending.hasDuplicateGroups)
        val protected = storageOverview(state.copy(protectedFolders = setOf("Movies/")))
        assertEquals(true, protected.hasDuplicateGroups)
        assertEquals(emptyList<MediaItem>(), protected.scanCopies)
        assertEquals(false, protected.hasLargeVideo)
    }

    @Test fun goalsUseWholeFilesAndDoNotClaimFreeSpace() {
        val more = movie.copy(uri = "other", id = 2)
        val review = listOf(movie, more)
        assertEquals(listOf(movie), goalReview(review, movie.sizeBytes).files)
        assertEquals(2 * movie.sizeBytes - (1L shl 30), goalReview(review, 1L shl 30).difference)
        assertEquals(-15L, goalReview(review, 2 * movie.sizeBytes + 15).difference)
        assertEquals(null, parseGoalBytes("0"))
        assertEquals(null, parseGoalBytes("-1"))
        assertEquals(null, parseGoalBytes("9999999999999999999999"))
        assertEquals(3L shl 30, parseGoalBytes("3"))
    }

    @Test fun goalsHonorSavedDecisionsOnlyForMatchingVideoVersions() {
        val state = AppUiState(items = listOf(movie))
        for (decision in listOf(PhotoReviewDecision.KEEP, PhotoReviewDecision.DEFER)) {
            val notes = mapOf(videoReviewKey(movie) to decision)
            assertEquals(emptyList<MediaItem>(), storageOverview(state, notes).review)
            val changed = movie.copy(volumeVersion = "new")
            assertEquals(listOf(changed), storageOverview(state.copy(items = listOf(changed)), notes).review)
        }
    }

    @Test fun reviewPrioritizesConfirmedCopiesAndNeverIncludesProtectedFolders() {
        val copy = movie.copy(id = 2, uri = "copy", sizeBytes = 4096)
        val original = copy.copy(id = 3, uri = "original")
        val protected = movie.copy(id = 4, uri = "secret", relativePath = "Family/Private/")
        val state = AppUiState(items = listOf(movie, copy, protected, original), protectedFolders = setOf("Family"),
            scan = ScanState(ScanPhase.COMPLETE), duplicates = listOf(DuplicateGroup("hash", listOf(original, copy))),
            duplicateKeepers = mapOf("hash" to original.uri))
        val overview = storageOverview(state)
        assertEquals(listOf(copy, movie), overview.review)
        assertEquals(listOf(movie, copy), overview.eligible)
    }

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
