package com.hebi.gallipick.ui

import com.hebi.gallipick.domain.*
import org.junit.Assert.*
import org.junit.Test

class GalleryCartTest {
    private val file = MediaItem("x", 1L, "external_primary", "a.jpg", MediaKind.PHOTO, "image/jpeg",
        "DCIM/", 1L, 32, 32, 0, 2, 3, 4, volumeVersion = "a")

    @Test fun cartNeverSubstitutesNewVersionsOrProtectedFiles() {
        assertEquals(listOf(file), retainedCart(listOf(file, file), listOf(file)))
        for (changed in listOf(file.copy(isFavorite = true), file.copy(volumeVersion = "b"),
            file.copy(generationModified = 4), file.copy(isProtected = true))) {
            assertTrue(retainedCart(listOf(file), listOf(changed)).isEmpty())
        }
        assertTrue(retainedCart(listOf(file), emptyList()).isEmpty())
    }
}
