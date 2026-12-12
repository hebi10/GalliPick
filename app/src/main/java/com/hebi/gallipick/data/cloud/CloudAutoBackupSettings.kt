package com.hebi.gallipick.data.cloud

import android.content.Context
import android.content.SharedPreferences
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class CloudAutoBackupStatus {
    WAITING, CONTINUING, VERIFIED, NO_NEW_FILES, SKIPPED_FILES, PERMISSION_REQUIRED, WIFI_AND_CHARGING_REQUIRED,
    CLOUD_UNAVAILABLE, QUOTA_REACHED, RATE_LIMITED, RETRY_SCHEDULED, ERROR,
}

internal data class CloudAutoBackupSchedule(
    val consent: CloudAutoBackupConsent,
    val verifiedCount: Int,
    val skippedCount: Int,
    val pendingCount: Int?,
    val status: CloudAutoBackupStatus,
)

internal class CloudAutoBackupSettings(context: Context) {
    private val appContext = context.applicationContext
    private val store = appContext.getSharedPreferences("cloud-auto-backup", Context.MODE_PRIVATE)
    private val history: CloudAutoBackupHistory
        get() = synchronized(historyLock) {
            historyDatabase ?: CloudAutoBackupHistory(appContext).also { historyDatabase = it }
        }

    fun current(): CloudAutoBackupSchedule? = synchronized(lock) {
        val owner = store.getString("owner", null) ?: return null
        val lease = store.getString(LEASE, null) ?: return null
        val volume = store.getString("volume", null) ?: return null
        val path = store.getString("folder", null) ?: return null
        val folder = CloudAutoBackupFolder(volume, path).takeIf { it.isValid } ?: return null
        CloudAutoBackupSchedule(
            CloudAutoBackupConsent(owner, lease, folder),
            store.getInt(VERIFIED_COUNT, store.getStringSet(LEGACY_VERIFIED, null)?.size ?: 0),
            store.getInt(SKIPPED_COUNT, store.getStringSet(LEGACY_SKIPPED, null)?.size ?: 0),
            store.getInt(PENDING_COUNT, -1).takeIf { it >= 0 },
            CloudAutoBackupStatus.entries.firstOrNull { it.name == store.getString("status", null) }
                ?: CloudAutoBackupStatus.WAITING,
        )
    }

