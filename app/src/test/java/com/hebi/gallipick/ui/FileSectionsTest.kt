package com.hebi.gallipick.ui

import com.hebi.gallipick.data.cloud.CloudOriginal
import com.hebi.gallipick.data.cloud.GalleryEntry
import com.hebi.gallipick.data.cloud.GalleryEntryKey
import com.hebi.gallipick.data.cloud.GalleryFileQuery
import com.hebi.gallipick.data.cloud.GallerySourceFilter
import com.hebi.gallipick.domain.DateField
import com.hebi.gallipick.domain.FileGroupMode
import com.hebi.gallipick.domain.MediaFilter
import com.hebi.gallipick.domain.MediaFilterActions
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.MediaQuery
import com.hebi.gallipick.domain.SortDirection
import com.hebi.gallipick.domain.SortField
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileSectionsTest {
    private val recent = media(1, "DCIM/Camera/", 1_760_000_000_000L, 2L * 1024 * 1024)
    private val earlier = media(2, "Pictures/", 1_730_000_000_000L, 700L * 1024 * 1024)

    @Test fun manualGridCountShowsItsSafeResolvedColumnCount() {
        assertEquals(6, resolvedFileGridColumns(6, 612.dp, 1f, false))
        assertEquals(3, resolvedFileGridColumns(6, 336.dp, 1f, false))
        assertEquals(2, resolvedFileGridColumns(6, 200.dp, 1f, false))
        assertEquals(2, resolvedFileGridColumns(6, 336.dp, 2f, false))
        assertEquals(3, resolvedFileGridColumns(3, 600.dp, 1f, false))
        assertEquals(2, resolvedFileGridColumns(2, 600.dp, 1f, false))
        assertEquals(1, resolvedFileGridColumns(2, 230.dp, 1.6f, true))
    }

    @Test fun automaticallyGroupsByCaptureDateAndStartsWithNewest() {
        val groups = FileSections.local(listOf(earlier, recent), MediaFilter())
        assertEquals(2, groups.size)
        assertTrue(groups.all { it.isDate })
        assertEquals(recent.uri, groups[0].items.single().uri)
        assertEquals(earlier.uri, groups[1].items.single().uri)
    }

    @Test fun automaticDateSectionsFollowDateSortWithoutChangingTheRangeBasis() {
        val modifiedRecently = earlier.copy(dateModifiedMs = 1_770_000_000_000L)
        val items = listOf(recent, modifiedRecently)
        val cloud = CloudOriginal(
            "cloud-id", "cloud.jpg", "image/jpeg", 1000L, "f".repeat(64),
            verifiedAtMs = 1_790_000_000_000L, capturedAtMs = 1_700_000_000_000L,
        )
        val cloudEntry = GalleryEntry(GalleryEntryKey.Cloud("account", cloud.uploadId), cloud = cloud)
        val entries = items.map { GalleryEntry(GalleryEntryKey.Device(it.uri), device = it) } + cloudEntry
        val automatic = MediaFilter(sortField = SortField.MODIFIED, dateField = DateField.CAPTURED)
        val grouped = FileSections.local(items, automatic)
        assertEquals(DateField.MODIFIED, FileSections.dateField(automatic))
        assertEquals(modifiedRecently.uri, grouped.first().items.single().uri)
        val unified = FileSections.unified(entries, automatic)
        assertEquals(modifiedRecently.uri, unified.first().items.single().device?.uri)
        assertEquals(cloudEntry, unified.last().items.single())
        val added = FileSections.unified(entries, automatic.copy(sortField = SortField.ADDED))
        assertEquals(cloudEntry, added.first().items.single())

        val explicit = automatic.copy(groupMode = FileGroupMode.DATE)
        val legacy = automatic.copy(groupByDate = true)
        assertEquals(recent.uri, FileSections.local(items, explicit).first().items.single().uri)
        assertEquals(recent.uri, FileSections.local(items, legacy).first().items.single().uri)
    }

    @Test fun sortingBySizeGroupsIntoSizeBandsWithoutDroppingPhotos() {
        val groups = FileSections.local(listOf(recent, earlier), MediaFilter(sortField = SortField.SIZE))
        assertEquals(listOf("100MB~1GB", "10MB 미만"), groups.map { it.title })
        assertEquals(setOf(recent.uri, earlier.uri), groups.flatMap { it.items }.map { it.uri }.toSet())
    }

    @Test fun largestFirstKeepsExplicitDateAndFolderOrderWhileSortingEachGroup() {
        val larger = media(3, recent.relativePath, recent.dateTakenMs, recent.sizeBytes * 2)
        val items = listOf(recent, earlier, larger)
        for (mode in listOf(FileGroupMode.DATE, FileGroupMode.FOLDER)) {
            val filter = MediaFilterActions.sort(MediaFilter(groupMode = mode), SortField.SIZE, SortDirection.DESCENDING)
            val sections = FileSections.local(MediaQuery.apply(items, filter), filter)
            assertEquals(listOf(listOf(larger, recent), listOf(earlier)), sections.map { it.items })
        }
    }

    @Test fun unifiedSizeBandsIncludeSmallFilesAndSortDeviceAndCloudTogether() {
        val original = CloudOriginal("cloud-id", "cloud.jpg", "image/jpeg", recent.sizeBytes * 2,
            "f".repeat(64), verifiedAtMs = recent.dateTakenMs)
        val cloud = GalleryEntry(GalleryEntryKey.Cloud("account", original.uploadId), cloud = original)
        val small = GalleryEntry(GalleryEntryKey.Device(recent.uri), device = recent)
        val large = GalleryEntry(GalleryEntryKey.Device(earlier.uri), device = earlier)
        val filter = MediaFilterActions.sort(MediaFilter(), SortField.SIZE, SortDirection.DESCENDING)
        val entries = GalleryFileQuery.apply(listOf(small, large, cloud), filter, GallerySourceFilter.ALL)
        val sections = FileSections.unified(entries, filter)
        assertEquals(listOf("100MB~1GB", "10MB 미만"), sections.map { it.title })
        assertEquals(listOf(listOf(large), listOf(cloud, small)), sections.map { it.items })
    }

    @Test fun explicitModesRespectFolderAndNoneAndLegacyDatePreference() {
        val inputs = listOf(recent, earlier)
        assertEquals(listOf("DCIM/Camera", "Pictures"), FileSections.local(inputs,
            MediaFilter(groupMode = FileGroupMode.FOLDER)).map { it.title })
        assertTrue(FileSections.local(inputs, MediaFilter(groupMode = FileGroupMode.NONE)).isEmpty())
        assertTrue(FileSections.local(inputs, MediaFilter(sortField = SortField.SIZE,
            groupByDate = true)).all { it.isDate })
    }

    @Test fun cloudWithoutCaptureDateStaysUnderUnknownInsteadOfUsingUploadDate() {
        val original = CloudOriginal(
            "cloud-id", "cloud.jpg", "image/jpeg", 1000L, "f".repeat(64),
            verifiedAtMs = 1_760_000_000_000L,
        )
        val entry = GalleryEntry(GalleryEntryKey.Cloud("account", original.uploadId), cloud = original)
        val result = FileSections.unified(listOf(entry), MediaFilter(dateField = DateField.CAPTURED))
        assertEquals("정보 없음", result.single().title)
        assertEquals(original.uploadId, result.single().items.single().cloud?.uploadId)
    }

    @Test fun existingKindsRemainSeparatedWhenRequested() {
        val video = earlier.copy(kind = MediaKind.VIDEO, mimeType = "video/mp4")
        val result = FileSections.local(listOf(video, recent),
            MediaFilter(groupMode = FileGroupMode.KIND, sortDirection = SortDirection.DESCENDING))
        assertEquals(listOf("사진", "동영상"), result.map { it.title })
        assertFalse(result.any { it.items.isEmpty() })
    }

    private fun media(id: Long, folder: String, captured: Long, size: Long) = MediaItem(
        uri = "content://fixture/$id", id = id, volume = "external_primary",
        displayName = "photo-$id.jpg", kind = MediaKind.PHOTO, mimeType = "image/jpeg",
        relativePath = folder, sizeBytes = size, width = 500, height = 500, durationMs = 0,
        dateTakenMs = captured, dateAddedMs = captured, dateModifiedMs = captured,
    )
}
