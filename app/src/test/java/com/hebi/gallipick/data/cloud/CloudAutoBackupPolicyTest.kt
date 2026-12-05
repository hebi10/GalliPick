package com.hebi.gallipick.data.cloud

import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudAutoBackupPolicyTest {
    @Test
    fun licenseTestConsentCannotAuthorizeLiveBackup() {
        val folder = CloudAutoBackupFolder("external_primary", "DCIM/Camera")
        val consent = CloudAutoBackupConsent(
            autoBackupOwnerKey("owner-one", CloudBackupNamespace.LICENSE_TEST), "lease", folder,
        )
        assertTrue(consent.permits("owner-one", "lease", CloudBackupNamespace.LICENSE_TEST))
        assertFalse(consent.permits("owner-one", "lease", CloudBackupNamespace.PRODUCTION))
        assertFalse(consent.permits("owner-one", "lease", CloudBackupNamespace.DEVELOPMENT))
    }

    @Test
    fun onlyTheExactlyOptedInFolderAndItsVolumeCanBeSelected() {
        val folder = CloudAutoBackupFolder("external_primary", "DCIM/Camera/")
        val allowed = item(1)
        val candidates = listOf(
            item(2).copy(relativePath = "DCIM/Camera/Private/"),
            item(3).copy(volume = "sd-card"),
            item(4).copy(relativePath = "DCIM/camera/"),
            item(5).copy(isTrashed = true),
            item(6).copy(volumeVersion = ""),
            item(7).copy(sizeBytes = 64L * 1024 * 1024 + 1),
            item(8).copy(mimeType = "image/*"),
            allowed,
        )

        assertEquals(listOf(allowed), cloudAutoBackupBatch(folder, candidates, emptySet()).items)
    }

    @Test
    fun previouslyHandledVersionsAreSkippedButChangedOriginalsAreEligible() {
        val folder = CloudAutoBackupFolder("external_primary", "DCIM/Camera/")
        val handled = item(1)
        val changed = handled.copy(generationModified = 99)
        val previousVolume = handled.copy(volumeVersion = "previous")
        val originalVersionId = cloudAutoBackupVersion(handled)

        assertNotEquals(originalVersionId, cloudAutoBackupVersion(changed))
        assertNotEquals(originalVersionId, cloudAutoBackupVersion(previousVolume))
        assertEquals(emptyList<MediaItem>(), cloudAutoBackupBatch(folder, listOf(handled), setOf(originalVersionId)).items)
        assertEquals(listOf(changed), cloudAutoBackupBatch(folder, listOf(changed), setOf(originalVersionId)).items)
    }

    @Test
    fun eachRunProcessesABoundedBatchAndKeepsEarlierFilesAheadOfNewArrivals() {
        val folder = CloudAutoBackupFolder("external_primary", "DCIM/Camera/")
        val existing = (1L..30L).map(::item)
        val first = cloudAutoBackupBatch(folder, existing.asReversed() + existing.last(), emptySet())
        assertEquals(30, first.pendingCount)
        assertEquals(existing.take(AUTO_BACKUP_BATCH_SIZE), first.items)

        val next = cloudAutoBackupBatch(folder, existing + item(31), first.items.map(::cloudAutoBackupVersion).toSet())
        assertEquals(7, next.pendingCount)
        assertEquals((25L..31L).map(::item), next.items)
    }

    @Test
    fun anExistingFullLegacyHistoryDoesNotStopNewVersions() {
        val folder = CloudAutoBackupFolder("external_primary", "DCIM/Camera/")
        val handled = (1L..512L).map(::item)
        val extra = item(513)
        val batch = cloudAutoBackupBatch(folder, handled + extra, handled.map(::cloudAutoBackupVersion).toSet())

        assertEquals(1, batch.pendingCount)
        assertEquals(listOf(extra), batch.items)
    }

    @Test
    fun previousConsentKeyRemainsValidAfterUpgrade() {
        assertEquals(
            "46476ea21dfc2b34c78f2de0ddd2655a21239a4b6dcbef2f8d558a6699e287db",
            autoBackupOwnerKey("owner-one"),
        )
    }

    @Test
    fun anotherAccountOrOldWorkCannotUseConsent() {
        val consent = CloudAutoBackupConsent(autoBackupOwnerKey("owner-one"), "current-lease",
            CloudAutoBackupFolder("external_primary", "DCIM/Camera/"))

        assertTrue(consent.permits("owner-one", "current-lease"))
        assertFalse(consent.permits("owner-two", "current-lease"))
        assertFalse(consent.permits(null, "current-lease"))
        assertFalse(consent.permits("owner-one", "obsolete-lease"))
    }

    @Test
    fun aFileMovedOutOfTheOptedInFolderCannotBeTransferredWithAnUnchangedFingerprint() {
        val original = item(1)
        val folder = CloudAutoBackupFolder("external_primary", "DCIM/Camera/")
        val moved = original.copy(relativePath = "DCIM/Private/")

        assertEquals(original.fingerprint, moved.fingerprint)
        assertTrue(matchesCloudBackupOriginal(original, original, folder))
        assertFalse(matchesCloudBackupOriginal(original, moved, folder))
        assertFalse(matchesCloudBackupOriginal(original, moved))
    }

    private fun item(id: Long) = MediaItem(
        uri = "content://media/external_primary/images/media/$id", id = id,
        volume = "external_primary", displayName = "$id.jpg", kind = MediaKind.PHOTO,
        mimeType = "image/jpeg", relativePath = "DCIM/Camera/", sizeBytes = 200,
        width = 100, height = 100, durationMs = 0, dateTakenMs = id, dateAddedMs = id,
        dateModifiedMs = id, generationModified = id, volumeVersion = "current",
    )
}
