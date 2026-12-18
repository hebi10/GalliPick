package com.hebi.gallipick.data.cloud

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import com.hebi.gallipick.data.MediaRepository
import com.hebi.gallipick.domain.CloudSpaceAttempt
import com.hebi.gallipick.domain.CloudSpaceMatchedFiles
import com.hebi.gallipick.domain.CloudSpacePolicy
import com.hebi.gallipick.domain.MediaHasher
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class CloudSpaceBackupProof(val sizeBytes: Long, val sha256: String)

/** Compares on-device originals with verified catalog metadata without staging or changing media. */
internal class CloudSpaceAnalysis(context: Context, private val repository: MediaRepository) {
    private val resolver = context.applicationContext.contentResolver

    suspend fun matchOnDevice(
        eligible: List<MediaItem>,
        catalog: Set<CloudSpaceBackupProof>,
        previous: CloudSpaceMatchedFiles? = null,
        maximumBytes: Long = CLOUD_BACKUP_MAX_BYTES,
        isCurrentAccount: () -> Boolean,
    ): CloudSpaceMatchedFiles = withContext(Dispatchers.IO) {
        val scanContext = currentCoroutineContext()
        val checkAccount = {
            scanContext.ensureActive()
            if (!isCurrentAccount()) throw CancellationException("Cloud account changed")
        }
        compareCloudSpacePage(eligible, catalog, previous, maximumBytes, checkAccount, repository::revalidate) {
            hashOriginal(it, checkAccount)
        }
    }

    /**
     * Produces content-verified, account-scoped links without modifying either
     * MediaStore or the cloud catalog. Caller selects a bounded candidate batch.
     */
    suspend fun matchGalleryBatch(
        candidates: List<MediaItem>,
        originals: List<CloudOriginal>,
        accountUid: String,
        maximumOriginalBytes: Long = CLOUD_RESUMABLE_ORIGINAL_MAX_BYTES,
        isCurrentAccount: () -> Boolean,
    ): List<VerifiedGalleryMatch> = withContext(Dispatchers.IO) {
        val jobContext = currentCoroutineContext()
        val checkAccount = {
            jobContext.ensureActive()
            if (accountUid.isBlank() || !isCurrentAccount()) {
                throw CancellationException("Cloud account changed during gallery matching")
            }
        }
        checkAccount()
        val index = CloudGalleryMatchPolicy.validOriginals(originals, maximumOriginalBytes)
            .groupBy { it.sizeBytes to it.mimeType.lowercase(Locale.ROOT) }
        buildList {
            for (expected in candidates) {
                checkAccount()
                val plausible = index[expected.sizeBytes to expected.mimeType.lowercase(Locale.ROOT)].orEmpty()
                if (plausible.isEmpty()) continue
                val before = repository.reader.current(expected.uri)
                if (!CloudGalleryMatchPolicy.sameDeviceOriginal(expected, before)) continue
                val original = checkNotNull(before)
                val digest = try {
                    hashOriginal(original, checkAccount)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: SecurityException) {
                    null
                } catch (_: IOException) {
                    null
                } catch (_: UnsupportedOperationException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                } ?: continue
                checkAccount()
                val cloud = plausible.firstOrNull { it.sha256 == digest } ?: continue
                val after = repository.reader.current(expected.uri)
                if (!CloudGalleryMatchPolicy.sameDeviceOriginal(original, after) ||
                    !CloudGalleryMatchPolicy.sameDeviceOriginal(expected, after)
                ) continue
                checkAccount()
                add(VerifiedGalleryMatch(
                    accountUid = accountUid,
                    localUri = expected.uri,
                    localFingerprint = expected.fingerprint,
                    localVolumeVersion = expected.volumeVersion,
                    cloudUploadId = cloud.uploadId,
                    sha256 = cloud.sha256,
                ))
            }
        }.also { checkAccount() }
    }

