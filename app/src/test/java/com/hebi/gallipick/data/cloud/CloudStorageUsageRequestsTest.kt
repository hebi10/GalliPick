package com.hebi.gallipick.data.cloud

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CloudStorageUsageRequestsTest {
    private class AccountBackend : CloudAccountBackend {
        override val account = MutableStateFlow<CloudAccountIdentity?>(CloudAccountIdentity("owner", null, null))
        override suspend fun signIn(googleIdToken: String) = Unit
        override fun signOut() { account.value = null }
        override suspend fun clearGoogleState() = Unit
    }

    private val backend = AccountBackend()
    private val session = CloudAccountSession(backend)
    private val access = CloudBackupAccessState { backend.account.value?.uid }
    private val revision = MutableStateFlow(0L)
    private val now = System.currentTimeMillis()
    private val product = checkNotNull(productionBillingProduct("gallipick_cloud_10gb", "monthly"))
    private val plan = CloudBillingPlan(
        enabled = true, backupAvailable = true, testPurchasesOnly = false,
        products = listOf(product), activeProductId = product.productId, activeBasePlanId = product.basePlanId,
        expiresAtMs = now + 60_000L, usedBytes = 100L, quotaBytes = product.quotaBytes,
    )

    @Test fun reopeningOverviewAndRepeatingAnInFlightReadUseTheSamePlan() = runTest {
        val answer = CompletableDeferred<CloudBillingPlan>()
        val requests = mutableListOf<Boolean>()
        val storage = CloudStorageUsageRequests(session, access, revision, backgroundScope) { _, detailed ->
            requests += detailed
            answer.await()
        }
        access.observe("owner", plan)
        storage.openOverview("owner")
        storage.openOverview("owner")
        runCurrent()
        assertEquals(listOf(true), requests)
        answer.complete(plan.copy(verifiedBytes = 70L, reservedBytes = 30L, verifiedMediaCount = 2))
        runCurrent()

        access.observe("owner", plan)
        repeat(3) { storage.openOverview("owner") }
        runCurrent()
        assertEquals(listOf(true), requests)
        val snapshot = storage.observations.value
        assertEquals(70L, snapshot?.storagePlan?.verifiedBytes)
        assertEquals(100L, snapshot?.subscriptionStorageFor("owner", now)?.usedBytes)
    }

    @Test fun aNewAppSessionLoadsOverviewAgainEvenWhenTheProcessSurvives() = runTest {
        var reads = 0
        val storage = CloudStorageUsageRequests(session, access, revision, backgroundScope) { _, _ ->
            reads++
            plan
        }
        storage.openOverview("owner")
        runCurrent()
        storage.openOverview("owner")
        runCurrent()
        assertEquals(1, reads)

        storage.endAppSession()
        assertNull(storage.read.value)
        storage.openOverview("owner")
        runCurrent()
        assertEquals(2, reads)
    }

    @Test fun onlyASuccessfulDetailedReadDatesTheMatchingAccountAndPlan() = runTest {
        var serverPlan: CloudBillingPlan? = null
        val storage = CloudStorageUsageRequests(session, access, revision, backgroundScope, nowMillis = { now }) { _, _ ->
            serverPlan
        }
        access.observe("owner", plan, storageDetails = true)
        storage.openOverview("owner")
        runCurrent()
        val cached = checkNotNull(storage.observations.value)
        assertNull(storage.read.value?.lastCheckFor(cached))

        serverPlan = plan.copy()
        storage.refreshOverview("owner")
        runCurrent()
        val read = checkNotNull(storage.read.value)
        assertEquals(now, read.lastCheckFor(cached)?.atMillis)
        assertNull(read.lastCheckFor(cached.copy(uid = "other")))
        assertNull(read.lastCheckFor(cached.copy(storagePlan = plan.copy(usedBytes = 200L))))
        assertNull(read.lastCheckFor(cached.copy(storageDetailsLoaded = false)))
    }

    @Test fun aCloudMutationRefreshesOneSnapshotForHomeAndOverview() = runTest {
        var reads = 0
        var serverPlan = plan
        val storage = CloudStorageUsageRequests(session, access, revision, backgroundScope) { _, detailed ->
            assertTrue(detailed)
            reads++
            serverPlan.copy(verifiedBytes = serverPlan.usedBytes, reservedBytes = 0L)
        }
        storage.openOverview("owner")
        runCurrent()
        serverPlan = plan.copy(usedBytes = 250L)
        revision.value++
        storage.openOverview("owner")
        runCurrent()

        assertEquals(2, reads)
        val snapshot = storage.observations.value
        assertEquals(250L, snapshot?.storagePlan?.verifiedBytes)
        assertEquals(250L, snapshot?.subscriptionStorageFor("owner", now)?.usedBytes)
    }

    @Test fun aDifferentAccountCannotReceiveAnEarlierRead() = runTest {
        val initial = CompletableDeferred<CloudBillingPlan>()
        val storage = CloudStorageUsageRequests(session, access, revision, backgroundScope) { uid, _ ->
            if (uid == "owner") initial.await() else plan.copy(usedBytes = 400L)
        }
        storage.openOverview("owner")
        runCurrent()
        backend.account.value = CloudAccountIdentity("new", null, null)
        runCurrent()
        initial.complete(plan)
        storage.openOverview("new")
        runCurrent()

        val snapshot = storage.observations.value
        assertNull(snapshot?.subscriptionStorageFor("owner", now))
        assertEquals(400L, snapshot?.subscriptionStorageFor("new", now)?.usedBytes)
    }

    @Test fun aDeletionConfirmedDuringAReadCannotReuseTheOlderResponse() = runTest {
        val older = CompletableDeferred<CloudBillingPlan>()
        var reads = 0
        val storage = CloudStorageUsageRequests(session, access, revision, backgroundScope) { _, _ ->
            if (++reads == 1) older.await() else plan.copy(usedBytes = 0L, verifiedBytes = 0L, reservedBytes = 0L)
        }
        storage.openOverview("owner")
        runCurrent()
        storage.refreshAfterDeletion("owner", now)
        storage.refreshAfterDeletion("owner", now)
        older.complete(plan)
        runCurrent()

        assertEquals(2, reads)
        assertEquals(0L, storage.observations.value?.storagePlan?.usedBytes)
    }

    @Test fun aNetworkFailureKeepsTheLatestUsageUntilExplicitRefreshSucceeds() = runTest {
        var reads = 0
        var offline = false
        var clock = now
        val storage = CloudStorageUsageRequests(session, access, revision, backgroundScope, nowMillis = { clock }) { _, _ ->
            reads++
            if (offline) throw cloudBackupNetworkError(CloudBackupNetworkFailure.TIMEOUT)
            plan.copy(verifiedBytes = 100L, reservedBytes = 0L)
        }
        storage.openOverview("owner")
        runCurrent()
        clock += 10_000L
        offline = true
        storage.refreshOverview("owner")
        runCurrent()
        storage.openOverview("owner")
        runCurrent()
        assertEquals(2, reads)
        val cached = checkNotNull(storage.observations.value)
        assertEquals(now, storage.read.value?.lastCheckFor(cached)?.atMillis)
        assertEquals(100L, cached.subscriptionStorageFor("owner", now)?.usedBytes)
        assertEquals(CloudBackupNetworkFailure.TIMEOUT, (cached.storageFailure as CloudBackupException).networkFailure)

        offline = false
        storage.refreshOverview("owner")
        runCurrent()
        assertEquals(3, reads)
        assertNull(storage.observations.value?.storageFailure)
        assertEquals(now + 10_000L, storage.read.value?.lastCheckFor(storage.observations.value)?.atMillis)
    }

    @Test fun onlyAChangedStoragePlanInvalidatesCachedDetails() {
        access.observe("owner", plan.copy(verifiedBytes = 50L, reservedBytes = 50L), storageDetails = true)
        access.observe("owner", plan.copy(cloudCheckoutAllowed = true))
        assertTrue(checkNotNull(access.observations.value).storageDetailsLoaded)
        access.observe("owner", plan.copy(usedBytes = 150L))
        val updated = checkNotNull(access.observations.value)
        assertFalse(updated.storageDetailsLoaded)
        assertNull(updated.storagePlan?.verifiedBytes)
    }
}
