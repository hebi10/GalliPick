package com.hebi.gallipick.data.cloud

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudRetentionTest {
    private val small = checkNotNull(productionBillingProduct("gallipick_cloud_10gb", "monthly"))
    private val large = checkNotNull(productionBillingProduct("gallipick_cloud_50gb", "monthly"))
    private val active = CloudBillingPlan(
        enabled = true, backupAvailable = true, products = listOf(small, large),
        activeProductId = large.productId, expiresAtMs = 1000,
        usedBytes = 32_000_000_000L, quotaBytes = large.quotaBytes,
    )

    @Test fun missingUnknownAndInconsistentWindowsDoNotInventDeadlines() {
        listOf(null, "PAID", "NO_VERIFIED_CLOUD_EXPIRY", "ACCOUNT_DELETION_REQUESTED", "UNKNOWN").forEach {
            assertNull(cloudRetention(it, 2000, 3000))
        }
        assertNull(cloudRetention("READ_ONLY_RECOVERY", null, 3000))
        assertNull(cloudRetention("READ_ONLY_RECOVERY", 2000, null))
        assertNull(cloudRetention("READ_ONLY_RECOVERY", -1, 3000))
        assertNull(cloudRetention("READ_ONLY_RECOVERY", 3000, 2000))
    }

    @Test fun recoveryRequiresServerReadPermissionAndEndsAtTheExclusiveDeadline() {
        val retention = checkNotNull(cloudRetention("READ_ONLY_RECOVERY", 2000, 3000))
        assertEquals(2000L, retention.recoveryEndsAtMs)
        assertEquals(3000L, retention.deletionDueAtMs)
        val expired = active.copy(activeProductId = null, retention = retention, cloudReadAllowed = true)
        assertEquals(retention, expired.retentionNotice(1500))
        assertTrue(retention.canRestore(1999))
        assertFalse(retention.canRestore(2000))
        assertNull(expired.copy(cloudReadAllowed = false).retentionNotice(1500))
        assertNull(expired.copy(cloudReadAllowed = null).retentionNotice(1500))
        assertNull(active.copy(retention = retention, cloudReadAllowed = true).retentionNotice(500))
        assertNull(expired.withGrantUntil(2000).retentionNotice(1500))
    }

    @Test fun lockedAndReviewStatesNeverPermitRecovery() {
        for (status in listOf("LOCKED_AWAITING_PURGE", "PURGE_DUE")) {
            val retention = checkNotNull(cloudRetention(status, 2000, 3000))
            val plan = active.copy(activeProductId = null, retention = retention, cloudReadAllowed = false)
            assertEquals(status, plan.retentionNotice(2500)?.stage?.name)
            assertFalse(retention.canRestore(1000))
        }
    }

    @Test fun downgradeIncludesReservedBytesAndRespectsGrantsRemainingAtRenewal() {
        assertEquals(22_000_000_000L, active.downgradeExcessBytes(small, 1000))
        assertEquals(0L, active.copy(usedBytes = small.quotaBytes).downgradeExcessBytes(small, 1000))
        assertNull(active.copy(usedBytes = large.quotaBytes + 1).downgradeExcessBytes(large, 1000))
        assertNull(active.copy(usedBytes = small.quotaBytes - 1).downgradeExcessBytes(small, 1000))
        assertNull(active.withGrantUntil(1001).downgradeExcessBytes(small, 1000))
        assertEquals(22_000_000_000L, active.withGrantUntil(1000).downgradeExcessBytes(small, 1000))
        val noCloud = checkNotNull(productionBillingProduct(GALLIPICK_STANDALONE_AD_FREE, "monthly"))
        assertEquals(active.usedBytes, active.downgradeExcessBytes(noCloud, 1000))
    }

    private fun CloudBillingPlan.withGrantUntil(end: Long) = copy(
        manualGrantKind = "CLOUD_50GB", manualGrantQuotaBytes = large.quotaBytes,
        manualGrantExpiresAtMs = end, manualAdFreeExpiresAtMs = end,
    )
}