    private fun hashOriginal(item: MediaItem, checkAccount: () -> Unit): String? {
        val uri = MediaStore.setRequireOriginal(Uri.parse(item.uri))
        fun hash(input: InputStream): String? {
            val counted = BoundedOriginal(input, item.sizeBytes)
            val sha256 = MediaHasher.sha256(counted, checkAccount)
            return sha256.takeIf { counted.bytesRead == item.sizeBytes }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return resolver.openInputStream(uri)?.use(::hash)
        val options = Bundle().apply { putBoolean(MediaStore.EXTRA_ACCEPT_ORIGINAL_MEDIA_FORMAT, true) }
        return resolver.openTypedAssetFileDescriptor(uri, "*/*", options)?.use { descriptor ->
            descriptor.createInputStream().use(::hash)
        }
    }

    private class BoundedOriginal(source: InputStream, private val expectedBytes: Long) : FilterInputStream(source) {
        var bytesRead = 0L
            private set

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val count = super.read(buffer, offset, minOf(length.toLong(), expectedBytes - bytesRead + 1).toInt())
            if (count == 0) throw IOException("Original read made no progress")
            if (count > 0) recordBytes(count)
            return count
        }

        override fun read(): Int = super.read().also { if (it >= 0) recordBytes(1) }

        private fun recordBytes(bytes: Int) {
            bytesRead += bytes
            if (bytesRead > expectedBytes) throw IOException("Original changed while hashing")
        }
    }
}

private val spaceDigest = Regex("[a-f0-9]{64}")

/** Only a successful full read plus a current catalog proof can be carried to the next page. */
internal suspend fun compareCloudSpacePage(
    eligible: List<MediaItem>,
    catalog: Set<CloudSpaceBackupProof>,
    previous: CloudSpaceMatchedFiles?,
    maximumBytes: Long,
    checkAccount: () -> Unit,
    revalidate: suspend (List<MediaItem>) -> List<MediaItem>,
    hashOriginal: (MediaItem) -> String?,
): CloudSpaceMatchedFiles {
    checkAccount()
    val limit = minOf(maximumBytes, CLOUD_RESUMABLE_ORIGINAL_MAX_BYTES)
    val proofs = catalog.filterTo(hashSetOf()) {
        it.sizeBytes in 1..limit && spaceDigest.matches(it.sha256)
    }
    val sizes = proofs.mapTo(hashSetOf()) { it.sizeBytes }
    val candidates = eligible.asSequence().filter {
        it.sizeBytes in sizes && (it.kind == MediaKind.VIDEO || it.sizeBytes <= CLOUD_BACKUP_MAX_BYTES) &&
            it.generationModified > 0 && it.volumeVersion.isNotBlank() &&
            !it.isTrashed && !it.isFavorite && !it.isProtected
    }.associateBy { it.uri }
    val attempts = linkedMapOf<String, CloudSpaceAttempt>()
    for (attempt in previous?.attempts.orEmpty()) {
        val file = candidates[attempt.file.uri] ?: continue
        if (!CloudSpacePolicy.sameOriginal(attempt.file, file)) continue
        val retained = attempt.verifiedSha256?.takeIf { CloudSpaceBackupProof(file.sizeBytes, it) in proofs }
        attempts[file.uri] = CloudSpaceAttempt(file, retained)
    }
    val scan = CloudSpacePolicy.scanCandidates(
        candidates.values.filterNot { it.uri in attempts }, sizes, System.currentTimeMillis(),
        largeVideoLimit = limit,
    )
    for (file in scan) {
        checkAccount()
        attempts[file.uri] = CloudSpaceAttempt(file)
        val before = revalidate(listOf(file)).singleOrNull() ?: continue
        if (!CloudSpacePolicy.sameOriginal(file, before)) continue
        val digest = try {
            hashOriginal(before)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: SecurityException) {
            null
        } catch (_: IOException) {
            null
        } catch (_: UnsupportedOperationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } ?: continue
        if (CloudSpaceBackupProof(before.sizeBytes, digest) in proofs) {
            attempts[file.uri] = CloudSpaceAttempt(before, digest)
        }
    }
    checkAccount()
    // Recheck prior matches too: the displayed catalog may not yet reflect a device-side edit.
    val matched = attempts.values.filter { it.verifiedSha256 != null }.map { it.file }
    val fresh = if (matched.isEmpty()) emptyMap() else revalidate(matched).associateBy { it.uri }
    val verified = matched.mapNotNull { file ->
        val current = fresh[file.uri]
        if (current != null && CloudSpacePolicy.sameOriginal(file, current)) current else {
            attempts[file.uri] = CloudSpaceAttempt(file)
            null
        }
    }
    checkAccount()
    return CloudSpaceMatchedFiles(verified, attempts.size, candidates.size, attempts.values.toList())
}
