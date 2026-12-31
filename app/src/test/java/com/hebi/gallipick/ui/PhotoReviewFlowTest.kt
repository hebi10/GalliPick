package com.hebi.gallipick.ui

import com.hebi.gallipick.domain.*
import com.hebi.gallipick.domain.PhotoReviewDecision.*
import org.junit.Assert.*
import org.junit.Test

class PhotoReviewFlowTest {
    private fun group(name: String, count: Int = 4) = SimilarPhotoGroup(name, (1..count).map { index ->
        val id = name + index
        SimilarPhoto(MediaItem(id, id.hashCode().toLong(), "primary", "$id.jpg", MediaKind.PHOTO,
            "image/jpeg", "DCIM/Camera/", 1024L, 3000, 2000, 0, 1L, 1L, 1L), "0000000000000000")
    })

    private val a = group("A")
    private val b = group("B")
    private val c = group("C", 3)

    private fun marks(group: SimilarPhotoGroup, choice: PhotoReviewDecision) = group.items.map {
        PhotoReviewEntry(group.id, it.uri, it.fingerprint, it.volumeVersion, choice, 1L)
    }

    @Test fun replacingOneReviewDropsItsCandidatesButDoesNotEraseManualSources() {
        val cart = GalleryCart()
        val files = a.items.take(3)
        val manual = files.take(1)
        cart.add(manual)
        val decision = ReviewUpdate(a, files.associate { it.uri to CANDIDATE }, files.map { it.uri }.toSet())
        cart.replaceReview(setOf(a.id), emptySet(), listOf(decision), files)
        assertEquals(files, cart.files)
        cart.replaceReview(setOf(a.id), emptySet(), emptyList(), emptyList())
        assertEquals(manual, cart.files)
        cart.replaceReview(setOf(a.id), setOf(manual.single().uri), emptyList(), emptyList())
        assertTrue(cart.files.isEmpty())
        cart.replaceReview(setOf(a.id), emptySet(), listOf(decision), files)
        cart.reconcile(emptyList())
        assertTrue(cart.files.isEmpty())
    }

    @Test fun deferredQueueSkipsCompletedAndMissingGroupsAndNeverLoopsBack() {
        val groups = listOf(a, b, c)
        val entries = marks(a, DEFER) + marks(b, KEEP) + marks(c, DEFER)
        val visible = reviewInboxGroupIds(groups, entries, emptySet(), ReviewFilter.DEFERRED)
        assertEquals(listOf("A", "C"), visible)
        assertEquals(listOf("C"), reviewQueueFrom(visible, "C"))
        assertTrue(reviewQueueFrom(visible, "B").isEmpty())
        assertEquals(listOf("C"), reviewInboxGroupIds(listOf(b, c), entries, emptySet(), ReviewFilter.DEFERRED))
        assertEquals(listOf("B"), reviewInboxGroupIds(groups, entries, emptySet(), ReviewFilter.COMPLETE))
        val finished = marks(a, KEEP) + marks(c, KEEP)
        assertTrue(reviewInboxGroupIds(groups, finished, emptySet(), ReviewFilter.DEFERRED).isEmpty())
    }

    @Test fun confirmationUsesTheFilteredGroupIdsButHiddenHoldsStillWin() {
        val groups = listOf(a, b, c)
        val entries = marks(a, CANDIDATE).take(1) + marks(a, DEFER).takeLast(1) +
            marks(b, CANDIDATE).take(2) + marks(b, KEEP).takeLast(2) +
            marks(c, CANDIDATE).take(1) + marks(c, DEFER).takeLast(1)
        val valid = PhotoReviewInboxPolicy.valid(groups, entries, emptySet())
        fun visible(filter: ReviewFilter) = reviewInboxGroupIds(groups, entries, emptySet(), filter)
        val deferred = visible(ReviewFilter.DEFERRED)
        assertEquals(setOf("A1", "C1"), visibleReviewCandidates(deferred, valid, entries))
        assertEquals(setOf("B1", "B2"), visibleReviewCandidates(visible(ReviewFilter.COMPLETE), valid, entries))
        val heldElsewhere = marks(a, KEEP).first().copy(groupId = "single:A1")
        assertEquals(setOf("C1"), visibleReviewCandidates(deferred, valid, entries + heldElsewhere))
        assertTrue(visibleReviewCandidates(emptyList(), valid, entries).isEmpty())
    }

