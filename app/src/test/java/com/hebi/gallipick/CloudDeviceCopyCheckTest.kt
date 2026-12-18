package com.hebi.gallipick

import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CloudDeviceCopyCheckTest {
    private val files = (1L..5L).map { id ->
        MediaItem("content://fixture/$id", id, "external_primary", "$id.mp4", MediaKind.VIDEO, "video/mp4",
            "Movies/", 2_000_000L, 1920, 1080, 10_000L, 1L, 2L, 3L, volumeVersion = "v1")
    }

    @Test fun verifiesEverySelectedFileAndRejectsDuplicateOrOversizeRequests() = runBlocking {
        val seen = mutableListOf<MediaItem>()
        val check = CloudDeviceCopyCheck({ file -> seen.add(file); true }) { true }
        assertFalse(check.verifyAll(emptyList()))
        assertFalse(check.verifyAll(files + files.first().copy(uri = "content://fixture/6", id = 6L)))
        assertFalse(check.verifyAll(listOf(files.first(), files.first())))
        assertTrue(seen.isEmpty())
        assertTrue(check.verifyAll(files))
        assertEquals(files, seen)
        assertTrue(check.verifyAll(files.take(1)))
    }

    @Test fun rejectsPartialLocalResultsChangedVersionsAndNewProtection() {
        val check = CloudDeviceCopyCheck({ true }) { true }
        assertTrue(check.matches(files, files))
        assertFalse(check.matches(files, files.dropLast(1)))
        for (changed in listOf(
            files.last().copy(volumeVersion = "v2"), files.last().copy(generationModified = 3L),
            files.last().copy(relativePath = "Other/"), files.last().copy(isProtected = true),
            files.last().copy(isFavorite = true), files.last().copy(isTrashed = true),
        )) {
            assertFalse(check.matches(files, files.dropLast(1) + changed))
        }
    }

    @Test fun anyFailureOrChangeOfOwnerStopsTheWholeBatch() = runBlocking {
        var checks = 0
        val missing = CloudDeviceCopyCheck({ ++checks != 2 }) { true }
        assertFalse(missing.verifyAll(files))
        assertEquals(2, checks)
        var current = true
        val switched = CloudDeviceCopyCheck({ file ->
            if (file == files.last()) current = false
            true
        }) { current }
        assertFalse(switched.verifyAll(files))
        assertFalse(switched.matches(files, files))
        val offline = CloudDeviceCopyCheck({ error("offline") }) { true }
        assertFalse(offline.verifyAll(files))
        val cancelled = CloudDeviceCopyCheck({ throw CancellationException("stop") }) { true }
        assertTrue(runCatching { cancelled.verifyAll(files) }.exceptionOrNull() is CancellationException)
    }
}
