package com.hebi.gallipick.ui

import com.hebi.gallipick.data.cloud.CloudBackupAccess
import com.hebi.gallipick.data.cloud.CloudBackupAccessObservation
import com.hebi.gallipick.data.cloud.CloudBackupNamespace
import com.hebi.gallipick.domain.CloudSpacePolicy
import com.hebi.gallipick.domain.CloudSpaceTarget
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudSpaceReviewTest {
    private val access = CloudBackupAccessObservation(
        uid = "owner",
        access = CloudBackupAccess(CloudBackupNamespace.PRODUCTION, 1024L, uploadExpiryMillis = null),
        mayReadCatalog = true,
        hasConfirmedCatalogAccess = true,
    )

    @Test
    fun readAccessDoesNotRequireAnUploadButCannotSurviveAccountChangesOrFailedChecks() {
        fun allowed(state: CloudBackupAccessObservation) =
            state.allowsCloudSpaceReview("owner", production = true, nowMillis = 100L)

        assertTrue(allowed(access))
        assertFalse(allowed(access.copy(uid = "other")))
        assertFalse(allowed(access.copy(access = null)))
        assertFalse(allowed(access.copy(mayReadCatalog = false)))
        assertFalse(allowed(access.copy(mayReadCatalog = null)))
        assertFalse(allowed(access.copy(checkFailure = IllegalStateException())))
    }

    @Test
    fun aProductionCatalogNeedsConfirmedAccessOrACurrentSubscription() {
        val unconfirmed = access.copy(hasConfirmedCatalogAccess = false)
        val paid = unconfirmed.copy(cloudSubscriptionExpiresAtMillis = 101L)

        assertFalse(unconfirmed.allowsCloudSpaceReview("owner", production = true, nowMillis = 100L))
        assertTrue(paid.allowsCloudSpaceReview("owner", production = true, nowMillis = 100L))
        assertFalse(paid.allowsCloudSpaceReview("owner", production = true, nowMillis = 101L))
        assertFalse(paid.copy(mayReadCatalog = false).allowsCloudSpaceReview("owner", true, 100L))
    }

    @Test
    fun reviewRequiresOneToFiveDistinctVerifiedCopiesIncludingWhenOlderFilesAreVisible() {
        val files = (1L..7L).map { id ->
            MediaItem("content://images/$id", id, "external_primary", "$id.jpg", MediaKind.PHOTO,
                "image/jpeg", "DCIM/", 32L, 10, 10, 0, 1L, 1L, 1L, 2L, volumeVersion = "current")
        }
        val result = CloudSpacePolicy.recommend(files, files.take(6), CloudSpaceTarget.MAXIMUM, 10_000_000_000L)
        val first = files.first()
        assertTrue(result.candidates.any { it.file == files.last() && !it.verifiedBackup })
        assertTrue(result.canReviewDeviceCopies(listOf(first)))
        assertTrue(result.canReviewDeviceCopies(files.take(5)))
        assertFalse(result.canReviewDeviceCopies(emptyList()))
        assertFalse(result.canReviewDeviceCopies(files.take(6)))
        assertFalse(result.canReviewDeviceCopies(listOf(first, first)))
        assertFalse(result.canReviewDeviceCopies(listOf(first, files.last())))
        assertFalse(result.canReviewDeviceCopies(listOf(first.copy(generationModified = 3L))))
        assertFalse(result.canReviewDeviceCopies(listOf(first.copy(volumeVersion = "changed"))))
        assertFalse(result.canReviewDeviceCopies(listOf(first.copy(isProtected = true))))
    }

    @Test
    fun missingDeviceVersionCannotBeTreatedAsAnUnchangedOriginal() {
        val unknown = listOf(MediaItem(
            "content://images/1", 1L, "external_primary", "photo.jpg", MediaKind.PHOTO,
            "image/jpeg", "DCIM/", 32L, 10, 10, 0, 1L, 1L, 1L, volumeVersion = "current",
        ))
        val result = CloudSpacePolicy.recommend(unknown, unknown, CloudSpaceTarget.MAXIMUM, 10_000_000_000L)
        assertFalse(result.canReviewDeviceCopies(unknown))
    }
}
