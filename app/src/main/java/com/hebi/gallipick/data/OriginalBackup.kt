package com.hebi.gallipick.data

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import com.hebi.gallipick.domain.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.util.UUID

private val backupFormats = mapOf(
    "image/jpeg" to listOf("jpg", "jpeg"), "image/png" to listOf("png"),
    "image/heif" to listOf("heif", "heic"), "image/heic" to listOf("heic"),
    "image/webp" to listOf("webp"), "image/gif" to listOf("gif"), "image/avif" to listOf("avif"),
    "image/x-adobe-dng" to listOf("dng"), "image/bmp" to listOf("bmp"),
    "video/mp4" to listOf("mp4", "m4v"), "video/webm" to listOf("webm"),
    "video/quicktime" to listOf("mov"), "video/3gpp" to listOf("3gp", "3gpp"),
    "video/x-matroska" to listOf("mkv"), "video/x-msvideo" to listOf("avi"),
)

internal fun backupName(name: String, mime: String, uuid: UUID = UUID.randomUUID()): String {
    val allowed = requireNotNull(backupFormats[mime.lowercase()])
    val ext = name.substringAfterLast('.', "").lowercase().takeIf { it in allowed } ?: allowed.first()
    return "GP_${uuid}.$ext"
}

internal fun supportsBackup(file: MediaItem) = !file.isTrashed && file.sizeBytes > 0 && file.mimeType.lowercase() in backupFormats

/** A verified export is not a cloud proof, and never grants permission to trash the source. */
internal suspend fun copyOriginal(
    context: Context, repository: MediaRepository, file: MediaItem,
    write: suspend (String, InputStream) -> Unit,
): String = withContext(Dispatchers.IO) {
    check(supportsBackup(file) && repository.currentForCopy(file))
    val resolver = context.contentResolver
    val uri = MediaStore.setRequireOriginal(Uri.parse(file.uri))
    val name = backupName(file.displayName, file.mimeType)
    currentCoroutineContext().ensureActive()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val options = Bundle().apply { putBoolean(MediaStore.EXTRA_ACCEPT_ORIGINAL_MEDIA_FORMAT, true) }
        checkNotNull(resolver.openTypedAssetFileDescriptor(uri, "*/*", options)).use { descriptor ->
            descriptor.createInputStream().use { write(name, it) }
        }
    } else checkNotNull(resolver.openInputStream(uri)).use { write(name, it) }
    currentCoroutineContext().ensureActive()
    check(repository.currentForCopy(file))
    name
}
