package com.hebi.gallipick.ui

import com.hebi.gallipick.data.cloud.CloudBillingPlan
import com.hebi.gallipick.data.cloud.GALLIPICK_RETIRED_CLOUD_PILOT
import com.hebi.gallipick.data.cloud.productionBillingProduct
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

class CloudOverviewUsageTest {
    private val product = checkNotNull(productionBillingProduct("gallipick_cloud_10gb", "monthly"))
    private val now = 1_800_000_000_000L
    private val paid = CloudBillingPlan(
        enabled = true,
        products = listOf(product),
        activeProductId = product.productId,
        activeBasePlanId = product.basePlanId,
        expiresAtMs = now + 60_000,
        quotaBytes = product.quotaBytes,
        usedBytes = 12_000_000_000L,
        backupAvailable = true,
    )

    @Test
    fun reportsTheRealRatioEvenWhenStoredBytesExceedTheNewPlanLimit() {
        val usage = checkNotNull(cloudOverviewUsage(paid, production = true, nowMillis = now))

        assertEquals(12_000_000_000L, usage.usedBytes)
        assertEquals(10_000_000_000L, usage.quotaBytes)
        assertEquals(1.2, checkNotNull(usage.usedFraction), 0.0001)
    }

    @Test
    fun reportsStorageQuotaForAnActiveAdministratorGrantWithoutAPlaySubscription() {
        val granted = CloudBillingPlan(
            enabled = true,
            backupAvailable = true,
            usedBytes = 5_000_000_000L,
            quotaBytes = 50_000_000_000L,
            manualGrantKind = "CLOUD_50GB",
            manualGrantQuotaBytes = 50_000_000_000L,
            manualGrantExpiresAtMs = now + 60_000,
            manualAdFreeExpiresAtMs = now + 60_000,
        )

        val usage = checkNotNull(cloudOverviewUsage(granted, production = true, nowMillis = now))

        assertEquals(50_000_000_000L, usage.quotaBytes)
        assertEquals(0.1, checkNotNull(usage.usedFraction), 0.0001)
    }

    @Test
    fun usesTheLargerVerifiedQuotaWhenAPlaySubscriberHasAnActiveGrant() {
        val granted = paid.copy(
            quotaBytes = 50_000_000_000L,
            manualGrantKind = "CLOUD_50GB",
            manualGrantQuotaBytes = 50_000_000_000L,
            manualGrantExpiresAtMs = now + 60_000,
            manualAdFreeExpiresAtMs = now + 60_000,
        )

        assertEquals(50_000_000_000L, cloudOverviewUsage(granted, production = true, nowMillis = now)?.quotaBytes)
        assertNull(cloudOverviewUsage(granted.copy(manualAdFreeExpiresAtMs = now), production = true, nowMillis = now))
    }

    @Test
    fun splitsAccountedBytesWithoutReleasingReservedCapacity() {
        val pending = paid.copy(usedBytes = 1_302_000_000L, verifiedBytes = 0L, reservedBytes = 1_302_000_000L)
        val reserved = checkNotNull(cloudOverviewUsage(pending, production = true, nowMillis = now))
        assertEquals(0L, reserved.breakdown?.verifiedBytes)
        assertEquals(1_302_000_000L, reserved.breakdown?.reservedBytes)
        assertEquals(8_698_000_000L, reserved.remainingBytes)

        val completed = pending.copy(verifiedBytes = 1_302_000_000L, reservedBytes = 0L)
        val saved = checkNotNull(cloudOverviewUsage(completed, production = true, nowMillis = now))
        assertEquals(1_302_000_000L, saved.breakdown?.verifiedBytes)
        assertEquals(0L, saved.breakdown?.reservedBytes)
        assertEquals(reserved.remainingBytes, saved.remainingBytes)
    }

    @Test
    fun includesBothVerifiedAndReservedBytesInTheReportedTotal() {
        val plan = paid.copy(usedBytes = 3_000_000_000L, verifiedBytes = 2_000_000_000L, reservedBytes = 1_000_000_000L)
        val usage = checkNotNull(cloudOverviewUsage(plan, production = true, nowMillis = now))

        assertEquals(3_000_000_000L, usage.usedBytes)
        assertEquals(CloudUsageBreakdown(2_000_000_000L, 1_000_000_000L), usage.breakdown)
        assertEquals(7_000_000_000L, usage.remainingBytes)
    }

