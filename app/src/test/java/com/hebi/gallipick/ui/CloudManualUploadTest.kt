package com.hebi.gallipick.ui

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

    @Test fun changingAccountCancelsTheTransferAndNeverRunsTheVerifiedCallback() = runTest {
        val transfer = CloudManualUpload(backgroundScope)
        val started = CompletableDeferred<Unit>()
        var cancelled = false
        var verified = false
        assertTrue(transfer.start(owner, video, onVerified = { verified = true }) { _, phase ->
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
        assertFalse(verified)
    }

    @Test fun explicitlyPausingCancelsTheTransferAndLeavesTheOriginalAvailableToRetry() = runTest {
        val transfer = CloudManualUpload(backgroundScope)
        val started = CompletableDeferred<Unit>()
        var verified = false

        assertTrue(transfer.start(owner, video, onVerified = { verified = true }) { _, phase ->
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
        assertFalse(verified)
    }
}
