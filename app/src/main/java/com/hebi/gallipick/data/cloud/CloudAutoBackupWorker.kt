package com.hebi.gallipick.data.cloud

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.hebi.gallipick.GalliPickApplication
import com.hebi.gallipick.data.MediaStoreReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal class CloudAutoBackupWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = coroutineScope {
        val startDeadline = SystemClock.elapsedRealtime() + AUTO_BACKUP_START_WINDOW_MILLIS
        val app = applicationContext as? GalliPickApplication ?: return@coroutineScope Result.success()
        val connection = app.cloudAccount ?: return@coroutineScope Result.success()
        val expectedUid = connection.session.account.value?.uid ?: return@coroutineScope Result.success()
        val settings = CloudAutoBackupSettings(app)
        val consent = settings.current()?.consent ?: return@coroutineScope Result.success()
        val lease = inputData.getString(CloudAutoBackupSettings.LEASE) ?: return@coroutineScope Result.success()
        if (consent.lease != lease) return@coroutineScope Result.success()
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val wifiNetwork = connectivity?.activeNetwork

        fun requireTransferNetwork(): Network {
            if (!settings.matches(consent) || connection.session.account.value?.uid != expectedUid) {
                throw CancellationException()
            }
            if (!hasFullAutoBackupPermission(app)) throw BackupPaused(CloudAutoBackupStatus.PERMISSION_REQUIRED)
            if (wifiNetwork == null || connectivity?.isValidatedUnmeteredWifi(wifiNetwork) != true ||
                app.getSystemService(BatteryManager::class.java)?.isCharging != true
            ) {
                throw BackupPaused(CloudAutoBackupStatus.WIFI_AND_CHARGING_REQUIRED)
            }
            return wifiNetwork
        }

        val work = async(Dispatchers.IO) {
            try {
                if (!settings.updateExistingSchedule(consent)) return@async Result.success()
                requireTransferNetwork()
                if (connection.usesProductionBackupPlan) {
                    try {
                        connection.refreshBackupAccess(expectedUid)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        return@async retryOrStop(settings, consent)
                    }
                }
                val backup = connection.backup
                    ?: return@async finish(settings, consent, CloudAutoBackupStatus.CLOUD_UNAVAILABLE)
                val access = backup.accessFor(expectedUid)
                    ?: return@async finish(settings, consent, CloudAutoBackupStatus.CLOUD_UNAVAILABLE)
                if (!consent.permits(expectedUid, lease, access.namespace)) return@async Result.success()
                if (!access.allowsUpload(System.currentTimeMillis())) {
                    val status = if (access.lastKnownRemainingBytes == 0L) CloudAutoBackupStatus.QUOTA_REACHED
                        else CloudAutoBackupStatus.CLOUD_UNAVAILABLE
                    return@async finish(settings, consent, status)
                }
                runScheduledBackup(settings, consent, backup, expectedUid, startDeadline) {
                    if (backup.accessFor(expectedUid)?.namespace != access.namespace) throw CancellationException()
                    requireTransferNetwork()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                finish(settings, consent, CloudAutoBackupStatus.ERROR)
            }
        }
        val guard = launch {
            while (work.isActive) {
                try {
                    requireTransferNetwork()
                } catch (error: CancellationException) {
                    work.cancel(error)
                    return@launch
                }
                delay(500)
            }
        }
        try {
            work.await()
        } catch (error: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (error is BackupPaused) {
                settings.status(consent, error.status)
                if (error.status == CloudAutoBackupStatus.WIFI_AND_CHARGING_REQUIRED && runAttemptCount < 2) {
                    Result.retry()
                } else Result.success()
            } else Result.success()
        } finally {
            guard.cancel()
        }
    }

    private suspend fun runScheduledBackup(
        settings: CloudAutoBackupSettings,
        consent: CloudAutoBackupConsent,
        backup: CloudBackup,
        uid: String,
        startDeadline: Long,
        requireTransferNetwork: () -> Network,
    ): Result {
        val history = settings.processedHistory(consent) ?: return Result.success()
        val reader = MediaStoreReader(applicationContext)
        val items = reader.load().items
        val access = backup.accessFor(uid) ?: return finish(settings, consent, CloudAutoBackupStatus.CLOUD_UNAVAILABLE)
        val operation = currentCoroutineContext()
        val batch = cloudAutoBackupBatch(
            consent.folder, items, history.versions, access.maximumOriginalBytes, history.skipped,
        ) {
            operation.ensureActive()
        }
        if (batch.items.isEmpty()) {
            val status = if (batch.excluded.isEmpty()) CloudAutoBackupStatus.NO_NEW_FILES
                else CloudAutoBackupStatus.SKIPPED_FILES
            settings.status(consent, status, pendingCount = 0)
            return Result.success()
        }
        var pending = batch.pendingCount
        settings.status(consent, CloudAutoBackupStatus.CONTINUING, pendingCount = pending)
        requireTransferNetwork()

        // The development worker still probes compatibility with the existing pilot.
        if (access.namespace == CloudBackupNamespace.DEVELOPMENT) {
            try {
                backup.listOriginals(uid)
            } catch (error: CancellationException) {
                throw error
            } catch (error: CloudBackupException) {
                return when (error.result) {
                    CloudBackupResult.ACCOUNT_CHANGED -> Result.success()
                    CloudBackupResult.NETWORK_ERROR -> retryOrStop(settings, consent)
                    CloudBackupResult.RATE_LIMITED -> waitForRequestLimit(settings, consent)
                    CloudBackupResult.QUOTA_REACHED -> finish(settings, consent, CloudAutoBackupStatus.QUOTA_REACHED)
                    else -> finish(settings, consent, CloudAutoBackupStatus.CLOUD_UNAVAILABLE)
                }
            } catch (_: Exception) {
                return finish(settings, consent, CloudAutoBackupStatus.CLOUD_UNAVAILABLE)
            }
        }

        var hasExclusions = batch.excluded.isNotEmpty()
        for (candidate in batch.items) {
            val result = retryCloudAutoBackupRead({ SystemClock.elapsedRealtime() < startDeadline }) {
                val wifiNetwork = requireTransferNetwork()
                val current = reader.current(candidate.uri)
                if (current != null && matchesCloudBackupOriginal(candidate, current, consent.folder)) {
                    backup.upload(current, uid, CloudAutoBackupTransfer(consent.folder, wifiNetwork)) {
                        requireTransferNetwork()
                    }
                } else CloudBackupResult.ORIGINAL_UNAVAILABLE
            } ?: break
            when (result) {
                CloudBackupResult.VERIFIED, CloudBackupResult.ORIGINAL_UNAVAILABLE, CloudBackupResult.UNSUPPORTED_MEDIA -> {
                    requireTransferNetwork()
                    val issue = when (result) {
                        CloudBackupResult.ORIGINAL_UNAVAILABLE -> CloudAutoBackupIssue.READ_FAILED
                        CloudBackupResult.UNSUPPORTED_MEDIA -> CloudAutoBackupIssue.UNSUPPORTED
                        else -> null
                    }
                    pending--
                    if (!settings.record(consent, cloudAutoBackupVersion(candidate), issue, pending)) {
                        return Result.success()
                    }
                    if (issue != null) hasExclusions = true
                }
                CloudBackupResult.ACCOUNT_CHANGED -> return Result.success()
                CloudBackupResult.RATE_LIMITED -> return waitForRequestLimit(settings, consent)
                CloudBackupResult.QUOTA_REACHED -> return finish(settings, consent, CloudAutoBackupStatus.QUOTA_REACHED)
                CloudBackupResult.TEST_ACCESS_REQUIRED -> return finish(settings, consent, CloudAutoBackupStatus.CLOUD_UNAVAILABLE)
                CloudBackupResult.NETWORK_ERROR, CloudBackupResult.FAILED -> return retryOrStop(settings, consent)
                else -> return finish(settings, consent, CloudAutoBackupStatus.ERROR)
            }
        }
        val status = when {
            pending > 0 -> CloudAutoBackupStatus.CONTINUING
            hasExclusions -> CloudAutoBackupStatus.SKIPPED_FILES
            else -> CloudAutoBackupStatus.VERIFIED
        }
        return finish(settings, consent, status)
    }

    private fun waitForRequestLimit(settings: CloudAutoBackupSettings, consent: CloudAutoBackupConsent): Result {
        settings.status(consent, CloudAutoBackupStatus.RATE_LIMITED)
        // Keep the original pending. Periodic work continues after the bounded backoff.
        return if (runAttemptCount < 2) Result.retry() else Result.success()
    }

    private fun retryOrStop(settings: CloudAutoBackupSettings, consent: CloudAutoBackupConsent): Result {
        if (runAttemptCount >= 2) return finish(settings, consent, CloudAutoBackupStatus.ERROR)
        settings.status(consent, CloudAutoBackupStatus.RETRY_SCHEDULED)
        return Result.retry()
    }

    private fun finish(
        settings: CloudAutoBackupSettings,
        consent: CloudAutoBackupConsent,
        status: CloudAutoBackupStatus,
    ): Result {
        settings.status(consent, status)
        return Result.success()
    }

    private class BackupPaused(val status: CloudAutoBackupStatus) : CancellationException()
}

internal fun hasFullAutoBackupPermission(context: Context): Boolean {
    fun granted(permission: String) =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    val media = if (Build.VERSION.SDK_INT >= 33) {
        granted(Manifest.permission.READ_MEDIA_IMAGES) && granted(Manifest.permission.READ_MEDIA_VIDEO)
    } else granted(Manifest.permission.READ_EXTERNAL_STORAGE)
    return media && granted(Manifest.permission.ACCESS_MEDIA_LOCATION)
}

private fun ConnectivityManager.isValidatedUnmeteredWifi(network: Network): Boolean {
    if (activeNetwork != network) return false
    val capabilities = getNetworkCapabilities(network) ?: return false
    return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