    @Test
    fun hidesInvalidOrIncompleteBreakdownsAndClampsRemainingCapacity() {
        val badBreakdowns = listOf(
            paid, paid.copy(verifiedBytes = 4L), paid.copy(verifiedBytes = -1L, reservedBytes = 12_000_000_001L),
            paid.copy(verifiedBytes = Long.MAX_VALUE, reservedBytes = Long.MAX_VALUE),
            paid.copy(verifiedBytes = 4L, reservedBytes = 1L),
        )
        badBreakdowns.forEach { plan ->
            val usage = checkNotNull(cloudOverviewUsage(plan, production = true, nowMillis = now))
            assertNull(usage.breakdown)
            assertEquals(0L, usage.remainingBytes)
        }
    }

    @Test
    fun distinguishesLicenseTestQuotaAndLargerAdministratorGrant() {
        val test = checkNotNull(cloudOverviewUsage(paid.copy(testPurchasesOnly = true), production = true, nowMillis = now))
        val live = checkNotNull(cloudOverviewUsage(paid.copy(testPurchasesOnly = false), production = true, nowMillis = now))
        val manual = paid.copy(
            manualGrantKind = "CLOUD_50GB", manualGrantExpiresAtMs = now + 60_000,
            manualGrantQuotaBytes = 50_000_000_000L, manualAdFreeExpiresAtMs = now + 60_000,
            quotaBytes = 50_000_000_000L,
        )
        assertEquals("테스트 요금제 용량", test.quotaLabel)
        assertEquals("요금제 용량", live.quotaLabel)
        assertEquals("제공 용량", cloudOverviewUsage(manual, production = true, nowMillis = now)?.quotaLabel)
        assertTrue(test.reportBreakdownStatus)
    }

    @Test
    fun recognizesTheActiveAnnualPlanInTheLegacyRecoveryCatalog() {
        val annual = paid.copy(
            activeBasePlanId = "annual",
            legacyRecoveryProducts = listOf(product.copy(basePlanId = "annual")),
        )

        assertEquals(10_000_000_000L, cloudOverviewUsage(annual, production = true, nowMillis = now)?.quotaBytes)
    }

    @Test
    fun expiredAndLegacyPlansRetainUsageWithoutDisplayingAStorageQuota() {
        val expired = cloudOverviewUsage(paid.copy(expiresAtMs = now), production = true, nowMillis = now)
        val legacy = cloudOverviewUsage(paid.copy(activeProductId = GALLIPICK_RETIRED_CLOUD_PILOT,
            quotaBytes = 1_073_741_824L), production = false, nowMillis = now)

        assertEquals(12_000_000_000L, expired?.usedBytes)
        assertNull(expired?.usedFraction)
        assertEquals(12_000_000_000L, legacy?.usedBytes)
        assertNull(legacy?.quotaBytes)
    }

    @Test
    fun hidesUsageWhenServerDoesNotSupplyStorageOrWhenQuotaContradictsTheProduct() {
        assertNull(cloudOverviewUsage(paid.copy(backupAvailable = false), production = true, nowMillis = now))
        assertNull(cloudOverviewUsage(paid.copy(quotaBytes = 1_073_741_824L), production = true, nowMillis = now))
    }

    @Test
    fun reportsOnlyAValidProductionCatalogCountIncludingAnExplicitZero() {
        val empty = paid.copy(verifiedMediaCount = 0)
        val populated = paid.copy(verifiedMediaCount = 12)

        assertEquals(0, cloudOverviewUsage(empty, production = true, nowMillis = now)?.verifiedMediaCount)
        assertEquals(12, cloudOverviewUsage(populated, production = true, nowMillis = now)?.verifiedMediaCount)
        assertNull(cloudOverviewUsage(paid, production = true, nowMillis = now)?.verifiedMediaCount)
        assertNull(cloudOverviewUsage(paid.copy(verifiedMediaCount = -1), production = true, nowMillis = now)?.verifiedMediaCount)
        assertNull(cloudOverviewUsage(populated, production = false, nowMillis = now)?.verifiedMediaCount)
    }
}
