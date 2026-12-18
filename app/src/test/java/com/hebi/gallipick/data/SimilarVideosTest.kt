package com.hebi.gallipick.data

import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SimilarVideosTest {
    private fun video(id: Long) = MediaItem(
        "content://fixture/$id", id, "external_primary", "$id.mp4", MediaKind.VIDEO, "video/mp4",
        "Movies/", 5_000_000, 1920, 1080, 10_000, 10, 10, 10, volumeVersion = "first",
    )
    private val frames = List(5) { (it + 1).toString(16).padStart(16, '0') }

    @Test fun ignoresFlatFramesIncludingCompressionNoise() {
        assertNull(videoFrameHash(IntArray(1024) { 255 }))
        assertNull(videoFrameHash(IntArray(1024) { it % 3 + 95 }))
        assertNotNull(videoFrameHash(IntArray(1024) { (it * 13) % 256 }))
    }

    @Test fun rulesOutUnrelatedMetadataBeforeOpeningVideoAndReadsEachCandidateOnce() = runBlocking {
        val first = video(1)
        val scaled = video(2).copy(width = 1280, height = 720, durationMs = 10_120)
        val files = listOf(first, scaled, video(3).copy(width = 1080, height = 1920),
            video(4).copy(durationMs = 14_000), video(5).copy(isTrashed = true), first)
        val read = mutableListOf<MediaItem>()
        val progress = mutableListOf<Int>()
        val result = matchSampledVideos(files, { progress.add(it) }) { read.add(it); frames }
        assertEquals(listOf(first to scaled), result)
        assertEquals(listOf(first, scaled), read)
        assertEquals((1..files.size).toList(), progress)
    }

    @Test fun missingFramesOrAContradictoryMiddleFrameCannotEstablishSimilarity() = runBlocking {
        val files = (1L..5L).map(::video)
        val result = matchSampledVideos(files, {}) {
            when (it.id) {
                1L -> frames
                2L -> frames.toMutableList().also { list -> list[2] = "ffffffffffffffff" }
                3L -> null
                4L -> frames.dropLast(1)
                else -> frames.toMutableList().also { list -> list[2] = "0000000000000007" }
            }
        }
        assertEquals(listOf(files.first() to files.last()), result)
    }

    @Test fun boundsResultsAndDoesNotSwallowCancellation() = runBlocking {
        val files = (1L..60L).map(::video)
        val result = matchSampledVideos(files, {}) { frames }
        assertEquals(150, result.distinct().size)
        assertTrue(result.all { (first, second) -> first.id < second.id })
        val error = runCatching {
            matchSampledVideos(files, {}) { throw CancellationException("stop") }
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
    }
}