    @Test fun expiredFileIdentitiesCannotStartAnOldReview() {
        val group = group("one", 1).copy(id = "single:one1")
        val saved = marks(group, DEFER)
        val stale = saved.single().copy(volumeVersion = "retired")
        val missing = group.copy(photos = emptyList())
        val deleted = group.copy(photos = group.photos.map { it.copy(item = it.item.copy(isTrashed = true)) })
        fun ids(current: SimilarPhotoGroup, notes: List<PhotoReviewEntry>) =
            reviewInboxGroupIds(listOf(current), notes, emptySet(), ReviewFilter.DEFERRED)
        assertEquals(listOf("single:one1"), ids(group, saved))
        assertTrue(ids(group, listOf(stale)).isEmpty())
        assertTrue(ids(missing, saved).isEmpty())
        val brokenPair = group.copy(id = "pair")
        assertTrue(ids(brokenPair, marks(brokenPair, DEFER)).isEmpty())
        assertTrue(ids(deleted, saved).isEmpty())
    }

    @Test fun keepingTwoPhotosDoesNotDecideOrSelectTheOthers() {
        val draft = PhotoReviewDraft().choose(a, "A1", KEEP, emptySet()).choose(a, "A2", KEEP, emptySet())
        assertEquals(mapOf("A1" to KEEP, "A2" to KEEP), draft.decisions)
        assertTrue(draft.candidates.isEmpty())
        assertEquals(mapOf("A1" to KEEP), draft.choose(a, "A2", null, emptySet()).decisions)
        assertEquals(mapOf("A1" to DEFER, "A2" to DEFER, "A3" to DEFER, "A4" to DEFER),
            draft.deferAll(a).decisions)
    }

    @Test fun markingNeverTakesTheLastPhotoOrBypassesProtection() {
        val pair = group("P", 2)
        val first = PhotoReviewDraft().choose(pair, "P1", CANDIDATE, emptySet())
        assertEquals(setOf("P1"), first.candidates)
        assertEquals(first, first.choose(pair, "P2", CANDIDATE, emptySet()))
        val none = PhotoReviewDraft()
        val favorite = a.copy(photos = a.photos.map { it.copy(item = it.item.copy(isFavorite = true)) })
        assertEquals(none, none.choose(a, "A1", CANDIDATE, setOf("DCIM/")))
        assertEquals(none, none.choose(favorite, "A1", CANDIDATE, emptySet()))
        assertEquals(none, none.choose(a, "missing", KEEP, emptySet()))
        assertFalse(first.canApply(pair, setOf("DCIM/")))
        assertFalse(first.canApply(group("P", 1), emptySet()))
    }

    @Test fun storedCandidatesNeedASecondExplicitChoiceAndOnlyEligibleOnesCanBeAdded() {
        val entries = marks(a, CANDIDATE).take(2) + marks(a, KEEP).takeLast(1) + marks(b, KEEP)
        val draft = PhotoReviewDraft.from(a, entries, emptySet())
        assertEquals(setOf("A1", "A2"), draft.candidates)
        assertTrue(draft.requestedCandidates(emptySet()).isEmpty())
        assertEquals(setOf("A2"), draft.requestedCandidates(setOf("A2", "A3", "A4", "B1")))
        val changed = draft.choose(a, "A2", DEFER, emptySet())
        assertTrue(changed.requestedCandidates(setOf("A2")).isEmpty())
    }

    @Test fun staleOrConflictingSavedNotesNeverSilentlyChooseAnOriginal() {
        val expired = marks(a, KEEP).first().copy(fingerprint = "outdated")
        assertTrue(PhotoReviewDraft.from(a, listOf(expired), emptySet()).decisions.isEmpty())
        val conflicting = PhotoReviewDraft.from(a, marks(a, CANDIDATE), emptySet())
        assertFalse(conflicting.canApply(a, emptySet()))
        assertTrue(conflicting.choose(a, "A1", null, emptySet()).canApply(a, emptySet()))
    }
}
