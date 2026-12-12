package com.hebi.gallipick.data.cloud

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.storage.StorageManager
import android.provider.MediaStore
import androidx.core.content.edit
import androidx.core.net.toUri
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class CloudRestoreDestination {
    GALLERY, DOWNLOADS;

    fun relativePath(item: CloudOriginal): String {
        val directory = when {
            this == DOWNLOADS -> Environment.DIRECTORY_DOWNLOADS
            item.mimeType.startsWith("video/") -> Environment.DIRECTORY_MOVIES
            else -> Environment.DIRECTORY_PICTURES
        }
        return "$directory/GalliPick/"
    }
}

internal class CloudRestoreStore(private val context: Context) {
    private val resolver = context.contentResolver
    private val journal = context.getSharedPreferences("cloud_restore", Context.MODE_PRIVATE)

    suspend fun recoverIncomplete() = withContext(Dispatchers.IO) {
        saveMutex.withLock {
            try {
                discardPreviousPending()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A locked or unavailable volume can be retried before the next restore.
            }
        }
    }

    suspend fun save(
        item: CloudOriginal,
        destination: CloudRestoreDestination,
        checkAccount: () -> Unit,
        writeVerified: suspend (OutputStream) -> Unit,
    ): Uri = saveMutex.withLock {
        withContext(Dispatchers.IO) {
            val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
            val collection = when {
                destination == CloudRestoreDestination.DOWNLOADS -> MediaStore.Downloads.getContentUri(volume)
                item.mimeType.startsWith("video/") -> MediaStore.Video.Media.getContentUri(volume)
                else -> MediaStore.Images.Media.getContentUri(volume)
            }
            var pending: Uri? = null
            var published = false
            try {
                checkAccount()
                discardPreviousPending()
                val storage = context.getSystemService(StorageManager::class.java)
                if (storage == null || storage.getAllocatableBytes(StorageManager.UUID_DEFAULT) < item.sizeBytes) {
                    failBackup(CloudBackupResult.DEVICE_STORAGE_ERROR)
                }
                checkAccount()
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, item.displayName)
                    put(MediaStore.MediaColumns.MIME_TYPE, item.mimeType)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, destination.relativePath(item))
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(collection, values) ?: failBackup(CloudBackupResult.DEVICE_STORAGE_ERROR)
                pending = uri
                if (!journal.edit().putString(PENDING_URI, uri.toString()).commit()) {
                    failBackup(CloudBackupResult.DEVICE_STORAGE_ERROR)
                }
                val descriptor = resolver.openFileDescriptor(uri, "w") ?: failBackup(CloudBackupResult.DEVICE_STORAGE_ERROR)
                ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
                    writeVerified(output)
                    output.fd.sync()
                }
                checkAccount()
                val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                if (resolver.update(uri, publish, null, null) != 1) failBackup(CloudBackupResult.DEVICE_STORAGE_ERROR)
                published = true
                journal.edit { remove(PENDING_URI) }
                uri
            } catch (_: IOException) {
                failBackup(CloudBackupResult.DEVICE_STORAGE_ERROR)
            } catch (_: SecurityException) {
                failBackup(CloudBackupResult.DEVICE_STORAGE_ERROR)
            } finally {
                if (pending != null && !published) {
                    // Retain the journal for retry if MediaStore is temporarily unavailable.
                    runCatching { deleteIfPending(pending) }.onSuccess { journal.edit { remove(PENDING_URI) } }
                }
            }
        }
    }

    private fun discardPreviousPending() {
        val value = journal.getString(PENDING_URI, null) ?: return
        deleteIfPending(value.toUri())
        // Finish cleanup before recording the next pending copy.
        journal.edit(commit = true) { remove(PENDING_URI) }
    }

    private fun deleteIfPending(uri: Uri) {
        val column = MediaStore.MediaColumns.IS_PENDING
        val fields = arrayOf(column, MediaStore.MediaColumns.OWNER_PACKAGE_NAME)
        val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }
        val isPending = resolver.query(uri, fields, args, null)?.use { cursor ->
            cursor.moveToFirst() && cursor.getInt(0) == 1 && cursor.getString(1) == context.packageName
        } ?: failBackup(CloudBackupResult.DEVICE_STORAGE_ERROR)
        if (isPending && resolver.delete(uri, "$column = ?", arrayOf("1")) != 1) {
            failBackup(CloudBackupResult.DEVICE_STORAGE_ERROR)
        }
    }

    private companion object {
        // Ordinary and authenticated vault downloads share one recovery journal.
        val saveMutex = Mutex()
        const val PENDING_URI = "pending_media_uri"
    }
}
