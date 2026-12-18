package com.hebi.gallipick.ui

import com.hebi.gallipick.domain.*
import org.junit.Assert.*
import org.junit.Test

class GalleryCartTest {
    private val file = MediaItem("x", 1L, "external_primary", "a.jpg", MediaKind.PHOTO, "image/jpeg",
        "DCIM/", 1L, 32, 32, 0, 2, 3, 4, volumeVersion = "a")

    @Test fun additionsCountOnlyNewDeviceFilesAndNeverExceedTheLimit() {
        val rows = (1L..502L).map { file.copy(id = it, uri = "content://fixture/$it") }
        assertEquals(emptyList<MediaItem>(), cartWithAdditions(emptyList(), emptyList()))
        assertEquals(listOf(file), cartWithAdditions(emptyList(), listOf(file, file)))
        assertEquals(listOf(file), cartWithAdditions(listOf(file), listOf(file.copy(volumeVersion = "b"))))
        assertEquals(emptyList<MediaItem>(), cartWithAdditions(emptyList(), listOf(
            file.copy(isProtected = true), file.copy(isFavorite = true), file.copy(isTrashed = true))))
        assertEquals(rows.take(3), cartWithAdditions(emptyList(), rows.take(3)))
        val full = cartWithAdditions(rows.take(499), rows.takeLast(3))
        assertEquals(rows.take(500), full)
        assertEquals(full, cartWithAdditions(full, rows.takeLast(2)))
        assertEquals(499, retainedCart(full, rows.drop(1)).size)
    }

    @Test fun cartNeverSubstitutesNewVersionsOrProtectedFiles() {
        assertEquals(listOf(file), retainedCart(listOf(file, file), listOf(file)))
        for (changed in listOf(file.copy(isFavorite = true), file.copy(volumeVersion = "b"),
            file.copy(generationModified = 4), file.copy(isProtected = true))) {
            assertTrue(retainedCart(listOf(file), listOf(changed)).isEmpty())
        }
        assertTrue(retainedCart(listOf(file), emptyList()).isEmpty())
    }
}
