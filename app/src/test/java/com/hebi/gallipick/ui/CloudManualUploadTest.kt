package com.hebi.gallipick.ui

import com.hebi.gallipick.data.cloud.CloudBackupException
import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.data.cloud.CloudBackupPhase
import com.hebi.gallipick.data.cloud.CloudBackupResult
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudManualUploadTest {
    private val owner = CloudManualUploadOwner("owner", CloudBackupNamespace.PRODUCTION)
    private val video = MediaItem(
        uri = "content://media/video/1", id = 1, volume = "external", displayName = "video.mp4",
        kind = MediaKind.VIDEO, mimeType = "video/mp4", relativePath = "Movies/",
        sizeBytes = 1_342_177_280, width = 1920, height = 1080, durationMs = 10_000,
        dateTakenMs = 0, dateAddedMs = 0, dateModifiedMs = 0,
    )

    @Test fun changingAccountCancelsTheTransferWithoutRequestingDeviceCopyReview() = runTest {
        val transfer = CloudManualUpload(backgroundScope)
        val started = CompletableDeferred<Unit>()
        var cancelled = false
        assertTrue(transfer.start(owner, video, removeDeviceCopyAfterVerification = true) { _, phase ->
            phase(CloudBackupPhase.UPLOADING)
            started.complete(Unit)
            try {
                CompletableDeferred<CloudBackupResult>().await()
            } finally {
                cancelled = true
            }
        })
        started.await()

        transfer.clearForOtherAccount("other-account")
        yield()

        assertNull(transfer.stateFor(owner))
        assertNull(transfer.stateFor(owner.copy(uid = "other-account")))
        assertTrue(cancelled)
        assertNull(transfer.pendingDeviceCopyReview)
    }

    @Test fun explicitlyPausingCancelsTheTransferAndLeavesTheOriginalAvailableToRetry() = runTest {
        val transfer = CloudManualUpload(backgroundScope)
        val started = CompletableDeferred<Unit>()
        assertTrue(transfer.start(owner, video, removeDeviceCopyAfterVerification = true) { _, phase ->
            phase(CloudBackupPhase.UPLOADING)
            started.complete(Unit)
            CompletableDeferred<CloudBackupResult>().await()
        })
        started.await()
        assertFalse(transfer.start(owner, video) { _, _ -> CloudBackupResult.VERIFIED })

        transfer.pause(owner)
        yield()
        assertEquals(video, transfer.stateFor(owner)?.item)
        assertTrue(transfer.stateFor(owner)?.paused == true)
        assertNull(transfer.stateFor(owner)?.phase)
        assertNull(transfer.pendingDeviceCopyReview)
    }

    @Test fun onlyServerVerificationCreatesASingleReviewForTheChosenOriginal() = runTest {
        val transfer = CloudManualUpload(backgroundScope)
        assertTrue(transfer.start(owner, video, removeDeviceCopyAfterVerification = true) { _, _ ->
            CloudBackupResult.VERIFICATION_PENDING
        })
        assertNull(transfer.pendingDeviceCopyReview)

        assertTrue(transfer.start(owner, video) { _, _ -> CloudBackupResult.VERIFIED })
        assertNull(transfer.pendingDeviceCopyReview)

        assertTrue(transfer.start(owner, video, removeDeviceCopyAfterVerification = true) { _, _ ->
            CloudBackupResult.VERIFIED
        })
        val first = checkNotNull(transfer.pendingDeviceCopyReview)
        assertEquals(owner, first.owner)
        assertEquals(video, first.item)
        assertTrue(transfer.consumeDeviceCopyReview(first))
        assertFalse(transfer.consumeDeviceCopyReview(first))

        assertTrue(transfer.start(owner, video, removeDeviceCopyAfterVerification = true) { _, _ ->
            CloudBackupResult.VERIFIED
        })
        assertFalse(transfer.consumeDeviceCopyReview(first))
        transfer.clearForOtherAccount("other-account")
        assertNull(transfer.pendingDeviceCopyReview)
    }

    @Test fun batchUploadsDeviceItemsInOrderAndRecordsUnequalOutcomes() = runTest {
        val transfer = CloudManualUpload(backgroundScope)
        val unavailable = deviceItem(2)
        val pending = deviceItem(3)
        val photo = deviceItem(4)
        val trashed = deviceItem(5).copy(isTrashed = true)
        val attempts = mutableListOf<MediaItem>()
        val releaseFirst = CompletableDeferred<Unit>()
        assertTrue(transfer.startBatch(owner, listOf(video, video, unavailable, pending, photo, trashed)) { item, _, phase ->
            attempts += item
            phase(CloudBackupPhase.UPLOADING)
            when (item) {
                video -> {
                    releaseFirst.await()
                    CloudBackupResult.VERIFIED
                }
                unavailable -> CloudBackupResult.ORIGINAL_UNAVAILABLE
                pending -> CloudBackupResult.VERIFICATION_PENDING
                else -> CloudBackupResult.VERIFIED
            }
        })
        assertEquals(listOf(video), attempts)
        assertEquals(video, transfer.stateFor(owner)?.item)
        assertEquals(4, transfer.batchStateFor(owner)?.total)
        assertEquals(0, transfer.batchStateFor(owner)?.completed)
        assertFalse(transfer.start(owner, video) { _, _ -> CloudBackupResult.VERIFIED })
        assertFalse(transfer.startBatch(owner, listOf(photo)) { _, _, _ -> CloudBackupResult.VERIFIED })

        releaseFirst.complete(Unit)
        yield()

        val result = checkNotNull(transfer.batchStateFor(owner))
        assertEquals(listOf(video, unavailable, pending, photo), attempts)
        assertEquals(attempts, result.outcomes.map { it.item })
        assertEquals(listOf(CloudBackupResult.VERIFIED, CloudBackupResult.ORIGINAL_UNAVAILABLE,
            CloudBackupResult.VERIFICATION_PENDING, CloudBackupResult.VERIFIED), result.outcomes.map { it.result })
        assertEquals(4, result.completed)
        assertFalse(result.running)
        assertNull(result.current)
    }

    @Test fun stoppingABatchRetainsFinishedOutcomesAndSkipsTheRemainingFiles() = runTest {
        val transfer = CloudManualUpload(backgroundScope)
        val interrupted = deviceItem(2)
        val next = deviceItem(3)
        val attempts = mutableListOf<MediaItem>()
        assertTrue(transfer.startBatch(owner, listOf(video, interrupted, next)) { item, _, _ ->
            attempts += item
            if (item == interrupted) CompletableDeferred<CloudBackupResult>().await() else CloudBackupResult.VERIFIED
        })
        assertEquals(interrupted, transfer.stateFor(owner)?.item)
        transfer.stopBatch(owner)
        transfer.pause(owner)
        yield()

        val result = checkNotNull(transfer.batchStateFor(owner))
        assertEquals(listOf(video, interrupted), attempts)
        assertEquals(listOf(video), result.outcomes.map { it.item })
        assertTrue(result.stopped)
        assertFalse(result.paused)
        assertFalse(result.running)
        assertTrue(transfer.start(owner, next) { _, _ -> CloudBackupResult.VERIFIED })
    }

    @Test fun leavingTheAccountCancelsTheBatchWithoutRepopulatingItsState() = runTest {
        val transfer = CloudManualUpload(backgroundScope)
        val attempts = mutableListOf<MediaItem>()
        val next = deviceItem(2)
        val replacement = owner.copy(uid = "another-account")
        assertTrue(transfer.startBatch(owner, listOf(video, next)) { item, _, _ ->
            attempts += item
            CompletableDeferred<CloudBackupResult>().await()
        })
        transfer.clearForOtherAccount(replacement.uid)
        yield()

        assertEquals(listOf(video), attempts)
        assertNull(transfer.batchStateFor(owner))
        assertNull(transfer.stateFor(owner))
        assertTrue(transfer.startBatch(replacement, listOf(next)) { _, _, _ -> CloudBackupResult.VERIFIED })
        assertEquals(listOf(next), transfer.batchStateFor(replacement)?.outcomes?.map { it.item })
    }

    @Test fun sharedPauseAndLossOfAccessDoNotStartSubsequentBatchWork() = runTest {
        val transfer = CloudManualUpload(backgroundScope)
        val attempts = mutableListOf<MediaItem>()
        val next = deviceItem(2)
        assertTrue(transfer.startBatch(owner, listOf(video, next)) { item, _, _ ->
            attempts += item
            CompletableDeferred<CloudBackupResult>().await()
        })
        transfer.pause(owner)
        yield()

        assertEquals(listOf(video), attempts)
        assertTrue(transfer.batchStateFor(owner)?.paused == true)
        assertFalse(transfer.batchStateFor(owner)?.stopped == true)
        assertTrue(transfer.startBatch(owner, listOf(video, next)) { item, _, _ ->
            attempts += item
            throw CloudBackupException(CloudBackupResult.TEST_ACCESS_REQUIRED)
        })
        assertEquals(listOf(video, video), attempts)
        assertEquals(listOf(CloudBackupResult.TEST_ACCESS_REQUIRED), transfer.batchStateFor(owner)?.outcomes?.map { it.result })
        assertTrue(transfer.batchStateFor(owner)?.stopped == true)
        assertFalse(transfer.batchStateFor(owner)?.running == true)
    }

    private fun deviceItem(id: Long) = video.copy(uri = "content://media/images/$id", id = id,
        displayName = "photo-$id.jpg", kind = MediaKind.PHOTO, mimeType = "image/jpeg", sizeBytes = 4096)
}
