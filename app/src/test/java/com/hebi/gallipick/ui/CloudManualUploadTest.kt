package com.hebi.gallipick.ui

import com.hebi.gallipick.data.cloud.CloudBackupException
import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.data.cloud.CloudBackupPhase
import com.hebi.gallipick.data.cloud.CloudBackupResult
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

    @Test fun rateLimitedUnlockReportsWaitingInsteadOfAConnectionFailure() {
        val retry = 1_800_000_000_000L
        val limited = CloudBackupException(CloudBackupResult.RATE_LIMITED, retryAtMs = retry)
        assertEquals(cloudRequestLimitMessage(retry), vaultUnlockMessage(limited, setup = false))
        val legacy = CloudBackupException(CloudBackupResult.RATE_LIMITED)
        assertEquals(cloudRequestLimitMessage(null), vaultUnlockMessage(legacy, setup = true))
    }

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

    @Test fun singleUploadKeepsTheRetryDeadlineWithoutOfferingToRemoveTheDeviceCopy() = runTest {
        val transfer = CloudManualUpload(backgroundScope)
        assertTrue(transfer.start(owner, video, removeDeviceCopyAfterVerification = true) { _, _ ->
            throw CloudBackupException(CloudBackupResult.RATE_LIMITED, retryAtMs = 1_800_003_600_000L)
        })
        assertEquals(CloudBackupResult.RATE_LIMITED, transfer.stateFor(owner)?.result)
        assertEquals(1_800_003_600_000L, transfer.stateFor(owner)?.retryAtMs)
        assertNull(transfer.stateFor(owner)?.phase)
        assertNull(transfer.pendingDeviceCopyReview)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun limitedBatchWaitsForTheNextWindowAndResumesAtTheSameOriginal() = runTest {
        val transfer = CloudManualUpload(backgroundScope) { testScheduler.currentTime }
        val second = deviceItem(2)
        val third = deviceItem(3)
        val attempts = mutableListOf<MediaItem>()
        assertTrue(transfer.startBatch(owner, listOf(video, second, third)) { item, _, _ ->
            attempts += item
            if (attempts.size == 2) throw CloudBackupException(CloudBackupResult.RATE_LIMITED, retryAtMs = 60_000L)
            CloudBackupResult.VERIFIED
        })
        val batch = checkNotNull(transfer.batchStateFor(owner))
        assertTrue(batch.running)
        assertTrue(batch.limit?.autoResume == true)
        assertEquals(second, batch.current?.item)
        assertEquals(listOf(video), batch.outcomes.map { it.item })
        assertFalse(transfer.start(owner, third) { _, _ -> CloudBackupResult.VERIFIED })
        testScheduler.advanceTimeBy(60_000L)
        assertEquals(listOf(video, second), attempts)
        testScheduler.runCurrent()
        assertEquals(listOf(video, second, second, third), attempts)
        assertEquals(listOf(video, second, third), batch.outcomes.map { it.item })
        assertNull(batch.limit)
        assertFalse(batch.running)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun manualResumeCannotBypassTheDeadline() = runTest {
        val transfer = CloudManualUpload(backgroundScope) { testScheduler.currentTime }
        var attempts = 0
        assertTrue(transfer.startBatch(owner, listOf(video)) { _, _, _ ->
            attempts++
            if (attempts == 1) throw CloudBackupException(CloudBackupResult.RATE_LIMITED, retryAtMs = 5000L)
            CloudBackupResult.VERIFIED
        })
        val batch = checkNotNull(transfer.batchStateFor(owner))
        val limit = checkNotNull(batch.limit)
        limit.disableAutoResume()
        assertFalse(limit.ready)
        limit.resume()
        testScheduler.advanceTimeBy(6000L)
        assertTrue(limit.ready)
        assertEquals(1, attempts)
        limit.resume()
        testScheduler.runCurrent()
        assertEquals(2, attempts)
        assertFalse(batch.running)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun repeatedLimitAndLegacyResponsesWaitForAnExplicitRetry() = runTest {
        val transfer = CloudManualUpload(backgroundScope) { testScheduler.currentTime }
        var attempts = 0
        assertTrue(transfer.startBatch(owner, listOf(video)) { _, _, _ ->
            when (++attempts) {
                1, 2 -> throw CloudBackupException(CloudBackupResult.RATE_LIMITED, retryAtMs = attempts * 1000L)
                3 -> CloudBackupResult.RATE_LIMITED
                else -> CloudBackupResult.VERIFIED
            }
        })
        val batch = checkNotNull(transfer.batchStateFor(owner))
        testScheduler.advanceTimeBy(30_000L)
        assertEquals(2, attempts)
        assertEquals(0, batch.completed)
        val limit = checkNotNull(batch.limit)
        assertFalse(limit.autoResume)
        limit.resume()
        limit.resume()
        testScheduler.runCurrent()
        assertEquals(3, attempts)
        val legacy = checkNotNull(batch.limit)
        assertFalse(legacy.autoResume)
        assertNull(legacy.retryAtMs)
        legacy.resume()
        testScheduler.runCurrent()
        assertEquals(4, attempts)
        assertEquals(CloudBackupResult.VERIFIED, batch.outcomes.single().result)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun stopOrLogoutCancelsTheScheduledRetry() = runTest {
        for (logout in listOf(true, false)) {
            val transfer = CloudManualUpload(backgroundScope) { testScheduler.currentTime }
            var attempts = 0
            assertTrue(transfer.startBatch(owner, listOf(video, deviceItem(2))) { _, _, _ ->
                attempts++
                throw CloudBackupException(CloudBackupResult.RATE_LIMITED, retryAtMs = testScheduler.currentTime + 1000L)
            })
            val batch = checkNotNull(transfer.batchStateFor(owner))
            assertTrue(batch.limit?.autoResume == true)
            if (logout) transfer.clearForOtherAccount(null) else transfer.stopBatch(owner)
            testScheduler.advanceTimeBy(2000L)
            assertEquals(1, attempts)
            assertFalse(batch.running)
            assertNull(batch.limit)
            if (logout) assertNull(transfer.batchStateFor(owner)) else assertTrue(batch.stopped)
        }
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