    fun observe(uid: String, namespace: CloudBackupNamespace): Flow<CloudAutoBackupSchedule?> = callbackFlow {
        val owner = autoBackupOwnerKey(uid, namespace)
        fun publish() {
            trySend(current()?.takeIf { it.consent.ownerKey == owner })
        }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> publish() }
        store.registerOnSharedPreferenceChangeListener(listener)
        publish()
        awaitClose { store.unregisterOnSharedPreferenceChangeListener(listener) }
    }.distinctUntilChanged()

    suspend fun enable(
        uid: String,
        folder: CloudAutoBackupFolder,
        namespace: CloudBackupNamespace,
        isStillAllowed: () -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        editMutex.withLock {
            if (!folder.isValid || !isStillAllowed()) return@withLock false
            val consent = CloudAutoBackupConsent(autoBackupOwnerKey(uid, namespace), UUID.randomUUID().toString(), folder)
            val previous = current()?.consent
            val work = periodicRequest(consent)
            ensureActive()
            // Finish recording consent once WorkManager begins replacing the old schedule.
            withContext(NonCancellable) {
                try {
                    val workManager = WorkManager.getInstance(appContext)
                    workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, work)
                        .result.get()
                    val saved = synchronized(lock) {
                        store.edit().clear().putString("owner", consent.ownerKey).putString(LEASE, consent.lease)
                            .putString("volume", folder.volume).putString("folder", folder.relativePath)
                            .putInt(SCHEDULE_VERSION, CURRENT_SCHEDULE_VERSION).commit()
                    }
                    if (!saved) {
                        clear(consent)
                        workManager.cancelUniqueWork(WORK_NAME)
                    } else if (previous != null) {
                        forgetHistory(previous)
                    }
                    saved
                } catch (exception: CancellationException) {
                    throw exception
                } catch (_: Exception) {
                    false
                }
            }
        }
    }

    suspend fun disable(uid: String, namespace: CloudBackupNamespace): Boolean = withContext(Dispatchers.IO) {
        editMutex.withLock {
            val consent = current()?.consent?.takeIf { it.ownerKey == autoBackupOwnerKey(uid, namespace) }
                ?: return@withLock true
            val cleared = clear(consent)
            // Consent removal stops a running job even if a WorkManager cancellation cannot be written.
            WorkManager.getInstance(appContext).cancelUniqueWork(WORK_NAME)
            if (cleared) forgetHistory(consent)
            cleared
        }
    }

    suspend fun updateExistingSchedule(consent: CloudAutoBackupConsent): Boolean = withContext(Dispatchers.IO) {
        editMutex.withLock {
            if (!matches(consent)) return@withLock false
            if (store.getInt(SCHEDULE_VERSION, 0) == CURRENT_SCHEDULE_VERSION) return@withLock true
            // UPDATE keeps the existing work ID and leaves a running job alone.
            WorkManager.getInstance(appContext)
                .enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, periodicRequest(consent))
                .result.get()
            synchronized(lock) {
                matches(consent) && store.edit().putInt(SCHEDULE_VERSION, CURRENT_SCHEDULE_VERSION).commit()
            }
        }
    }

    private fun periodicRequest(consent: CloudAutoBackupConsent) =
        PeriodicWorkRequestBuilder<CloudAutoBackupWorker>(AUTO_BACKUP_INTERVAL_MINUTES, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED)
                .setRequiresCharging(true).build())
            .setInitialDelay(30, TimeUnit.SECONDS)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
            .setInputData(workDataOf(LEASE to consent.lease))
            .build()

    private fun clear(consent: CloudAutoBackupConsent): Boolean = synchronized(lock) {
        if (current()?.consent != consent) true else store.edit().clear().commit()
    }

    fun matches(consent: CloudAutoBackupConsent): Boolean = synchronized(lock) {
        consent.lease == store.getString(LEASE, null) && consent.ownerKey == store.getString("owner", null)
    }

    fun status(consent: CloudAutoBackupConsent, status: CloudAutoBackupStatus, pendingCount: Int? = null) =
        synchronized(lock) {
            if (matches(consent)) {
                store.edit().putString("status", status.name).apply {
                    if (pendingCount != null) putInt(PENDING_COUNT, pendingCount)
                }.apply()
            }
        }

    fun processedHistory(consent: CloudAutoBackupConsent): CloudAutoBackupHistorySnapshot? = synchronized(historyLock) {
        val (verified, skipped) = synchronized(lock) {
            if (!matches(consent)) return null
            store.getStringSet(LEGACY_VERIFIED, null).orEmpty().toSet() to
                store.getStringSet(LEGACY_SKIPPED, null).orEmpty().toSet()
        }
        history.importLegacy(consent.lease, verified, skipped)
        val snapshot = history.snapshot(consent.lease)
        synchronized(lock) {
            if (!matches(consent)) return null
            store.edit().remove(LEGACY_VERIFIED).remove(LEGACY_SKIPPED)
                .putInt(VERIFIED_COUNT, snapshot.verifiedCount).putInt(SKIPPED_COUNT, snapshot.skippedCount).apply()
        }
        snapshot
    }

    fun confirmManual(consent: CloudAutoBackupConsent, version: String) = synchronized(historyLock) {
        if (!matches(consent)) return@synchronized
        history.confirmManual(consent.lease, version)
        processedHistory(consent)
        Unit
    }

    fun record(
        consent: CloudAutoBackupConsent,
        version: String,
        issue: CloudAutoBackupIssue?,
        pendingCount: Int,
    ): Boolean = synchronized(historyLock) {
        if (!matches(consent)) return false
        val added = history.record(consent.lease, version, verified = issue == null, reason = issue)
        synchronized(lock) {
            if (!matches(consent)) return false
            store.edit().putInt(PENDING_COUNT, pendingCount).apply {
                if (added) {
                    val key = if (issue == null) VERIFIED_COUNT else SKIPPED_COUNT
                    putInt(key, store.getInt(key, 0) + 1)
                }
            }.apply()
        }
        true
    }

    private fun forgetHistory(consent: CloudAutoBackupConsent) = synchronized(historyLock) {
        runCatching { history.forget(consent.lease) }
    }

    companion object {
        const val LEASE = "cloud-auto-backup-lease"
        private const val WORK_NAME = "gallipick-cloud-auto-backup"
        private const val SCHEDULE_VERSION = "schedule-version"
        private const val CURRENT_SCHEDULE_VERSION = 2
        private const val LEGACY_VERIFIED = "verified"
        private const val LEGACY_SKIPPED = "skipped"
        private const val VERIFIED_COUNT = "verified-count"
        private const val SKIPPED_COUNT = "skipped-count"
        private const val PENDING_COUNT = "pending-count"
        private val lock = Any()
        private val historyLock = Any()
        private var historyDatabase: CloudAutoBackupHistory? = null
        private val editMutex = Mutex()
    }
}
