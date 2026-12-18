package com.hebi.gallipick.data

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import java.io.File
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class CompressedCopy(val source: MediaItem, val file: File, val bytes: Long, val digest: ByteArray)

internal fun smallerCopy(bytes: Long, original: Long) = bytes > 0 && bytes < original

internal suspend fun prepareCompressedCopy(
    context: Context, repository: MediaRepository, item: MediaItem, compact: Boolean,
): CompressedCopy {
    check(repository.currentForCopy(item))
    check(item.sizeBytes <= (context.cacheDir.usableSpace - 96L * 1024 * 1024) / 2)
    val photo = item.kind == MediaKind.PHOTO
    val file = File.createTempFile("gp-compress-", if (photo) ".jpg" else ".mp4", context.cacheDir)
    var ready = false
    try {
        if (photo) compressPhoto(context, item, file, compact) else compressVideo(context, item, file, compact)
        val bytes = file.length()
        check(smallerCopy(bytes, item.sizeBytes) && repository.currentForCopy(item))
        val hash = file.inputStream().use { it.copyDigest(bytes) }
        return CompressedCopy(item, file, bytes, hash).also { ready = true }
    } finally {
        if (!ready) file.delete()
    }
}

internal suspend fun publishCompressedCopy(context: Context, repository: MediaRepository, copy: CompressedCopy) {
    check(repository.currentForCopy(copy.source))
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
        check(written.contentEquals(copy.digest))
        val saved = checkNotNull(resolver.openInputStream(uri)).use { it.copyDigest(copy.bytes) }
        check(saved.contentEquals(copy.digest) && repository.currentForCopy(copy.source))
        currentCoroutineContext().ensureActive()
        val ready = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        check(resolver.update(uri, ready, null, null) == 1)
        published = true
    } finally {
        if (!published) runCatching { resolver.delete(uri, null, null) }
    }
}
