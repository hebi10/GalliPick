package com.hebi.gallipick.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class GalleryPerformanceTest {
    @Test fun tenThousandPhotosReuseValidatedTextInBoundedBatches() = runBlocking {
        val photos = List(10_000) { photo(it) }
        val rows = photos.associate { item ->
            item.uri to entry(item, if (item.id % 100L == 0L) "서울 Ｔｒｉｐ" else "결제 영수증")
        }
        var reads = 0
        val index = PhotoOcrSearchIndex.prepare(photos, rows.values.map { it.metadata() },
            MediaFilter(sortField = SortField.SIZE, sortDirection = SortDirection.ASCENDING)) { uris ->
            assertTrue(uris.size in 1..128)
            reads += uris.size
            uris.reversed().map(rows::getValue)
        }
        assertEquals(PhotoOcrSummary(10_000, 10_000, 0), index.summary)
        assertTrue(index.search("   ").items.isEmpty())
        assertEquals(0, reads)
        val expected = photos.filter { it.id % 100L == 0L }
        assertEquals(expected, index.search("서울 trip").items)
        assertEquals(10_000, reads)
        assertEquals(expected, index.search("TRIP").items)
        assertEquals(9_900, index.search("결제").items.size)
        assertEquals(10_000, reads)
    }

    @Test fun longTextBeyondCacheBudgetRemainsSearchableWithBoundedExcerpts() = runBlocking {
        val text = "x".repeat(19_950) + " 서울 여행"
        val photos = List(125) { photo(it) }
        val rows = photos.associate { it.uri to entry(it, text) }
        var reads = 0
        val index = PhotoOcrSearchIndex.prepare(photos, rows.values.map { it.metadata() }, MediaFilter()) { uris ->
            reads += uris.size
            uris.map(rows::getValue)
        }
        val first = index.search("서울")
        assertEquals(125, first.items.size)
        assertTrue(first.entries.values.all { it.recognizedText.length <= 452 && "서울" in it.recognizedText })
        assertEquals(125, reads)
        assertEquals(125, index.search("여행").items.size)
        assertTrue(reads in 126..249)
    }

    @Test fun staleRecordsAndFilteredPhotosNeverReachResults() = runBlocking {
        val photos = List(9) { photo(it) }.toMutableList()
        photos[1] = photos[1].copy(isTrashed = true)
        photos[2] = photos[2].copy(kind = MediaKind.VIDEO)
        photos[3] = photos[3].copy(relativePath = "Videos/")
        val rows = photos.map { entry(it, "서울") }.toMutableList()
        rows[4] = rows[4].copy(status = OcrResultStatus.FAILED)
        rows[5] = rows[5].copy(status = OcrResultStatus.NO_TEXT)
        rows[6] = rows[6].copy(fingerprint = "old")
        val index = PhotoOcrSearchIndex.prepare(photos, rows.map { it.metadata() },
            MediaFilter(folder = "Pictures/")) { uris ->
            assertEquals(setOf("0", "7", "8"), uris.toSet())
            listOf(rows[0], rows[7].copy(volumeVersion = "changed"))
        }
        assertEquals(PhotoOcrSummary(7, 5, 1), index.summary)
        val result = index.search("서울")
        assertEquals(listOf(photos[0]), result.items)
        assertEquals(setOf("0"), result.entries.keys)
    }

    @Test fun interruptedOcrSearchPropagatesCancellationAndCanRetry() = runBlocking {
        val rows = List(260) { entry(photo(it), "Seattle") }.associateBy { it.uri }
        var reads = 0
        val index = PhotoOcrSearchIndex.prepare(List(260) { photo(it) },
            rows.values.map { it.metadata() }, MediaFilter()) { uris ->
            if (++reads == 2) throw CancellationException()
            uris.map(rows::getValue)
        }
        try {
            index.search("Seattle")
            fail("Cancelled search should not publish partial results")
        } catch (_: CancellationException) {
            assertEquals(2, reads)
        }
        assertEquals(260, index.search("Seattle").items.size)
    }

    @Test fun tenThousandProgressUpdatesOnlySubscribeToCompletedHashes() = runBlocking {
        var subscriptions = 0
        val results = mutableListOf<List<Int>>()
        val progress = flow {
            repeat(10_000) { emit(PhotoAnalysisState(PhotoAnalysisPhase.RUNNING, completed = it)) }
            emit(PhotoAnalysisState(PhotoAnalysisPhase.COMPLETE))
            emit(PhotoAnalysisState(PhotoAnalysisPhase.COMPLETE, message = "updated"))
            emit(PhotoAnalysisState(PhotoAnalysisPhase.PAUSED))
            emit(PhotoAnalysisState(PhotoAnalysisPhase.QUEUED))
            emit(PhotoAnalysisState(PhotoAnalysisPhase.COMPLETE))
        }
        val hashes = flow {
            subscriptions++
            emit(listOf(subscriptions))
        }
        progress.collectCompletedHashes(hashes) { results += it }
        assertEquals(2, subscriptions)
        assertEquals(listOf(emptyList(), listOf(1), emptyList(), listOf(2)), results)
    }

    @Test fun tieBreaksByEarliestClusterAndRejectsOverThresholdMembers() {
        val input = listOf(
            SimilarPhoto(photo(1), "0000000000000000"),
            SimilarPhoto(photo(2), "00000000000000ff"),
            SimilarPhoto(photo(3), "000000000000000f"),
            SimilarPhoto(photo(4), "00000000000000f0"),
        )
        val groups = SimilarPhotoGrouper.groups(input.reversed())
        assertEquals(listOf(listOf(1L, 3L), listOf(2L, 4L)), groups.map { it.items.map(MediaItem::id) })
    }

    @Test fun tenThousandPhotosHaveDeterministicSimilarityGroupsAndCancellation() {
        val random = Random(20261212)
        val photos = List(5_000) { random.nextLong().toULong().toString(16).padStart(16, '0') }
            .flatMapIndexed { i, hash -> listOf(SimilarPhoto(photo(i), hash), SimilarPhoto(photo(i + 5_000), hash)) }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            SimilarPhotoGrouper.groups(photos) { if (++checks == 10) throw CancellationException() }
        }
        val result = SimilarPhotoGrouper.groups(photos)
        assertEquals(5_000, result.size)
        assertTrue(result.all { it.photos.size == 2 && it.photos.first().phash == it.photos.last().phash })
    }

    private fun photo(id: Int) = MediaItem(
        id.toString(), id.toLong(), "primary", "$id.jpg", MediaKind.PHOTO, "image/jpeg", "Pictures/",
        id + 1L, 1200, 800, 0, 1, 1, 1, volumeVersion = "one",
    )

    private fun entry(item: MediaItem, text: String) =
        PhotoOcrEntry(item.uri, item.fingerprint, item.volumeVersion, text, OcrResultStatus.SUCCESS)
}
