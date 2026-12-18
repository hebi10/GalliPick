package com.hebi.gallipick.data.cloud

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Device time of the successful overview read, tied to the returned snapshot. */
internal class CloudStorageCheck(val plan: CloudBillingPlan, val atMillis: Long)

internal data class CloudStorageRead(
    val uid: String,
    val refreshing: Boolean,
    val failure: Exception? = null,
    private val lastCheck: CloudStorageCheck? = null,
) {
    fun lastCheckFor(observation: CloudBackupAccessObservation?): CloudStorageCheck? =
        lastCheck?.takeIf {
            observation != null && observation.uid == uid && observation.storageDetailsLoaded &&
                observation.storagePlan == it.plan
        }
}

/** Shares storage reads across screens without extending the lifetime of a Play authorization. */
internal class CloudStorageUsageRequests(
    private val session: CloudAccountSession,
    private val access: CloudBackupAccessState,
    private val usageRevision: StateFlow<Long>?,
    private val scope: CoroutineScope,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val load: suspend (uid: String, detailed: Boolean) -> CloudBillingPlan?,
) {
    private data class Account(val uid: String, val generation: Long, val appSession: Long)
    private enum class Reason { OPEN, REFRESH, USAGE_CHANGED, DELETION }
    private data class CompletedRead(
        val account: Account,
        val revision: Long,
        val detailed: Boolean,
        val failed: Boolean,
        val observation: CloudBackupAccessObservation?,
    )

    val observations = access.observations
    private val currentRead = MutableStateFlow<CloudStorageRead?>(null)
    val read = currentRead.asStateFlow()
    private val readLock = Mutex()
    private var overviewAccount: Account? = null
    private var completedRead: CompletedRead? = null
    private var completedReads = 0L
    private var appSession = 0L
    private var lastDeletion: Pair<Account, Long>? = null

    init {
        scope.launch {
            session.account.map { it?.uid }.distinctUntilChanged().collect { uid ->
                access.clearForAccountChange()
                if (currentRead.value?.uid != uid) currentRead.value = null
                if (overviewAccount?.uid != uid) overviewAccount = null
                if (completedRead?.account?.uid != uid) completedRead = null
                if (lastDeletion?.first?.uid != uid) lastDeletion = null
            }
        }
        if (usageRevision != null) scope.launch {
            usageRevision.drop(1).collect { revision ->
                val account = currentAccount() ?: return@collect
                val observation = observations.value?.takeIf { it.uid == account.uid }
                if (overviewAccount == account || observation?.subscriptionStorageFor(account.uid, System.currentTimeMillis()) != null) {
                    request(account, Reason.USAGE_CHANGED, revision)
                }
            }
        }
    }

    fun endAppSession() {
        appSession++
        overviewAccount = null
        completedRead = null
        currentRead.value = null
        lastDeletion = null
    }

    fun openOverview(uid: String): Job? = requestOverview(uid, Reason.OPEN)

    fun refreshOverview(uid: String): Job? = requestOverview(uid, Reason.REFRESH)

    fun refreshAfterDeletion(uid: String, completedAtMillis: Long) {
        val account = currentAccount()?.takeIf { it.uid == uid } ?: return
        val deletion = account to completedAtMillis
        if (lastDeletion == deletion) return
        lastDeletion = deletion
        request(account, Reason.DELETION)
    }

    private fun requestOverview(uid: String, reason: Reason): Job? {
        val account = currentAccount()?.takeIf { it.uid == uid } ?: return null
        overviewAccount = account
        return request(account, reason)
    }

    private fun currentAccount(): Account? {
        val status = session.status.value
        if (status.operation != null) return null
        return session.account.value?.uid?.let { Account(it, status.generation, appSession) }
    }

    private fun request(account: Account, reason: Reason, changedRevision: Long = 0L): Job {
        val queuedAfter = completedReads
        return scope.launch {
            readLock.withLock {
                if (account != currentAccount()) return@withLock
                val previous = observations.value?.takeIf { it.uid == account.uid }
                val last = completedRead?.takeIf { it.account == account }
                val revision = usageRevision?.value ?: 0L
                val detailed = overviewAccount == account
                val waitingForRetry = last?.failed == true &&
                    (previous === last.observation || previous?.storageFailure != null)
                when (reason) {
                    Reason.OPEN -> if (last?.detailed == true && last.revision == revision &&
                        (previous?.storageDetailsLoaded == true || waitingForRetry)
                    ) return@withLock
                    Reason.REFRESH -> if (queuedAfter != completedReads && last?.detailed == true &&
                        last.revision == revision
                    ) return@withLock
                    Reason.USAGE_CHANGED -> if (last != null && last.revision >= changedRevision) return@withLock
                    Reason.DELETION -> Unit
                }

                var lastCheck = currentRead.value?.lastCheckFor(previous)?.takeIf { last != null }
                currentRead.value = CloudStorageRead(account.uid, refreshing = true, lastCheck = lastCheck)
                var failure: Exception? = null
                try {
                    val plan = load(account.uid, detailed)
                    if (account != currentAccount()) return@withLock
                    val published = observations.value
                    failure = published?.storageFailure?.takeIf { published !== previous }
                    // Play publishes its plan while holding its server lock. A billing adapter
                    // without an observer may instead return it directly.
                    if (plan != null && failure == null && (published === previous || published?.storagePlan === plan)) {
                        access.observe(account.uid, plan, storageDetails = detailed)
                        if (detailed && plan.enabled) lastCheck = CloudStorageCheck(plan, nowMillis())
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (account != currentAccount()) return@withLock
                    failure = error
                    if (observations.value === previous) access.observeReadCheckFailure(account.uid, error)
                } finally {
                    if (account == currentAccount()) {
                        completedReads++
                        completedRead = CompletedRead(account, revision, detailed, failure != null, observations.value)
                        currentRead.value = CloudStorageRead(
                            account.uid, refreshing = false, failure = failure,
                            lastCheck = lastCheck?.takeIf { it.plan == observations.value?.storagePlan },
                        )
                    }
                }
            }
        }
    }
}
