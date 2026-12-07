package com.hebi.gallipick.data.cloud

import com.hebi.gallipick.ui.requestCloudExitWithStatusRecovery
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudAccountExitPolicyTest {
    @Test
    fun deletionRequestIsNotReportedAsCompleted() {
        val state = CloudExitSnapshot(CloudExitState.REQUESTED, CloudExitScope.ACCOUNT)
        assertTrue(state.deletionPending)
        assertTrue(state.accountRemovalPending)
        assertFalse(CloudExitSnapshot(CloudExitState.NONE).deletionPending)
    }

    @Test
    fun cloudOnlyCompletionDoesNotRemoveTheAccount() {
        val completed = CloudExitSnapshot(CloudExitState.COMPLETED, CloudExitScope.CLOUD)
        val resumed = CloudExitSnapshot(CloudExitState.RESUMED, CloudExitScope.CLOUD)
        assertFalse(completed.deletionPending)
        assertFalse(completed.accountRemovalPending)
        assertFalse(resumed.accountRemovalPending)
        assertFalse(resumed.deletionPending)
    }

    @Test
    fun aCompletedFullAccountExitIsStillTerminal() {
        val done = CloudExitSnapshot(CloudExitState.COMPLETED, CloudExitScope.ACCOUNT)
        assertFalse(done.deletionPending)
        assertTrue(done.accountRemovalPending)
    }

    @Test
    fun aSuccessfulRequestDoesNotReadStatusAgain() = runTest {
        val accepted = CloudExitSnapshot(CloudExitState.REQUESTED, CloudExitScope.ACCOUNT)
        val result = requestCloudExitWithStatusRecovery(
            scope = CloudExitScope.ACCOUNT,
            request = { accepted },
            status = { error("A successful request must not repeat network work.") },
        )
        assertEquals(accepted, result)
    }

    @Test
    fun aLostResponseUsesTheAlreadyAcceptedRequestWithoutResubmitting() = runTest {
        val accepted = CloudExitSnapshot(CloudExitState.RUNNING, CloudExitScope.ACCOUNT)
        var submissions = 0
        val result = requestCloudExitWithStatusRecovery(
            scope = CloudExitScope.ACCOUNT,
            request = { submissions++; error("Response was lost after submission.") },
            status = { accepted },
        )
        assertEquals(accepted, result)
        assertEquals(1, submissions)
    }

    @Test
    fun unreadableServerStatusPreservesTheFailureForTheEmailFallback() = runTest {
        val original = IllegalStateException("Submission is unavailable.")
        val failure = runCatching {
            requestCloudExitWithStatusRecovery(
                scope = CloudExitScope.ACCOUNT,
                request = { throw original },
                status = { error("The status endpoint is unavailable.") },
            )
        }.exceptionOrNull()
        assertSame(original, failure)
    }

    @Test
    fun noPendingServerRequestPreservesTheFailureForTheEmailFallback() = runTest {
        val original = IllegalStateException("Submission was refused.")
        val failure = runCatching {
            requestCloudExitWithStatusRecovery(
                scope = CloudExitScope.ACCOUNT,
                request = { throw original },
                status = { CloudExitSnapshot(CloudExitState.NONE) },
            )
        }.exceptionOrNull()
        assertSame(original, failure)
    }

    @Test
    fun cancellingGoogleReauthenticationDoesNotQueryOrSubmitAnotherRequest() = runTest {
        val cancelled = CloudAccountFailure(CloudAccountNotice.CANCELLED)
        var statusChecked = false
        val failure = runCatching {
            requestCloudExitWithStatusRecovery(
                scope = CloudExitScope.ACCOUNT,
                request = { throw cancelled },
                status = { statusChecked = true; CloudExitSnapshot(CloudExitState.NONE) },
            )
        }.exceptionOrNull()
        assertSame(cancelled, failure)
        assertFalse(statusChecked)
    }

    @Test
    fun coroutineCancellationIsPropagatedBeforeReadingStatus() = runTest {
        val cancelled = CancellationException("The screen was closed.")
        var statusChecked = false
        val failure = runCatching {
            requestCloudExitWithStatusRecovery(
                scope = CloudExitScope.ACCOUNT,
                request = { throw cancelled },
                status = { statusChecked = true; CloudExitSnapshot(CloudExitState.NONE) },
            )
        }.exceptionOrNull()
        assertSame(cancelled, failure)
        assertFalse(statusChecked)
    }

    @Test
    fun aCompletedCloudRequestIsRecoveredOnlyForTheSameScope() = runTest {
        val completed = CloudExitSnapshot(CloudExitState.COMPLETED, CloudExitScope.CLOUD)
        val serverFailure = IllegalStateException("Response was lost after submission.")
        val cloudResult = requestCloudExitWithStatusRecovery(
            scope = CloudExitScope.CLOUD,
            request = { throw serverFailure },
            status = { completed },
        )
        val accountFailure = runCatching {
            requestCloudExitWithStatusRecovery(
                scope = CloudExitScope.ACCOUNT,
                request = { throw serverFailure },
                status = { completed },
            )
        }.exceptionOrNull()
        assertEquals(completed, cloudResult)
        assertSame(serverFailure, accountFailure)
    }
}
