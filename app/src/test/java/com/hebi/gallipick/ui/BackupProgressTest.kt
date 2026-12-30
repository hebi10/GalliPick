package com.hebi.gallipick.ui

import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.data.cloud.CloudBackupResult.*
import com.hebi.gallipick.data.cloud.VerifiedGalleryMatch
import com.hebi.gallipick.data.cloud.VerifiedGalleryUpload
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import org.junit.Assert.*
import org.junit.Test

class BackupProgressTest {
    private val owner = CloudManualUploadOwner("a", CloudBackupNamespace.PRODUCTION)
    private fun photo(id: Long) = MediaItem("content://test/$id", id, "external", "image.jpg", MediaKind.PHOTO,
        "image/jpeg", "DCIM/Camera/", 100, 400, 300, 0, 1, 1, 1, generationModified = 1, volumeVersion = "epoch")

    private fun receipt(item: MediaItem): VerifiedGalleryUpload {
        val digest = "a".repeat(64)
        return VerifiedGalleryUpload(owner.namespace, VerifiedGalleryMatch(
            owner.uid, item.uri, item.fingerprint, item.volumeVersion, "$digest-${item.sizeBytes}", digest,
        ))
    }

    @Test fun previewRequiresCurrentAccountAndMatchingReadableOriginalWithAVerifiedReceipt() {
        val item = photo(1)
        fun preview(
            current: List<MediaItem> = listOf(item),
            viewer: CloudManualUploadOwner = owner,
            folders: Set<String> = emptySet(),
        ) = archivePreviews(viewer, listOf(receipt(item)), current, folders)
        assertEquals(listOf(item), preview())
        assertTrue(preview(emptyList()).isEmpty())
        assertTrue(preview(viewer = owner.copy(uid = "other")).isEmpty())
        assertTrue(preview(viewer = owner.copy(namespace = CloudBackupNamespace.DEVELOPMENT)).isEmpty())
        assertTrue(preview(listOf(item.copy(volumeVersion = "new"))).isEmpty())
        assertTrue(preview(listOf(item.copy(generationModified = 2))).isEmpty())
        assertTrue(preview(listOf(item.copy(isProtected = true))).isEmpty())
        assertTrue(preview(listOf(item.copy(isTrashed = true))).isEmpty())
        assertTrue(preview(folders = setOf("DCIM/")).isEmpty())
    }

    @Test fun previewsUseReceiptOrderAndNeverFillTheRowWithUnverifiedPhotos() {
        val photos = (1L..6L).map(::photo)
        val recent = photos.take(4).reversed().map(::receipt)
        assertEquals(photos.slice(listOf(3, 2, 1)), archivePreviews(owner, recent, photos, emptySet()))
        assertEquals(listOf(photos[3]), archivePreviews(owner, recent.take(1), photos, emptySet()))
        assertTrue(archivePreviews(owner, emptyList(), photos, emptySet()).isEmpty())
    }

    @Test fun noSpaceSuggestionUntilEveryFileIsVerified() {
        val partial = backupProgress(5, listOf(VERIFIED, VERIFICATION_PENDING, QUOTA_REACHED, NETWORK_ERROR))
        assertEquals(BackupProgressSummary(1, 1, 2, 1), partial)
        assertFalse(partial.allVerified)
        assertFalse(backupProgress(0, emptyList()).allVerified)
        assertFalse(backupProgress(2, listOf(VERIFIED)).allVerified)
        assertTrue(backupProgress(2, listOf(VERIFIED, VERIFIED)).allVerified)
    }
}
