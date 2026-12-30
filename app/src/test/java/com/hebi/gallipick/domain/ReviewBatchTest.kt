package com.hebi.gallipick.domain

import org.junit.Assert.*
import org.junit.Test

class ReviewBatchTest {
    private fun photo(i: Int) = MediaItem("u$i", i.toLong(), "external_primary", "p.jpg", MediaKind.PHOTO,
        "image/jpeg", "DCIM/", 100, 600, 800, 0, 100, 10, 10, volumeVersion = "v")
    private val items = (1..12).map(::photo)
    private val groups = items.chunked(4).mapIndexed { i, photos ->
        SimilarPhotoGroup("g$i", photos.map { SimilarPhoto(it, "00") })
    }
    private fun make(group: SimilarPhotoGroup, keep: Int): ReviewUpdate {
        val choices = group.items.mapIndexed { i, item ->
            item.uri to if (i < keep) PhotoReviewDecision.KEEP else PhotoReviewDecision.CANDIDATE
        }.toMap()
        return ReviewUpdate(group, choices, choices.filterValues { it == PhotoReviewDecision.CANDIDATE }.keys)
    }

    @Test fun threeKeepsFiveExplicitCandidatesAndOneDeferredGroup() {
        val batch = listOf(make(groups[0], 2), make(groups[1], 1),
            ReviewUpdate(groups[2], groups[2].items.associate { it.uri to PhotoReviewDecision.DEFER }))
        val rows = requireNotNull(reviewRows(batch, groups, items, emptySet(), 100))
        val summary = summarizePicks(rows, batch.flatMap { it.include }.toSet(), items, emptySet())
        assertEquals(3, summary.kept.size)
        assertEquals(5, summary.candidates.size)
        assertEquals(1, summary.deferredGroups)
        assertEquals(4, summary.deferredCount)
        assertTrue(summarizePicks(rows, emptySet(), items, emptySet()).candidates.isEmpty())
        assertTrue(summarizePicks(rows, batch.flatMap { it.include }.toSet(), emptyList(), emptySet()).kept.isEmpty())
    }

    @Test fun allKeptOrUnmarkedNeedsNoMoveAndStaleOrProtectedSelectionsFailClosed() {
        val group = groups.first()
        assertEquals(4, reviewRows(listOf(make(group, 4)), groups, items, emptySet(), 100)?.size)
        assertTrue(reviewRows(listOf(ReviewUpdate(group, emptyMap())), groups, items, emptySet(), 100)!!.isEmpty())
        assertNull(reviewRows(listOf(make(group, 0)), groups, items, emptySet(), 100))
        assertNull(reviewRows(listOf(make(group, 2)), groups, items, setOf("DCIM/"), 100))
        assertNull(reviewRows(listOf(make(group, 2)), groups, items.drop(1), emptySet(), 100))
        assertNull(reviewRows(listOf(make(group, 2)), groups, items.map { it.copy(volumeVersion = "next") }, emptySet(), 100))
        assertNull(reviewRows(listOf(make(group, 2).copy(include = setOf("u1"))), groups, items, emptySet(), 100))
    }

    @Test fun aKeepOrDeferralInAnotherGroupBlocksTheSameCandidate() {
        val entry = PhotoReviewEntry("single:u1", "u1", "f", "v", PhotoReviewDecision.CANDIDATE, 10)
        assertEquals(setOf("u1"), actionableReviewUris(listOf(entry, entry.copy(groupId = "g"))))
        for (choice in listOf(PhotoReviewDecision.KEEP, PhotoReviewDecision.DEFER)) {
            assertTrue(actionableReviewUris(listOf(entry, entry.copy(groupId = "g", decision = choice))).isEmpty())
        }
    }

    @Test fun twoSavesMustAlsoLeaveASurvivorAndHonorHoldsWhileGroupsRebuild() {
        val first = items.take(3).map { make(it.asSingleReview(), 0) }
        val prior = requireNotNull(reviewRows(first, groups, items, emptySet(), 1))
        val last = listOf(make(items[3].asSingleReview(), 0))
        assertNull(reviewRows(last, groups, items, emptySet(), 2, prior))
        val hold = prior[0].copy(groupId = "rebuilding", decision = PhotoReviewDecision.DEFER)
        assertFalse("u1" in actionableReviewUris(prior, prior + hold))
        assertTrue("u1" in actionableReviewUris(prior, prior + hold.copy(volumeVersion = "old")))
        assertNull(reviewRows(first, emptyList(), items, emptySet(), 3, listOf(hold)))
        assertNotNull(reviewRows(last, groups, items, emptySet(), 4, prior + hold))
    }

    @Test fun singletonIsBoundToOneExactVersionAndCannotBypassGroupRetention() {
        val single = items.first().asSingleReview()
        val rows = requireNotNull(reviewRows(listOf(make(single, 0)), emptyList(), items, emptySet(), 10))
        assertEquals(single, singleReviewGroups(items, rows).single())
        assertTrue(singleReviewGroups(items.map { it.copy(generationModified = 2) }, rows).isEmpty())
        assertNull(reviewRows(items.take(4).map { make(it.asSingleReview(), 0) }, groups, items, emptySet(), 10))
    }
}
