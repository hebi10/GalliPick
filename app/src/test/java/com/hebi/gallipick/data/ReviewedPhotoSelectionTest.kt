package com.hebi.gallipick.data

import com.hebi.gallipick.domain.BurstPhotoGrouper
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.SimilarPhoto
import com.hebi.gallipick.domain.SimilarPhotoGrouper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReviewedPhotoSelectionTest {
    private fun photo(id: Long) = SimilarPhoto(
        MediaItem("content://photo/$id", id, "external", "$id.jpg", MediaKind.PHOTO, "image/jpeg",
            "DCIM/Camera/", 300, 64, 64, 0, 1_000 + id, 10, 10, volumeVersion = "storage-A"),
        "0000000000000000",
    )

    private val selected = photo(1)
    private val keeper = photo(2)
    private val photos = listOf(selected, keeper)
    private val similar = SimilarPhotoGrouper.groups(photos).single()
    private val burst = BurstPhotoGrouper.groups(photos).single()
    private val versions = mapOf(selected.item.uri to selected.item)

    @Test fun keepsOnlyExplicitChoicesInTheSameReviewedGroupAfterRefresh() {
        for (original in listOf(similar, burst)) {
            val rediscovered = original.copy(photos = photos.map { it.copy(sharpnessScore = 0.8) })
            assertEquals(listOf(selected.item), retainedReviewedPhotos(
                listOf(original), listOf(rediscovered), versions, emptySet(),
            ))
            assertTrue(retainedReviewedPhotos(listOf(original), emptyList(), versions, emptySet()).isEmpty())
        }
    }

    @Test fun rejectsAReusedUriFromAnotherVolumeEvenWhenTheFingerprintMatches() {
        val stale = mapOf(selected.item.uri to selected.item.copy(volumeVersion = "old-volume"))
        assertTrue(retainedReviewedPhotos(listOf(similar), listOf(similar), stale, emptySet()).isEmpty())
        val unknown = selected.copy(item = selected.item.copy(volumeVersion = ""))
        val unverified = similar.copy(photos = listOf(unknown, keeper))
        assertTrue(retainedReviewedPhotos(listOf(unverified), listOf(unverified),
            mapOf(unknown.item.uri to unknown.item), emptySet()).isEmpty())
    }

    @Test fun changingASurvivorOrGroupMembershipRequiresAnotherReview() {
        val changed = listOf(
            listOf(selected),
            photos + photo(3),
            listOf(selected, keeper.copy(item = keeper.item.copy(generationModified = 2))),
            listOf(selected, keeper.copy(item = keeper.item.copy(volumeVersion = "storage-B"))),
            listOf(selected, keeper.copy(phash = "0000000000000001")),
        )
        for (updated in changed) {
            val groups = listOf(similar.copy(photos = updated), burst)
            assertTrue(retainedReviewedPhotos(listOf(similar, burst), groups, versions, emptySet()).isEmpty())
        }
    }

    @Test fun dropsFavoritesProtectedFoldersAndChangedSelectionsButKeepsOtherGroups() {
        val other = listOf(photo(3), photo(4))
        val second = SimilarPhotoGrouper.groups(other).single()
        val chosen = versions + (other[0].item.uri to other[0].item)
        for (item in listOf(selected.item.copy(isFavorite = true), selected.item.copy(isProtected = true),
            selected.item.copy(volumeVersion = "other"), selected.item.copy(dateModifiedMs = 30))) {
            val updated = similar.copy(photos = listOf(selected.copy(item = item), keeper))
            assertEquals(listOf(other[0].item), retainedReviewedPhotos(
                listOf(similar, second), listOf(updated, second), chosen, emptySet(),
            ))
        }
        assertTrue(retainedReviewedPhotos(listOf(similar), listOf(similar), versions, setOf("DCIM/")).isEmpty())
        assertTrue(retainedReviewedPhotos(listOf(similar), listOf(similar),
            versions + (keeper.item.uri to keeper.item), emptySet()).isEmpty())
    }
}
