package com.hebi.gallipick.ui

import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.*
import org.junit.Assert.*
import org.junit.Test

class HomeRecommendationTest {
    private val photo = MediaItem("p", 1, "external_primary", "p.jpg", MediaKind.PHOTO, "image/jpeg",
        "DCIM/", 6_000_000, 800, 600, 0, 1000, 0, 1)
    private val movie = photo.copy(uri = "v", id = 2, kind = MediaKind.VIDEO, durationMs = 18_000,
        sizeBytes = 609_900_000, relativePath = "Movies/")
    private val state = AppUiState(access = MediaAccess.PARTIAL, catalogReady = true, items = listOf(photo, movie))
    private fun pick(s: AppUiState) = homeRecommendation(s, HomeOverview(storageOverview(s)))

    @Test fun differentSizesLeadStraightToVideoAndProtectPrivateFiles() {
        assertEquals(HomeTask.VIDEO, pick(state).task)
        assertEquals(listOf(movie), pick(state).preview)
        assertEquals(HomeTask.BROWSE, pick(state.copy(protectedFolders = setOf("Movies/"))).task)
        assertEquals(HomeTask.BROWSE, pick(state.copy(items = listOf(photo))).task)
        assertTrue(pick(state.copy(access = MediaAccess.NONE)).preview.isEmpty())
        assertTrue(pick(state.copy(loading = true)).preview.isEmpty())
        assertTrue(pick(state.copy(catalogError = "error")).preview.isEmpty())
        assertTrue(pick(state.copy(catalogReady = false)).preview.isEmpty())
    }

    @Test fun equalSizeIsOnlyAnInvitationToCheckAndRunningWorkWins() {
        val pair = state.copy(items = listOf(photo, photo.copy(uri = "other", id = 2)))
        assertEquals(HomeTask.CHECK, pick(pair).task)
        assertEquals(HomeTask.SCAN, pick(state.copy(scan = ScanState(ScanPhase.RUNNING))).task)
        assertEquals(HomeTask.SCAN, pick(state.copy(scan = ScanState(ScanPhase.PAUSED))).task)
        assertNotEquals(HomeTask.CHECK, pick(pair.copy(scan = ScanState(ScanPhase.COMPLETE))).task)
    }

    @Test fun recentGroupsAreBoundedAndDeferredWorkWinsOverStoragePressure() {
        val groups = (1..4).map { i -> SimilarPhotoGroup("g$i", (1..2).map { j ->
            SimilarPhoto(photo.copy(uri = "$i-$j", id = i * 10L + j, dateTakenMs = i * 1000L), "00")
        }) }
        val ready = state.copy(items = groups.flatMap { it.items } + movie, similarGroups = groups,
            photoAnalysis = state.photoAnalysis.copy(phase = PhotoAnalysisPhase.COMPLETE),
            totalStorageBytes = 100, freeStorageBytes = 11)
        assertEquals(listOf("g4", "g3", "g2"), pick(ready).ids)
        assertEquals(groups.last().items, pick(ready).preview)
        val full = ready.copy(freeStorageBytes = 10)
        assertEquals(HomeTask.VIDEO, pick(full).task)
        val item = groups.first().items.first()
        val entry = PhotoReviewEntry("g1", item.uri, item.fingerprint, item.volumeVersion, PhotoReviewDecision.DEFER, 10)
        assertEquals(HomeTask.RESUME, pick(full.copy(reviewEntries = listOf(entry))).task)
        assertEquals(HomeTask.VIDEO, pick(full.copy(reviewEntries = listOf(entry.copy(fingerprint = "old")))).task)
        assertTrue(pick(ready.copy(items = listOf(photo))).ids.isEmpty())
    }

    @Test fun shortVideosNeverDisplacePhotoAnalysisOrComparisonsEvenOnLowStorage() {
        val other = photo.copy(uri = "other", id = 3L, sizeBytes = 4_000_000)
        val tiny = movie.copy(sizeBytes = 978_000, durationMs = 4_000)
        val low = state.copy(items = listOf(photo, other, tiny), totalStorageBytes = 100, freeStorageBytes = 3)
        assertEquals(HomeTask.FIND, pick(low).task)
        val ready = low.copy(
            similarGroups = listOf(SimilarPhotoGroup("g", listOf(SimilarPhoto(photo, "a"), SimilarPhoto(other, "b")))),
            photoAnalysis = state.photoAnalysis.copy(phase = PhotoAnalysisPhase.COMPLETE),
        )
        assertEquals(HomeTask.PAIRS, pick(ready).task)
        assertEquals(HomeTask.PAIRS, pick(ready.copy(items = listOf(photo, other, movie.copy(sizeBytes = (500L shl 20) - 1)))).task)
        assertEquals(HomeTask.VIDEO, pick(ready.copy(items = listOf(photo, other, movie.copy(sizeBytes = 500L shl 20)))).task)
    }

    @Test fun homeAndSwipeUseTheSameRemainingDeckAfterSafetyChecks() {
        val photos = (1..24).map { n ->
            photo.copy(id = n.toLong(), uri = "p$n", dateTakenMs = n.toLong(),
                isProtected = n == 24, isFavorite = n == 23)
        }
        val snapshot = storageOverview(state.copy(items = photos + movie))
        val overview = HomeOverview(snapshot)
        assertEquals((22 downTo 3).map { "p$it" }, overview.swipePhotos(emptySet()).map { it.uri })
        val cart = (3..22).mapTo(hashSetOf()) { "p$it" }
        assertEquals(listOf("p2", "p1"), overview.swipePhotos(cart).map { it.uri })
        assertEquals(snapshot.swipePhotos(cart), overview.swipePhotos(cart))
        assertTrue(overview.swipePhotos(cart + setOf("p1", "p2")).isEmpty())
    }

    @Test fun resumeExplainsExactlyHowManyOfTheGroupAreOnHold() {
        val pair = listOf(photo, photo.copy(id = 42L, uri = "other"))
        val group = SimilarPhotoGroup("g", pair.map { SimilarPhoto(it, "00") })
        val ready = state.copy(items = pair, similarGroups = listOf(group),
            photoAnalysis = state.photoAnalysis.copy(phase = PhotoAnalysisPhase.COMPLETE),
            reviewEntries = listOf(PhotoReviewEntry(group.id, photo.uri, photo.fingerprint,
                photo.volumeVersion, PhotoReviewDecision.DEFER, 1L)))
        val pick = pick(ready)
        assertEquals(HomeTask.RESUME, pick.task)
        assertEquals(2, pick.photoCount)
        assertEquals(1, pick.deferredCount)
    }
}
