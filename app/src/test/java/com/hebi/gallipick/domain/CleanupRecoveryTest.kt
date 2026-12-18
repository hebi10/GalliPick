package com.hebi.gallipick.domain

import org.junit.Assert.*
import org.junit.Test

class CleanupRecoveryTest {
    private fun file(id: Long) = MediaItem(
        "content://media/external_primary/images/media/$id", id, "external_primary", "private$id.jpg",
        MediaKind.PHOTO, "image/jpeg", "DCIM/private/", 1_024L, 20, 30, 0, 10, 20, 30,
        generationModified = 12, isTrashed = true, volumeVersion = "epoch",
    )
    private val now = 100_000L
    private val entry = CleanupHistoryEntry("one", now, CleanupHistoryAction.MOVE_TO_TRASH, 4, 3, 3_072,
        (1L..3L).mapTo(hashSetOf()) { requireNotNull(CleanupRecovery.key(file(it))) })

    @Test fun includesOnlyTheVerifiedFilesAndExcludesLaterMoves() {
        val trashed = listOf(file(1), file(2).copy(generationModified = 14), file(4), file(1))
        val active = listOf(file(3).copy(isTrashed = false, generationModified = 13))
        val result = CleanupRecovery.review(entry, trashed, active, now)
        assertEquals(listOf(file(1)), result.available)
        assertEquals(1, result.restored)
        assertEquals(1, result.unknown)
    }

    @Test fun rejectsReusedIdsChangedMetadataAndExpiredOrInvalidRecords() {
        val changed = listOf(file(1).copy(volumeVersion = "new"), file(2).copy(sizeBytes = 1),
            file(3).copy(dateModifiedMs = 9))
        assertEquals(3, CleanupRecovery.review(entry, changed, emptyList(), now).unknown)
        assertFalse(CleanupRecovery.valid(entry, now - 1))
        assertFalse(CleanupRecovery.valid(entry, now + CleanupRecovery.LIFETIME_MS))
        assertFalse(CleanupRecovery.valid(entry.copy(action = CleanupHistoryAction.RESTORE), now))
        assertFalse(CleanupRecovery.valid(entry.copy(restoreKeys = emptySet()), now))
        assertFalse(CleanupRecovery.valid(entry.copy(confirmedCount = 501), now))
    }

    @Test fun onlyConfirmedPostMoveIdentitiesAreRecordedWithoutNamesOrPaths() {
        val original = (1L..3L).map { file(it).copy(isTrashed = false, generationModified = 11) }
        val keys = mutableSetOf<String>()
        val now = listOf(file(1), original[1], file(3).copy(volumeVersion = "new")).associateBy { it.uri }
        val outcome = TrashOutcomePolicy.classify(original.map(TrashIdentity::from), now, false) {
            CleanupRecovery.key(it)?.let(keys::add)
        }
        assertEquals(TrashOutcome(1, 1, 1, 1024), outcome)
        assertEquals(setOf(CleanupRecovery.key(file(1))), keys)
        assertFalse(keys.single().contains("private"))
        assertFalse(keys.single().contains("content://"))
        assertNull(CleanupRecovery.key(file(1).copy(generationModified = 0)))
        assertNull(CleanupRecovery.key(file(1).copy(volumeVersion = "")))
    }
}
