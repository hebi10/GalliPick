package com.hebi.gallipick.ui

import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.*
import org.junit.Assert.*
import org.junit.Test

class LargeVideoReviewTest {
    @Test fun includesOnlyAllowedVideosAndRanksTheLargestTen() {
        val files = (1L..12L).map(::video)
        val blocked = listOf(
            video(13).copy(isProtected = true), video(14).copy(isFavorite = true),
            video(15).copy(relativePath = "Private/Clip/"), video(16).copy(isTrashed = true),
            video(17).copy(kind = MediaKind.PHOTO), video(18),
        )
        val state = AppUiState(
            access = MediaAccess.PARTIAL, catalogReady = true, items = files + blocked + files.last(),
            duplicateKeepers = mapOf("kept" to blocked.last().uri), protectedFolders = setOf("Private/"),
        )
        val expected = files.reversed().take(10)
        assertEquals(expected, largestReviewVideos(state))
        assertTrue(largestReviewVideos(state.copy(access = MediaAccess.NONE)).isEmpty())
        assertTrue(largestReviewVideos(state.copy(loading = true)).isEmpty())
        assertTrue(largestReviewVideos(state.copy(catalogError = "failed")).isEmpty())
        assertTrue(largestReviewVideos(state.copy(catalogReady = false)).isEmpty())
    }

    @Test fun decisionsRequireTheSameVolumeFileAndFingerprint() {
        val file = video(1)
        val key = videoReviewKey(file)
        assertEquals(key, videoReviewKey(file.copy()))
        assertNotEquals(key, videoReviewKey(file.copy(volumeVersion = "new")))
        assertNotEquals(key, videoReviewKey(file.copy(generationModified = 2)))
        assertNotEquals(key, videoReviewKey(file.copy(uri = "content://other/1")))
        assertFalse(key.contains(file.uri))
        assertFalse(key.contains(file.displayName))
    }

    @Test fun keptAndDeferredVideosRemainReviewableButStayOutOfGoalSuggestions() {
        val files = (1L..3L).map { video(it).copy(sizeBytes = it * 1_000_000_000L) }
        val state = AppUiState(access = MediaAccess.FULL, catalogReady = true, items = files)
        val notes = mapOf(
            videoReviewKey(files[0]) to PhotoReviewDecision.KEEP,
            videoReviewKey(files[1]) to PhotoReviewDecision.DEFER,
            videoReviewKey(files[2]) to PhotoReviewDecision.CANDIDATE,
        )
        assertEquals(files.reversed(), largestReviewVideos(state))
        assertEquals(listOf(files[2]), storageOverview(state, notes).review)
    }

    @Test fun returningToVideoReviewOnlyShowsMatchingSessionCandidates() {
        val queue = (1L..4L).map(::video)
        val cart = GalleryCart()
        cart.add(queue + queue.first() + video(5))
        val notes = mapOf(videoReviewKey(queue[1]) to PhotoReviewDecision.KEEP,
            videoReviewKey(queue[2]) to PhotoReviewDecision.DEFER)
        val changed = queue.dropLast(1) + queue.last().copy(volumeVersion = "replaced")
        assertEquals(listOf(queue.first()), videoCandidates(changed, cart.files, notes))
        cart.remove(queue.first())
        assertTrue(videoCandidates(changed, cart.files, notes).isEmpty())
        assertTrue(videoCandidates(queue, GalleryCart().files, emptyMap()).isEmpty())
    }

    @Test fun previewTimesStayInsideTheVideoAndHandleMissingDuration() {
        assertEquals(listOf(0L, 5_000_000L, 9_999_000L), videoPreviewTimesUs(10_000))
        assertTrue(videoPreviewTimesUs(0L).isEmpty())
        assertTrue(videoPreviewTimesUs(-1L).isEmpty())
        assertTrue(videoPreviewTimesUs(Long.MAX_VALUE).all { it >= 0 })
    }

    @Test fun shortClipsNeverRepeatAPreviewTimestampAndSeekInMilliseconds() {
        assertEquals(listOf(0L), videoPreviewTimesUs(1L))
        assertEquals(listOf(0L, 1_000L), videoPreviewTimesUs(2L))
        assertEquals(listOf(0L, 1_000L, 2_000L), videoPreviewTimesUs(3L))
        assertEquals(listOf(0L, 102_000L, 203_999L), videoPreviewScenes(204_000L).map { it.positionMs })
        assertEquals(listOf("시작", "끝"), videoPreviewScenes(2L).map { it.label })
        assertTrue(videoPreviewScenes(0).isEmpty())
    }

    @Test fun writingANewCandidateNeverPersistsItAsMoveAuthority() {
        val saved = mapOf(
            "other" to PhotoReviewDecision.KEEP, "legacy" to PhotoReviewDecision.CANDIDATE,
            "review" to PhotoReviewDecision.DEFER,
        )
        val next = updatedVideoReviewNotes(saved, "review", PhotoReviewDecision.CANDIDATE)
        assertFalse("review" in next)
        assertEquals(PhotoReviewDecision.KEEP, next["other"])
        assertEquals(PhotoReviewDecision.CANDIDATE, next["legacy"])
        assertEquals(PhotoReviewDecision.KEEP, updatedVideoReviewNotes(next, "review", PhotoReviewDecision.KEEP)["review"])
    }

    private fun video(id: Long) = MediaItem(
        "content://fixture/$id", id, "external_primary", "movie-$id.mp4", MediaKind.VIDEO, "video/mp4",
        "Movies/", id * 1024L, 1920, 1080, 10_000, 10, 10, 10, volumeVersion = "first",
    )
}
