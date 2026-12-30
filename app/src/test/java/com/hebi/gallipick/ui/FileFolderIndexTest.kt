package com.hebi.gallipick.ui

import com.hebi.gallipick.domain.MediaFilter
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.MediaQuery
import com.hebi.gallipick.domain.SelectionPolicy
import com.hebi.gallipick.domain.SortField
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FileFolderIndexTest {
    private val internal = "external_primary"
    private fun file(id: Long, path: String, volume: String = internal) = MediaItem(
        "content://fixture/$id", id, volume, "photo-$id.jpg", MediaKind.PHOTO, "image/jpeg",
        path, id, 400, 300, 0, id, id, id, volumeVersion = "v1",
    )

    @Test fun exactPathAndVolumeKeepChildrenNamesakesAndStorageRootsSeparate() {
        val media = listOf(
            file(1, "DCIM/Camera/"), file(2, "DCIM/Camera"), file(3, "DCIM/Camera/Trip/"),
            file(4, "DCIM/Camera/", "AB-CD"), file(5, "Pictures/Camera/"), file(6, ""),
            file(7, "/"), file(8, "", "AB-CD"), file(9, "DCIM/camera/"),
        )
        val index = FileFolderIndex.build(media, media + media.first(), emptySet())
        val summaries = index.ordered(FileFolderOrder.NAME)
        assertEquals(7, summaries.size)
        assertEquals(7, summaries.map { it.key.stableKey }.distinct().size)
        assertEquals(listOf(1L, 2L), index.items(FileFolderKey(internal, "DCIM/Camera")).map { it.id })
        assertEquals(listOf(6L, 7L), index.items(FileFolderKey(internal, "")).map { it.id })
        assertEquals(4L, index.items(FileFolderKey("AB-CD", "DCIM/Camera")).single().id)
        assertTrue(index.items(FileFolderKey("unavailable", "")).isEmpty())
    }

    @Test fun textSearchOnlyLoadsTheCurrentFolderIncludingItsOwnVolume() = kotlinx.coroutines.runBlocking {
        val visible = file(1, "DCIM/Camera/")
        val files = listOf(visible, file(2, "DCIM/Camera/", "SD"), file(3, "DCIM/Camera/Trip/"),
            file(4, "DCIM/Camera/").copy(isTrashed = true))
        val rows = files.map {
            com.hebi.gallipick.domain.PhotoOcrEntry(it.uri, it.fingerprint, it.volumeVersion,
                "여행", com.hebi.gallipick.domain.OcrResultStatus.SUCCESS)
        }
        val source = com.hebi.gallipick.domain.PhotoOcrSearchIndex.prepare(
            files, rows.map { com.hebi.gallipick.domain.PhotoOcrMetadata(
                it.uri, it.fingerprint, it.volumeVersion, it.status.name) }, MediaFilter()
        ) { uris ->
            assertEquals(listOf(visible.uri), uris)
            rows.filter { it.uri in uris }
        }
        val folder = FileFolderKey(internal, "DCIM/Camera")
        val scoped = source.restrictedTo(folder::contains)
        assertEquals(3, scoped.summary.total)
        assertEquals(listOf(visible), scoped.search("여행").items)
        assertFalse(folder.contains(files.last()))
    }

    @Test fun filteredRowsRetainFileOrderAndGiveSeparatePhotoAndVideoPreviews() {
        val video = file(7, "Travel/").copy(
            displayName = "film.mp4", kind = MediaKind.VIDEO, mimeType = "video/mp4",
        )
        val photo = file(3, "Travel/").copy(dateTakenMs = 9)
        val media = listOf(file(1, "Travel/"), video, photo, file(8, "Holiday/"))
        val matches = MediaQuery.apply(media, MediaFilter(query = "travel", sortField = SortField.SIZE))
        val index = FileFolderIndex.build(media, matches, emptySet())
        val folder = index.ordered(FileFolderOrder.RECENT).single()
        assertEquals(2, folder.photoCount)
        assertEquals(1, folder.videoCount)
        assertEquals(11L, folder.bytes)
        assertEquals(photo, folder.photo)
        assertEquals(video, folder.video)
        assertEquals(matches, index.items(folder.key))
        assertTrue(index.contains(FileFolderKey(internal, "Holiday")))
        assertTrue(index.items(FileFolderKey(internal, "Holiday")).isEmpty())
    }

    @Test fun partialAccessAndProtectionExcludeHiddenStaleTrashedAndIneligibleRows() {
        val available = listOf(
            file(1, "A/"), file(2, "A/").copy(isFavorite = true),
            file(3, "A/").copy(isProtected = true), file(4, "A/").copy(isTrashed = true),
            file(5, "Protected/Sub/"), file(6, "A/").copy(volumeVersion = "v2"),
        )
        val old = available.dropLast(1) + file(6, "A/") + file(7, "Lost/")
        val index = FileFolderIndex.build(available, old, setOf("Protected/"))
        val direct = index.items(FileFolderKey(internal, "A"))
        assertEquals(listOf(1L, 2L, 3L), direct.map { it.id })
        assertEquals(listOf(1L), SelectionPolicy.candidates(direct).map { it.id })
        assertTrue(index.items(FileFolderKey(internal, "Protected/Sub")).single().isProtected)
        assertFalse(index.contains(FileFolderKey(internal, "Lost")))
        assertTrue(FileFolderIndex.build(emptyList(), old, emptySet()).ordered(FileFolderOrder.SIZE).isEmpty())
    }

    @Test fun sortingUsesVisibleFolderTotalsAndHandlesInvalidSizes() {
        val media = listOf(
            file(1, "B/"), file(2, "B/"), file(3, "C/").copy(sizeBytes = Long.MAX_VALUE),
            file(4, "C/"), file(5, "B/"), file(6, "A/").copy(sizeBytes = -1L),
        )
        val index = FileFolderIndex.build(media, media, emptySet())
        fun paths(order: FileFolderOrder) = index.ordered(order).map { it.key.path }
        assertEquals(listOf("A", "B", "C"), paths(FileFolderOrder.RECENT))
        assertEquals(listOf("A", "B", "C"), paths(FileFolderOrder.NAME))
        assertEquals(listOf("C", "B", "A"), paths(FileFolderOrder.SIZE))
        assertEquals(listOf("B", "C", "A"), paths(FileFolderOrder.COUNT))
        assertEquals(Long.MAX_VALUE, index.ordered(FileFolderOrder.SIZE).first().bytes)
        assertEquals(0L, index.ordered(FileFolderOrder.SIZE).last().bytes)
    }
}
