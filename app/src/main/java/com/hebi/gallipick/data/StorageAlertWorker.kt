package com.hebi.gallipick.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.hebi.gallipick.MainActivity
import com.hebi.gallipick.R
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val WORK_NAME = "gallipick-storage-alert"
private const val CHANNEL = "storage_space"
private const val ALERT_ID = 8001
private val alertLock = Mutex()
internal val storageAlertLimits = listOf(1, 3, 5, 10)
internal enum class StorageAlertAction { NONE, POST, RESET }

internal fun storageAlertAction(
    limitGb: Int, availableBytes: Long, allowed: Boolean, notified: Boolean,
): StorageAlertAction {
    if (!allowed || limitGb !in storageAlertLimits || availableBytes < 0) return StorageAlertAction.NONE
    val low = availableBytes < (limitGb.toLong() shl 30)
    return when {
        low && !notified -> StorageAlertAction.POST
        !low && notified -> StorageAlertAction.RESET
        else -> StorageAlertAction.NONE
    }
}

private fun alertPrefs(context: Context) = context.getSharedPreferences(WORK_NAME, Context.MODE_PRIVATE)

internal fun storageAlertLimit(context: Context): Int =
    alertPrefs(context).getInt("limit", 0).takeIf { it in storageAlertLimits } ?: 0

internal fun storageAlertsAllowed(context: Context): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return false
    return manager.areNotificationsEnabled() &&
        manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
}

/** Only called after an explicit user action. An old work ID can never use new consent. */
internal suspend fun configureStorageAlerts(context: Context, limitGb: Int): Boolean =
    withContext(Dispatchers.IO + NonCancellable) {
        alertLock.withLock {
            val store = alertPrefs(context)
            try {
                val manager = context.getSystemService(NotificationManager::class.java)
                val workManager = WorkManager.getInstance(context)
                if (limitGb == 0) {
                    val cleared = store.edit().clear().commit()
                    manager?.cancel(ALERT_ID)
                    workManager.cancelUniqueWork(WORK_NAME).result.get()
                    return@withLock cleared
                }
                if (limitGb !in storageAlertLimits || manager == null || !storageAlertsAllowed(context)) {
                    return@withLock false
                }
                manager.createNotificationChannel(
                    NotificationChannel(CHANNEL, "저장공간 부족 알림", NotificationManager.IMPORTANCE_DEFAULT),
                )
                if (!storageAlertsAllowed(context)) return@withLock false
                val work = PeriodicWorkRequestBuilder<StorageAlertWorker>(12, TimeUnit.HOURS)
                    .setInitialDelay(12, TimeUnit.HOURS)
                    .build()
                workManager.enqueueUniquePeriodicWork(
                    WORK_NAME, ExistingPeriodicWorkPolicy.CANCEL_AND_REENQUEUE, work,
                ).result.get()
                val saved = store.edit().clear().putInt("limit", limitGb).putString("work", work.id.toString()).commit()
                if (!saved) {
                    store.edit().clear().apply()
                    workManager.cancelUniqueWork(WORK_NAME)
                }
                manager.cancel(ALERT_ID)
                saved
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
    }

internal class StorageAlertWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        alertLock.withLock {
            val app = applicationContext
            val store = alertPrefs(app)
            if (store.getString("work", null) != id.toString()) return@withLock Result.success()
            val limit = storageAlertLimit(app)
            if (limit == 0 || !storageAlertsAllowed(app)) return@withLock Result.success()
            val manager = app.getSystemService(NotificationManager::class.java) ?: return@withLock Result.success()
            val free = try {
                StatFs(Environment.getDataDirectory().path).availableBytes
            } catch (_: IllegalArgumentException) {
                return@withLock Result.retry()
            }
            when (storageAlertAction(limit, free, storageAlertsAllowed(app), store.getBoolean("notified", false))) {
                StorageAlertAction.NONE -> Unit
                StorageAlertAction.RESET -> {
                    manager.cancel(ALERT_ID)
                    store.edit().putBoolean("notified", false).apply()
                }
                StorageAlertAction.POST -> {
                    val open = PendingIntent.getActivity(
                        app, ALERT_ID, Intent(app, MainActivity::class.java).addFlags(
                            Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
                        ), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    )
                    val notification = Notification.Builder(app, CHANNEL)
                        .setSmallIcon(R.drawable.ic_launcher_monochrome)
                        .setContentTitle("기기 저장공간이 부족합니다")
                        .setContentText("남은 공간이 ${limit}GB 미만입니다. 갤러리에서 정리할 파일을 확인해 보세요.")
                        .setContentIntent(open)
                        .setAutoCancel(true)
                        .setOnlyAlertOnce(true)
                        .setVisibility(Notification.VISIBILITY_PRIVATE)
                        .build()
                    ensureActive()
                    if (isStopped || !storageAlertsAllowed(app)) return@withLock Result.success()
                    try {
                        manager.notify(ALERT_ID, notification)
                        store.edit().putBoolean("notified", true).apply()
                    } catch (_: SecurityException) {
                        // The user may revoke permission between the final check and notify().
                    }
                }
            }
            Result.success()
        }
    }
}
