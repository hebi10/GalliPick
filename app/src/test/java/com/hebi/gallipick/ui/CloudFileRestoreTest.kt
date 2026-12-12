package com.hebi.gallipick.ui

import com.hebi.gallipick.data.cloud.CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES
import com.hebi.gallipick.data.cloud.CloudBackupException
import com.hebi.gallipick.data.cloud.CloudBackupResult
import com.hebi.gallipick.data.cloud.validVaultPassword
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudFileRestoreTest {
    @Test fun closingTheDetailDoesNotEndOrRestartTheOwnersTransfer() = runTest {
        val restore = CloudFileRestore(backgroundScope)
        val finish = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        restore.start("owner", "one") {
            started.complete(Unit)
            finish.await()
        }
        started.await()
        restore.clearForOtherAccount("owner")
        restore.start("owner", "two") { error("duplicate transfer") }
        assertEquals("one", restore.state?.uploadId)
        assertNull(restore.consumeResult("owner"))
        finish.complete(Unit)
        yield()
        assertNull(restore.consumeResult("other"))
        assertTrue(restore.consumeResult("owner")?.saved == true)
        assertNull(restore.consumeResult("owner"))
    }

    @Test fun changingAccountCancelsTransferAndHidesThePreviousResult() = runTest {
        val restore = CloudFileRestore(backgroundScope)
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        restore.start("owner", "one") {
            started.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                cancelled.complete(Unit)
            }
        }
        started.await()
        restore.clearForOtherAccount("other")
        cancelled.await()
        assertNull(restore.state)
        assertNull(restore.consumeResult("owner"))
        restore.start("other", "two") { throw CloudBackupException(CloudBackupResult.INTEGRITY_ERROR) }
        yield()
        val result = checkNotNull(restore.consumeResult("other"))
        assertFalse(result.saved)
        assertTrue(result.message.orEmpty().contains("해시"))
        restore.clearForOtherAccount(null)
        assertNull(restore.state)
    }

    @Test fun vaultPreviewLimitAndPasswordMatchServerBoundaries() {
        assertNull(vaultPreviewRestriction(CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES))
        assertNotNull(vaultPreviewRestriction(CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES + 1L))
        assertFalse(validVaultPassword("가".repeat(7)))
        assertFalse(validVaultPassword("😀".repeat(7)))
        assertTrue(validVaultPassword("😀".repeat(64)))
        assertFalse(validVaultPassword("😀".repeat(65)))
        assertTrue(validVaultPassword("가".repeat(85) + "a"))
        assertFalse(validVaultPassword("가".repeat(86)))
    }
}
