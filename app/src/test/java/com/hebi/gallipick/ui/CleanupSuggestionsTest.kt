package com.hebi.gallipick.ui

import com.hebi.gallipick.domain.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CleanupSuggestionsTest {
    private val day = 86_400_000L
    private val now = day * 1000

    private fun file(id: Long, path: String, name: String, video: Boolean = false) =
        MediaItem("content://media/$id", id, "external_primary", name,
            if (video) MediaKind.VIDEO else MediaKind.PHOTO,
            if (video) "video/mp4" else "image/jpeg", path, 1_048_576, 100, 200, 0, 1, 1, 1)

    @Test fun recentFilesIncludePhotosAndVideosByNewestDeviceAdditionRegardlessOfCaptureTime() {
        val older = file(1, "DCIM/", "new.jpg").copy(dateTakenMs = now, dateAddedMs = now - day)
        val newer = file(2, "Movies/", "old.mp4", video = true).copy(dateTakenMs = day, dateAddedMs = now)
        val filter = recentDeviceFilesFilter()
        assertEquals(true, filter.deviceOnly)
        assertEquals(DateField.ADDED, filter.dateField)
        assertEquals(SortField.ADDED, filter.sortField)
        assertEquals(SortDirection.DESCENDING, filter.sortDirection)
        assertEquals(listOf(newer, older), MediaQuery.apply(listOf(older, newer), filter))
    }

    @Test fun capturesUseEveryMatchingFolderAndFileNameOnlyOnce() {
        val items = listOf(
            file(1, "DCIM/Screenshots/", "Screenshot_1.jpg"),
            file(2, "Pictures/스크린샷/2025/", "2.jpg"),
            file(3, "Download/", "Screen Shot 2024.jpg"),
            file(4, "DCIM/Camera/", "스크린샷_4.jpg"),
            file(5, "Pictures/Screenplays/", "green-screen.jpg"),
            file(6, "Movies/ScreenRecords/", "6.mp4", true),
            file(7, "Movies/화면 녹화/", "7.mp4", true),
            file(8, "Movies/", "Screen_Recording_8.mp4", true),
            file(9, "Movies/Screenplays/", "GreenScreen.mp4", true),
            file(10, "Movies/ScreenRecords/", "10.jpg"),
        )
        val suggestions = cleanupSuggestions(items, nowMs = now)
        val photos = suggestions.single { it.filter.category == CleanupCategory.SCREENSHOT }
        val videos = suggestions.single { it.filter.category == CleanupCategory.SCREEN_RECORDING }
        assertEquals(setOf(1L, 2L, 3L, 4L), photos.items.map { it.id }.toSet())
        assertEquals(setOf(6L, 7L, 8L), videos.items.map { it.id }.toSet())
        for (suggestion in suggestions) {
            assertEquals(MediaQuery.apply(items, suggestion.filter), suggestion.items)
            assertEquals(true, suggestion.filter.deviceOnly)
        }
        assertNull(MediaFilterActions.kind(photos.filter, MediaKind.VIDEO).category)
        assertNull(MediaFilterActions.sort(photos.filter, SortField.DURATION, SortDirection.ASCENDING).category)
    }

    @Test fun dateAndSizeThresholdsIncludeTheBoundaryAndUseAddedDateForDownloads() {
        for (days in listOf(30, 90, 365)) {
            val cutoff = now - day * days
            val original = file(1, "Download/Album/", "Screenshot.jpg")
                .copy(dateTakenMs = cutoff, dateAddedMs = cutoff)
            val recentPhoto = original.copy(uri = "2", dateTakenMs = cutoff + 1)
            val recentDownload = original.copy(uri = "3", dateAddedMs = cutoff + 1)
            val tooSmall = original.copy(uri = "4", sizeBytes = original.sizeBytes - 1)
            val recording = file(5, "Movies/", "ScreenRecord.mp4", true)
            val recentRecording = recording.copy(uri = "6", dateTakenMs = cutoff + 1)
            val items = listOf(original, recentPhoto, recentDownload, tooSmall, recording, recentRecording)
            val result = cleanupSuggestions(items, days, 1, now)
            assertEquals(setOf(original, recentPhoto), result.single { it.filter.downloadsOnly }.items.toSet())
            assertEquals(setOf(original, recentDownload),
                result.single { it.filter.category == CleanupCategory.SCREENSHOT }.items.toSet())
            assertEquals(listOf(recording), result.single { it.filter.category == CleanupCategory.SCREEN_RECORDING }.items)
        }
    }

    @Test fun sameFolderOnDifferentVolumesCanBeFilteredSeparately() {
        val local = file(1, "Pictures/", "1.jpg")
        val sd = local.copy(uri = "sd", volume = "1234-ABCD")
        assertEquals(listOf(sd), MediaQuery.apply(listOf(local, sd), MediaFilter(volume = sd.volume)))
    }
}
