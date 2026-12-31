package com.hebi.gallipick.data

import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Test

class FolderProtectionScopeTest {
    private fun photo(id: Long, path: String, volume: String = "external_primary") = MediaItem(
        "content://fixture/$id", id, volume, "image$id.jpg", MediaKind.PHOTO, "image/jpeg",
        path, 100, 400, 300, 0, id, id, id, isProtected = true,
    )

    @Test fun removingOneRuleAccountsForEveryVolumeAndRetainsOtherRulesAndFavorites() {
        val personal = photo(1, "DCIM/Camera/")
        val media = listOf(
            personal, personal, photo(2, "DCIM/Camera", "SD"), photo(3, "DCIM/Camera/Trip/"),
            photo(4, "DCIM/Camera/Trip/Day2"), photo(5, "DCIM/Camera").copy(isFavorite = true),
            photo(6, "DCIM/CameraExtra"), photo(7, "DCIM/Camera/").copy(isTrashed = true),
        )
        val paths = setOf("DCIM/Camera/", "DCIM/Camera/Trip/")
        val impact = folderProtectionScope("DCIM/Camera", media, paths, setOf(personal.uri))
        assertEquals(2, impact.volumes.size)
        assertEquals(2, impact.subfolders)
        assertEquals(5, impact.files)
        assertEquals(2, impact.released)
        assertEquals(1, impact.releasedFavorites)
        val inherited = folderProtectionScope("DCIM/Camera", media, paths + "DCIM/", emptySet())
        assertEquals(0, inherited.released)
    }

    @Test fun rootRuleAppliesToImmediateRootFilesOnly() {
        val files = listOf(photo(1, ""), photo(2, "/", "SD"), photo(3, "DCIM/"))
        val impact = folderProtectionScope("/", files, setOf(""), emptySet())
        assertEquals(2, impact.volumes.size)
        assertEquals(0, impact.subfolders)
        assertEquals(2, impact.files)
        assertEquals(2, impact.released)
    }
}
