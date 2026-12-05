package com.hebi.gallipick.data.cloud

import com.hebi.gallipick.domain.MediaItem
import java.security.MessageDigest
import java.util.Locale

internal const val AUTO_BACKUP_BATCH_SIZE = 24
internal const val AUTO_BACKUP_INTERVAL_MINUTES = 15L
internal const val AUTO_BACKUP_START_WINDOW_MILLIS = 6 * 60 * 1000L

internal data class CloudAutoBackupFolder(val volume: String, val relativePath: String) {
    fun contains(item: MediaItem): Boolean = volume == item.volume && relativePath == item.relativePath

    companion object {
        fun from(item: MediaItem): CloudAutoBackupFolder? =
            CloudAutoBackupFolder(item.volume, item.relativePath).takeIf { it.isValid }
    }

    val isValid: Boolean get() = volume.isNotBlank() && relativePath.isNotBlank()
}

internal data class CloudAutoBackupConsent(
    val ownerKey: String,
    val lease: String,
    val folder: CloudAutoBackupFolder,
) {
    fun permits(uid: String?, workLease: String, namespace: CloudBackupNamespace = CloudBackupNamespace.DEVELOPMENT): Boolean =
        uid != null && workLease == lease && autoBackupOwnerKey(uid, namespace) == ownerKey
}

internal fun autoBackupOwnerKey(uid: String, namespace: CloudBackupNamespace = CloudBackupNamespace.DEVELOPMENT): String =
    if (namespace == CloudBackupNamespace.DEVELOPMENT) consentDigest("gallipick-auto-backup\u0000$uid")
    else consentDigest("gallipick-auto-backup\u0000${namespace.objectPrefix}\u0000$uid")

internal fun cloudAutoBackupVersion(item: MediaItem): String =
    consentDigest("${item.uri}\u0000${item.volumeVersion}\u0000${item.fingerprint}")

private fun consentDigest(value: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
    val hex = "0123456789abcdef"
    return buildString(digest.size * 2) {
        for (byte in digest) {
            val unsigned = byte.toInt() and 0xff
            append(hex[unsigned ushr 4])
            append(hex[unsigned and 0x0f])
        }
    }
}

internal data class CloudAutoBackupBatch(val items: List<MediaItem>, val pendingCount: Int)

internal fun cloudAutoBackupBatch(
    folder: CloudAutoBackupFolder,
    items: List<MediaItem>,
    handled: Set<String>,
    maximumOriginalBytes: Long = CLOUD_BACKUP_MAX_BYTES,
    checkCancelled: () -> Unit = {},
): CloudAutoBackupBatch {
    val pending = items.asSequence()
        .onEach { checkCancelled() }
        .filter { folder.isValid && folder.contains(it) && it.canAutoBackUp(maximumOriginalBytes) }
        .distinctBy { it.uri }
        .filter { cloudAutoBackupVersion(it) !in handled }
        .toMutableList()
    // New photos must not push an existing backlog out of every scheduled run.
    pending.sortWith(compareBy<MediaItem> { it.dateAddedMs }.thenBy { it.id }.thenBy { it.uri })
    return CloudAutoBackupBatch(pending.take(AUTO_BACKUP_BATCH_SIZE), pending.size)
}

internal fun MediaItem.canAutoBackUp(maximumOriginalBytes: Long = CLOUD_BACKUP_MAX_BYTES): Boolean =
    !isTrashed && volumeVersion.isNotBlank() && sizeBytes in 1..minOf(maximumOriginalBytes, CLOUD_BACKUP_MAX_BYTES) &&
        CLOUD_MEDIA_MIME_TYPE.matches(mimeType.lowercase(Locale.ROOT))

internal fun matchesCloudBackupOriginal(
    expected: MediaItem,
    current: MediaItem?,
    requiredFolder: CloudAutoBackupFolder? = null,
): Boolean = current != null && !current.isTrashed && !expected.isTrashed && expected.volumeVersion.isNotBlank() &&
    current.fingerprint == expected.fingerprint && current.volumeVersion == expected.volumeVersion &&
    current.volume == expected.volume && current.relativePath == expected.relativePath &&
    current.kind == expected.kind && current.mimeType == expected.mimeType &&
    (requiredFolder == null || requiredFolder.contains(current))
