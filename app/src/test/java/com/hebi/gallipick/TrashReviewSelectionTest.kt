package com.hebi.gallipick

import com.hebi.gallipick.domain.DuplicateGroup
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.SimilarPhoto
import com.hebi.gallipick.domain.SimilarPhotoGroup
import org.junit.Assert.*
import org.junit.Test

class TrashReviewSelectionTest {
    private fun file(id: Long) = MediaItem(
        "content://fixture/$id", id, "external_primary", "$id.jpg", MediaKind.PHOTO,
        "image/jpeg", "DCIM/", 4096L, 100, 100, 0, 1, 1, 1, volumeVersion = "current",
    )

    private val a = file(1)
    private val b = file(2)
    private val c = file(3)
    private val d = file(4)
    private val review = TrashReview(
        items = listOf(b, d), restore = false, excluded = 0,
        safetyGroups = listOf(DuplicateGroup("same", listOf(a, b))),
        similarSafetyGroups = listOf(SimilarPhotoGroup("similar", listOf(SimilarPhoto(c, "1"), SimilarPhoto(d, "2")))),
        survivors = listOf(a, c), keeperChoices = mapOf("same" to a.uri),
        selectionSnapshot = setOf(b.uri, d.uri, "unrelated"), cloudCopy = null,
    )

    @Test fun removingAFileOnlyDropsItsOwnGuardAndKeepsTheOtherSnapshot() {
        val reduced = requireNotNull(review.withoutCandidate(b.uri))
        assertEquals(listOf(d), reduced.items)
        assertEquals(listOf(c), reduced.kept)
        assertTrue(reduced.safetyGroups.isEmpty())
        assertTrue(reduced.keeperChoices.isEmpty())
        assertEquals(review.similarSafetyGroups, reduced.similarSafetyGroups)
        assertEquals(setOf("unrelated", d.uri), reduced.selectionSnapshot)
        val empty = requireNotNull(reduced.withoutCandidate(d.uri))
        assertTrue(empty.items.isEmpty())
        assertTrue(empty.kept.isEmpty())
        assertEquals(setOf("unrelated"), empty.selectionSnapshot)
    }

    @Test fun removingASimilarCandidateKeepsTheExactDuplicateProof() {
        val reduced = requireNotNull(review.withoutCandidate(d.uri))
        assertTrue(reduced.similarSafetyGroups.isEmpty())
        assertEquals(listOf(a), reduced.kept)
        assertEquals(review.keeperChoices, reduced.keeperChoices)
        assertEquals(listOf(b), reduced.items)
        assertNull(reduced.withoutCandidate(d.uri))
    }

    @Test fun restoreAndCloudCopyReviewsCannotBeShrunkByTheMoveControl() {
        assertNull(review.withoutCandidate("unrelated"))
        assertNull(review.withoutCandidate(a.uri))
        assertNull(review.copy(restore = true).withoutCandidate(b.uri))
        val check = CloudDeviceCopyCheck({ true }, { true })
        assertNull(review.copy(cloudCopy = check).withoutCandidate(b.uri))
        assertNull(review.copy(survivors = emptyList()).withoutCandidate(b.uri))
    }

    @Test fun mergingRoutesCountsOneFileOnceAndRejectsConflictingVersions() {
        assertEquals(listOf(a, b), uniqueReviewItems(listOf(a, b, a.copy())))
        assertNull(uniqueReviewItems(listOf(a, a.copy(generationModified = 2L))))
        assertNull(uniqueReviewItems(listOf(a, a.copy(isProtected = true))))
    }
}
