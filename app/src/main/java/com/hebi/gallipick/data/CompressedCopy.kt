package com.hebi.gallipick.data

import android.content.ContentValues
import android.content.Context
import android.os.StatFs
import android.provider.MediaStore
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import java.io.File
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class CompressedCopy(val source: MediaItem, val file: File, val bytes: Long, val digest: ByteArray)

internal fun smallerCopy(bytes: Long, original: Long) = bytes > 0 && bytes < original

private const val COMPRESSION_RESERVE = 96L * 1024 * 1024

internal fun canStageCompression(source: Long, free: Long) =
    source > 0 && free >= COMPRESSION_RESERVE && source <= (free - COMPRESSION_RESERVE) / 2

internal fun canStoreCompression(bytes: Long, free: Long) =
    bytes > 0 && free >= COMPRESSION_RESERVE && bytes <= free - COMPRESSION_RESERVE

internal enum class CompressionFailure {
    SOURCE_UNAVAILABLE, CACHE_FULL, DESTINATION_FULL, DESTINATION_UNAVAILABLE, NOT_SMALLER, INVALID_COPY,
}

internal class CompressionException(val failure: CompressionFailure) : Exception()

private suspend fun MediaRepository.checkCompressionSource(item: MediaItem) {
    if (!currentForCopy(item)) throw CompressionException(CompressionFailure.SOURCE_UNAVAILABLE)
}

internal fun checkCompressionSpace(context: Context, bytes: Long) {
    // The primary MediaStore volume can differ from the partition hosting the app cache.
    val path = context.getExternalFilesDir(null)?.path
        ?: throw CompressionException(CompressionFailure.DESTINATION_UNAVAILABLE)
    val free = try {
        StatFs(path).availableBytes
    } catch (_: IllegalArgumentException) {
        throw CompressionException(CompressionFailure.DESTINATION_UNAVAILABLE)
    }
    if (!canStoreCompression(bytes, free)) throw CompressionException(CompressionFailure.DESTINATION_FULL)
}

internal suspend fun prepareCompressedCopy(
    context: Context, repository: MediaRepository, item: MediaItem, compact: Boolean,
): CompressedCopy {
    repository.checkCompressionSource(item)
    if (!canStageCompression(item.sizeBytes, context.cacheDir.usableSpace)) {
        throw CompressionException(CompressionFailure.CACHE_FULL)
    }
    val photo = item.kind == MediaKind.PHOTO
    val file = File.createTempFile("gp-compress-", if (photo) ".jpg" else ".mp4", context.cacheDir)
    var ready = false
    try {
        if (photo) compressPhoto(context, item, file, compact) else compressVideo(context, item, file, compact)
        val bytes = file.length()
        if (bytes <= 0L) throw CompressionException(CompressionFailure.INVALID_COPY)
        if (!smallerCopy(bytes, item.sizeBytes)) throw CompressionException(CompressionFailure.NOT_SMALLER)
        repository.checkCompressionSource(item)
        val hash = file.inputStream().use { it.copyDigest(bytes) }
        return CompressedCopy(item, file, bytes, hash).also { ready = true }
    } finally {
        if (!ready) file.delete()
    }
}

internal suspend fun publishCompressedCopy(context: Context, repository: MediaRepository, copy: CompressedCopy) {
    repository.checkCompressionSource(copy.source)
    checkCompressionSpace(context, copy.bytes)
    currentCoroutineContext().ensureActive()
    val photo = copy.source.kind == MediaKind.PHOTO
    val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
    val collection = if (photo) MediaStore.Images.Media.getContentUri(volume) else MediaStore.Video.Media.getContentUri(volume)
    val resolver = context.contentResolver
    val fields = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "GP_${UUID.randomUUID()}.${copy.file.extension}")
        put(MediaStore.MediaColumns.RELATIVE_PATH, if (photo) "Pictures/GalliPick" else "Movies/GalliPick")
        put(MediaStore.MediaColumns.MIME_TYPE, if (photo) "image/jpeg" else "video/mp4")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = checkNotNull(resolver.insert(collection, fields))
    var published = false
    try {
        val written = checkNotNull(resolver.openOutputStream(uri)).use { out ->
            copy.file.inputStream().use { it.copyDigest(copy.bytes, out) }
        }
        if (!written.contentEquals(copy.digest)) throw CompressionException(CompressionFailure.INVALID_COPY)
        val saved = checkNotNull(resolver.openInputStream(uri)).use { it.copyDigest(copy.bytes) }
        if (!saved.contentEquals(copy.digest)) throw CompressionException(CompressionFailure.INVALID_COPY)
        repository.checkCompressionSource(copy.source)
        currentCoroutineContext().ensureActive()
        val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        check(resolver.update(uri, ready, null, null) == 1)
        published = true
    } finally {
        if (!published) runCatching { resolver.delete(uri, null, null) }
    }
}
