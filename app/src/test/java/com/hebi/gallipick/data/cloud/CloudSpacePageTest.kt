package com.hebi.gallipick.data.cloud

import com.hebi.gallipick.domain.CloudSpaceMatchedFiles
import com.hebi.gallipick.domain.CloudSpacePolicy
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CloudSpacePageTest {
    private val digest = "a".repeat(64)
    private val large = 500L * 1024 * 1024
    private val small = 1024L
    private val catalog = setOf(CloudSpaceBackupProof(large, digest), CloudSpaceBackupProof(small, digest))
    private val reads = mutableListOf<String>()

    private fun video(id: Int, bytes: Long = small) = MediaItem(
        "content://video/$id", id.toLong(), "external_primary", "$id.mp4", MediaKind.VIDEO,
        "video/mp4", "Movies/", bytes, 1600, 900, 100, 1, 1, 1, 2, volumeVersion = "v1",
    )

    private suspend fun page(
        items: List<MediaItem>,
        previous: CloudSpaceMatchedFiles? = null,
        proofs: Set<CloudSpaceBackupProof> = catalog,
        limit: Long = large,
        revalidate: suspend (List<MediaItem>) -> List<MediaItem> = { it },
        read: (MediaItem) -> String? = { digest },
    ): CloudSpaceMatchedFiles = compareCloudSpacePage(items, proofs, previous, limit, {}, revalidate) {
        reads += it.uri
        read(it)
    }

    @Test fun aLargeVideoRunsAloneAndLimitsAreNotWidenedForPhotos() = runBlocking {
        val first = video(1, large)
        val photo = video(2, large).copy(kind = MediaKind.PHOTO, mimeType = "image/jpeg")
        val last = video(3)
        val items = listOf(first, photo, last)
        val batch = page(items)
        assertEquals(listOf(first), batch.files)
        assertEquals(1, batch.scannedCount)
        assertEquals(2, batch.matchingSizeCount)
        assertEquals(listOf(first, last), page(items, batch).files)
        assertEquals(listOf(first.uri, last.uri), reads)
        assertEquals(listOf(last), page(items, batch, limit = CLOUD_BACKUP_MAX_BYTES).files)
        assertEquals(0, page(items, limit = 0).matchingSizeCount)
        assertTrue(CloudSpacePolicy.scanCandidates(listOf(first), setOf(large), 0).isEmpty())
    }

    @Test fun failedAndSuccessfulAttemptsAdvanceAcrossPagesWithoutRehashing() = runBlocking {
        val items = (1..30).map { video(it) }
        val first = page(items) { null }
        assertEquals(24, first.scannedCount)
        assertTrue(first.files.isEmpty())
        val second = page(items + items.first(), first)
        assertEquals(30, second.scannedCount)
        assertEquals(30, second.matchingSizeCount)
        assertEquals(6, second.files.size)
        assertEquals(second.files, page(items, second).files)
        assertEquals(30, reads.distinct().size)
        assertEquals(30, reads.size)
    }

    @Test fun staleOrRemovedProofCannotSurviveARefresh() = runBlocking {
        val original = video(1)
        val items = listOf(original)
        val before = page(items)
        val different = setOf(CloudSpaceBackupProof(small, "b".repeat(64)))
        assertTrue(page(items, before, proofs = different).files.isEmpty())
        assertTrue(page(items, before, proofs = emptySet()).files.isEmpty())
        assertTrue(page(items, before, revalidate = { emptyList() }).files.isEmpty())
        assertTrue(page(listOf(original.copy(isProtected = true)), before).files.isEmpty())
        val changed = original.copy(generationModified = 4)
        val after = page(listOf(changed), before) { "c".repeat(64) }
        assertTrue(after.files.isEmpty())
        assertEquals(2, reads.size)
        assertTrue(page(listOf(original.copy(volumeVersion = "v2")), before) { null }.files.isEmpty())
        assertEquals(3, reads.size)
    }

    @Test fun changesDuringHashingAndCancellationDoNotPublishMatches() = runBlocking {
        val video = video(1)
        val result = page(listOf(video), revalidate = {
            if (reads.isEmpty()) it else listOf(video.copy(isFavorite = true))
        })
        assertTrue(result.files.isEmpty())
        val failure = runCatching { page(listOf(video)) { throw CancellationException("cancelled") } }
        assertTrue(failure.exceptionOrNull() is CancellationException)
    }
}
