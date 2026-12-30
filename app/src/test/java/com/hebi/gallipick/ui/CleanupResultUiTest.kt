package com.hebi.gallipick.ui

import com.hebi.gallipick.domain.TrashOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CleanupResultUiTest {
    @Test fun successRequiresFreshConfirmationOfAtLeastOneFile() {
        val result = CleanupOperationResult.verified(TrashOutcome(3, 0, 0, 3_500L), false, 3, 4_000L)
        assertEquals(CleanupResultStatus.SUCCESS, result.status)
        assertEquals(3, result.completedCount)
        assertEquals(4_000L, result.requestedBytes)
        assertEquals(3_500L, result.confirmedCompletedBytes)
        assertEquals("3개를 휴지통에 옮겼어요", result.title)
    }

    @Test fun aVerifiedRestoreCountsFilesWithoutImplyingNewFreeSpace() {
        val result = CleanupOperationResult.verified(TrashOutcome(2, 0, 0, 4_096L), true, 2, 4_096L)
        assertEquals("2개를 복원했어요", result.title)
        assertEquals(4_096L, result.confirmedCompletedBytes)
        assertFalse(result.title.contains("여유 공간"))
    }

    @Test fun partialConfirmationDoesNotClaimAllItemsSucceeded() {
        val result = CleanupOperationResult.verified(TrashOutcome(2, 1, 1, 4_000L), true, 4, 8_000L)
        assertEquals(CleanupResultStatus.PARTIAL, result.status)
        assertEquals(2, result.completedCount)
        assertEquals(1, result.unchangedCount)
        assertEquals(1, result.unknownCount)
        assertEquals(4_000L, result.confirmedCompletedBytes)
        assertFalse(result.title.contains("완료"))
    }

    @Test fun partialOutcomeReportsUnaccountedItemsEvenWhenAllReportedRowsSucceeded() {
        val result = CleanupOperationResult.verified(TrashOutcome(1, 0, 0, 4_000_000L), false, 3, 20_000_000L)
        assertEquals(CleanupResultStatus.PARTIAL, result.status)
        assertEquals(2, result.unknownCount)
        assertEquals(4_000_000L, result.confirmedCompletedBytes)
        assertFalse(result.fullyConfirmed)
    }

    @Test fun impossibleCountsAndBytesNeverProduceSuccessOrAnActionableReceipt() {
        val excess = CleanupOperationResult.verified(TrashOutcome(2, 0, 0, 3L), false, 1, 4L)
        val excessBytes = CleanupOperationResult.verified(TrashOutcome(1, 0, 0, 5L), false, 1, 4L)
        val missing = CleanupOperationResult.verified(TrashOutcome(0, 0, 0), true, 2, 4L)
        for (result in listOf(excess, excessBytes, missing)) {
            assertEquals(CleanupResultStatus.UNKNOWN, result.status)
            assertEquals(0, result.completedCount)
            assertEquals(result.requestedCount, result.unknownCount)
            assertFalse(result.fullyConfirmed)
        }
    }

    @Test fun aStaleSuccessSnapshotCannotDisplayTheCompletionIllustration() {
        val stale = CleanupOperationResult(CleanupResultStatus.SUCCESS, false, requestedCount = 3, completedCount = 1)
        assertFalse(stale.fullyConfirmed)
        assertFalse(stale.title.contains("완료"))
        val result = CleanupOperationResult.verified(TrashOutcome(1, 1, 1, 4_000_000L), false, 3, 20_000_000L)
        assertEquals(CleanupResultStatus.PARTIAL, result.status)
        assertEquals(1, result.unchangedCount)
        assertEquals(1, result.unknownCount)
        assertEquals(4_000_000L, result.confirmedCompletedBytes)
    }

    @Test fun noObservedChangesAreNotSuccess() {
        assertEquals(CleanupResultStatus.FAILED,
            CleanupOperationResult.verified(TrashOutcome(0, 2, 0), false, 2, 2_000L).status)
        assertEquals(CleanupResultStatus.UNKNOWN,
            CleanupOperationResult.verified(TrashOutcome(0, 1, 1), false, 2, 2_000L).status)
        assertEquals(CleanupResultStatus.FAILED,
            CleanupOperationResult.verified(TrashOutcome(0, 0, 0), false, 0, 0).status)
    }

    @Test fun cancellationAndVerificationFailuresAreExplicit() {
        val cancelled = CleanupOperationResult.cancelled(true, 2, 1_024L)
        assertEquals(CleanupResultStatus.CANCELED, cancelled.status)
        assertEquals(0, cancelled.completedCount)
        assertEquals(0L, cancelled.confirmedCompletedBytes)
        assertEquals(CleanupResultStatus.UNKNOWN, CleanupOperationResult.unknown(false, 2, 1_024L).status)
        assertEquals(CleanupResultStatus.FAILED, CleanupOperationResult.failed(false, 2, 1_024L).status)
    }
}
