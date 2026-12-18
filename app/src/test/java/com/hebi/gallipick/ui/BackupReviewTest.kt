package com.hebi.gallipick.ui

import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupReviewTest {
    private val photo = MediaItem(
        "content://media/1", 1, "external_primary", "camera.jpg", MediaKind.PHOTO,
        "image/jpeg", "DCIM/", 1024, 200, 100, 0, 1, 1, 1, volumeVersion = "v1",
    )
    private val ready = AppUiState(access = MediaAccess.FULL, catalogReady = true, items = listOf(photo))
    private val review = BackupReview(ready.items, ready.access)

    @Test fun transientRefreshKeepsAnExistingTransferButCannotStartAnother() {
        val loading = ready.copy(loading = true, catalogReady = false, items = emptyList())
        assertTrue(review.canStart(ready))
        assertFalse(review.canStart(loading))
        assertTrue(review.canContinue(loading))
        assertFalse(review.canContinue(ready.copy(catalogError = "unavailable")))
    }

    @Test fun narrowerAccessStopsEvenDuringRefreshAndPartialAccessRechecksEachFile() {
        assertFalse(review.canContinue(ready.copy(access = MediaAccess.NONE, loading = true)))
        val restricted = ready.copy(access = MediaAccess.PARTIAL)
        assertFalse(review.canContinue(restricted.copy(loading = true)))
        val allowed = BackupReview(restricted.items, restricted.access)
        assertTrue(allowed.canStart(restricted))
        assertFalse(allowed.canContinue(restricted.copy(items = emptyList())))
    }

    @Test fun reusedUrisChangedVersionsAndUnsupportedSourcesInvalidateTheReview() {
        for (replacement in listOf(
            photo.copy(volumeVersion = "v2"), photo.copy(generationModified = 2),
            photo.copy(isTrashed = true), photo.copy(mimeType = "text/html"),
        )) {
            val changed = ready.copy(items = listOf(replacement))
            assertFalse(review.canStart(changed))
            assertFalse(review.canContinue(changed))
        }
    }

    @Test fun refusesEmptyDuplicateOrOversizedSubmissions() {
        val many = (1L..21L).map { photo.copy(id = it, uri = "content://media/$it") }
        val all = ready.copy(items = many)
        assertFalse(BackupReview(emptyList(), all.access).canStart(all))
        assertFalse(BackupReview(listOf(photo, photo), all.access).canStart(all))
        assertFalse(BackupReview(many, all.access).canStart(all))
        assertTrue(BackupReview(many.take(20), all.access).canStart(all))
    }
}
