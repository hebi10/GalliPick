package com.hebi.gallipick.data.cloud

import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import kotlinx.coroutines.test.runTest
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

    @Test
    fun oversizedAndUnreadableAreVisibleButNeverUploadedOrDoubleCounted() {
        val folder = CloudAutoBackupFolder("external_primary", "DCIM/Camera/")
        val large = item(3).copy(sizeBytes = CLOUD_BACKUP_MAX_BYTES + 1)
        val failed = item(4)
        val previous = item(5)
        val results = cloudAutoBackupBatch(
            folder,
            listOf(item(1).copy(sizeBytes = CLOUD_BACKUP_MAX_BYTES - 1),
                item(2).copy(sizeBytes = CLOUD_BACKUP_MAX_BYTES), large, large, failed, previous,
                item(6).copy(sizeBytes = 0L), item(7).copy(mimeType = "image/*"),
                item(8).copy(isTrashed = true), item(9).copy(volume = "another")),
            setOf(cloudAutoBackupVersion(previous), cloudAutoBackupVersion(failed)),
            maximumOriginalBytes = 256L * 1024 * 1024,
            skipped = mapOf(cloudAutoBackupVersion(failed) to CloudAutoBackupIssue.READ_FAILED),
        )
        assertEquals(listOf(1L, 2L), results.items.map { it.id })
        assertEquals(1, results.verifiedCount)
        assertEquals(2, results.pendingCount)
        assertEquals(4, results.excluded.size)
        assertEquals(listOf(CloudAutoBackupIssue.TOO_LARGE, CloudAutoBackupIssue.READ_FAILED,
            CloudAutoBackupIssue.UNSUPPORTED, CloudAutoBackupIssue.UNSUPPORTED), results.excluded.map { it.reason })
        assertEquals(7, results.verifiedCount + results.pendingCount + results.excluded.size)
    }

    @Test
    fun aLargeVideoAloneRequiresAttentionUntilConfirmedOrTheFileIsChanged() {
        val folder = CloudAutoBackupFolder("external_primary", "DCIM/Camera/")
        val video = item(1).copy(kind = MediaKind.VIDEO, mimeType = "video/mp4", sizeBytes = 100L * 1024 * 1024)
        val blocked = cloudAutoBackupBatch(folder, listOf(video), emptySet())
        assertTrue(blocked.items.isEmpty())
        assertEquals(CloudAutoBackupIssue.TOO_LARGE, blocked.excluded.single().reason)
        val verified = setOf(cloudAutoBackupVersion(video))
        val saved = cloudAutoBackupBatch(folder, listOf(video), verified)
        assertTrue(saved.excluded.isEmpty())
        assertEquals(1, saved.verifiedCount)
        val edited = video.copy(generationModified = 5, sizeBytes = 128L)
        assertEquals(listOf(edited), cloudAutoBackupBatch(folder, listOf(edited), verified).items)
        assertEquals(CloudAutoBackupIssue.TOO_LARGE, cloudAutoBackupBatch(folder, listOf(edited),
            verified, maximumOriginalBytes = 127L).excluded.single().reason)
    }

    @Test
    fun onlyValidFilesWithinTheCurrentManualOrResumablePlanCanBeReviewed() {
        val access = CloudBackupAccess(CloudBackupNamespace.PRODUCTION, CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES,
            uploadExpiryMillis = 100L, supportsResumableTransfers = true, resumableUploadExpiryMillis = 200L,
            maximumResumableOriginalBytes = CLOUD_RESUMABLE_ORIGINAL_MAX_BYTES)
        val larger = CloudAutoBackupExclusion(item(1).copy(sizeBytes = CLOUD_BACKUP_MAX_BYTES + 1),
            CloudAutoBackupIssue.TOO_LARGE)
        assertTrue(larger.canOfferManual(access, 99L))
        assertFalse(larger.canOfferManual(access, 100L))
        assertFalse(larger.canOfferManual(CloudBackupAccess.development, 99L))
        val boundary = larger.copy(item = item(2).copy(sizeBytes = CLOUD_RESUMABLE_ORIGINAL_MAX_BYTES))
        assertTrue(boundary.canOfferManual(access, 199L))
        assertFalse(boundary.canOfferManual(access, 200L))
        assertFalse(boundary.copy(item = item(2).copy(sizeBytes = CLOUD_RESUMABLE_ORIGINAL_MAX_BYTES + 1))
            .canOfferManual(access, 99L))
        assertFalse(larger.copy(reason = CloudAutoBackupIssue.UNSUPPORTED).canOfferManual(access, 99L))
        assertFalse(larger.copy(item = item(3).copy(isTrashed = true)).canOfferManual(access, 99L))
        assertTrue(CloudAutoBackupExclusion(item(4), CloudAutoBackupIssue.READ_FAILED).canOfferManual(access, 99L))
    }

    @Test
    fun temporaryReadErrorsAreRetriedWithoutRetryingOtherFailures() = runTest {
        var attempts = 0
        val recovered = retryCloudAutoBackupRead({ true }) {
            if (++attempts == 3) CloudBackupResult.VERIFIED else CloudBackupResult.ORIGINAL_UNAVAILABLE
        }
        assertEquals(CloudBackupResult.VERIFIED, recovered)
        assertEquals(3, attempts)
        attempts = 0
        assertEquals(CloudBackupResult.ORIGINAL_UNAVAILABLE, retryCloudAutoBackupRead({ true }) {
            attempts++
            CloudBackupResult.ORIGINAL_UNAVAILABLE
        })
        assertEquals(3, attempts)
        attempts = 0
        assertEquals(CloudBackupResult.QUOTA_REACHED, retryCloudAutoBackupRead({ true }) {
            attempts++
            CloudBackupResult.QUOTA_REACHED
        })
        assertEquals(1, attempts)
        attempts = 0
        assertEquals(null, retryCloudAutoBackupRead({ attempts == 0 }) {
            attempts++
            CloudBackupResult.ORIGINAL_UNAVAILABLE
        })
        assertEquals(1, attempts)
    }

    private fun item(id: Long) = MediaItem(
        uri = "content://media/external_primary/images/media/$id", id = id,
        volume = "external_primary", displayName = "$id.jpg", kind = MediaKind.PHOTO,
        mimeType = "image/jpeg", relativePath = "DCIM/Camera/", sizeBytes = 200,
        width = 100, height = 100, durationMs = 0, dateTakenMs = id, dateAddedMs = id,
        dateModifiedMs = id, generationModified = id, volumeVersion = "current",
    )
}
