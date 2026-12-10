package com.hebi.gallipick.data.cloud

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudBillingPolicyTest {
    private val plan = CloudBillingProduct("cloud-30", "monthly", 30_000_000_000)
    private val account = "a".repeat(64)

    @Test fun onlyExactRecurringMonthlyBasePlanCanBeOffered() {
        fun match(
            productId: String = plan.productId,
            basePlanId: String = plan.basePlanId,
            offerId: String? = null,
            billingPeriod: String = "P1M",
            recurring: Boolean = true,
            priceMicros: Long = 3_900_000_000,
        ) = cloudBillingOfferMatches(plan, productId, basePlanId, offerId, billingPeriod, recurring, priceMicros)

        assertTrue(match())
        assertFalse(match(productId = "cloud-100"))
        assertFalse(match(basePlanId = "yearly"))
        assertFalse(match(offerId = "promotional"))
        assertFalse(match(billingPeriod = "P1Y"))
        assertFalse(match(recurring = false))
        assertFalse(match(priceMicros = 0))
    }

    @Test fun adFreeBasePlansAcceptOnlyTheApprovedMonthlyAndAnnualPeriods() {
        assertTrue(matchesStandaloneAdFreeOffer("gallipick_ad_free", "monthly",
            null, "P1M", true, 1_000_000L))
        assertTrue(matchesStandaloneAdFreeOffer("gallipick_ad_free", "annual",
            null, "P1Y", true, 9_900_000L))
        assertFalse(matchesStandaloneAdFreeOffer("gallipick_ad_free", "monthly",
            null, "P1Y", true, 9_900_000L))
        assertFalse(matchesStandaloneAdFreeOffer("gallipick_ad_free", "annual",
            null, "P1M", true, 1_000_000L))
        assertFalse(matchesStandaloneAdFreeOffer("unknown", "annual",
            null, "P1Y", true, 9_900_000L))
        assertFalse(matchesStandaloneAdFreeOffer("gallipick_ad_free", "annual",
            "offer", "P1Y", true, 9_900_000L))
        assertFalse(matchesStandaloneAdFreeOffer("gallipick_ad_free", "annual",
            null, "P1Y", false, 9_900_000L))
        assertFalse(matchesStandaloneAdFreeOffer("gallipick_ad_free", "annual",
            null, "P1Y", true, 0L))
    }

    @Test fun standaloneAdRemovalCheckoutRequiresExplicitEnablementForBothTerms() {
        val monthly = CloudBillingProduct(GALLIPICK_STANDALONE_AD_FREE, "monthly", 0L)
        val annual = monthly.copy(basePlanId = "annual")

        assertFalse(monthly.isAvailableForNewCheckout(adRemovalSalesEnabled = false))
        assertFalse(annual.isAvailableForNewCheckout(adRemovalSalesEnabled = false))
        assertTrue(monthly.isAvailableForNewCheckout(adRemovalSalesEnabled = true))
        assertTrue(annual.isAvailableForNewCheckout(adRemovalSalesEnabled = true))
        assertFalse(annual.copy(basePlanId = "weekly").isAvailableForNewCheckout(adRemovalSalesEnabled = true))
    }

    @Test fun closingAdRemovalSalesPreservesMonthlyCloudCheckoutAndExistingReceiptMatching() {
        val monthlyCloud = CloudBillingProduct("gallipick_cloud_10gb", "monthly", 10_000_000_000L)
        val annualAdFree = CloudBillingProduct(GALLIPICK_STANDALONE_AD_FREE, "annual", 0L)

        assertTrue(monthlyCloud.isAvailableForNewCheckout(adRemovalSalesEnabled = false))
        assertFalse(monthlyCloud.copy(basePlanId = "annual").isAvailableForNewCheckout(adRemovalSalesEnabled = false))
        assertTrue(cloudBillingPurchaseMatches(
            account, listOf(annualAdFree), account, listOf(GALLIPICK_STANDALONE_AD_FREE),
        ))
    }

    @Test fun catalogKeysDistinguishMonthlyAndAnnualWithoutGrantingStorage() {
        val monthly = CloudBillingProduct(GALLIPICK_STANDALONE_AD_FREE, "monthly", 0L)
        val annual = monthly.copy(basePlanId = "annual")
        val cloud = CloudBillingProduct("gallipick_cloud_10gb", "monthly", 10_000_000_000L)

        assertTrue(isValidCloudBillingCatalog(listOf(monthly, annual, cloud)))
        assertFalse(isValidCloudBillingCatalog(listOf(monthly, monthly, cloud)))
        assertFalse(isValidCloudBillingCatalog(listOf(monthly.copy(quotaBytes = 1L), annual)))
        assertFalse(isValidCloudBillingCatalog(listOf(monthly.copy(basePlanId = "weekly"))))
        assertFalse(isValidCloudBillingCatalog(listOf(cloud.copy(quotaBytes = 0L))))
    }

    @Test fun realOfferSelectionUsesExactStandaloneBasePlanAndBillingPeriod() {
        val monthly = CloudBillingProduct(GALLIPICK_STANDALONE_AD_FREE, "monthly", 0L)
        val annual = monthly.copy(basePlanId = "annual")
        fun matches(expected: CloudBillingProduct, quoted: CloudBillingProduct, period: String) =
            cloudBillingOfferMatches(expected, quoted.productId, quoted.basePlanId, null, period, true, 1L)

        assertTrue(matches(monthly, monthly, "P1M"))
        assertTrue(matches(annual, annual, "P1Y"))
        assertFalse(matches(monthly, annual, "P1Y"))
        assertFalse(matches(annual, annual, "P1M"))
        assertFalse(matches(annual.copy(quotaBytes = 1L), annual, "P1Y"))
    }

    @Test fun recoveryIgnoresUnrelatedOrUnboundPlayPurchases() {
        fun match(playAccount: String?, playProducts: List<String>) =
            cloudBillingPurchaseMatches(account, listOf(plan), playAccount, playProducts)

        assertTrue(match(account, listOf("cloud-30")))
        assertFalse(match("b".repeat(64), listOf("cloud-30")))
        assertFalse(match(null, listOf("cloud-30")))
        assertFalse(match(account, listOf("other-product")))
        assertFalse(match(account, listOf("cloud-30", "other-product")))
    }

    @Test fun productionCatalogAcceptsOnlyTheThreeDecimalCapacityTiers() {
        val cloud = listOf(
            CloudBillingProduct("gallipick_cloud_10gb", "monthly", 10_000_000_000L),
            CloudBillingProduct("gallipick_cloud_50gb", "annual", 50_000_000_000L),
            CloudBillingProduct("gallipick_cloud_100gb", "monthly", 100_000_000_000L),
        )
        val adFree = CloudBillingProduct(GALLIPICK_STANDALONE_AD_FREE, "annual", 0)
        assertTrue(isValidCloudBillingCatalog(cloud + adFree, production = true))
        assertFalse(isValidCloudBillingCatalog(listOf(cloud.first().copy(quotaBytes = 10L shl 30)), production = true))
        assertFalse(isValidCloudBillingCatalog(listOf(cloud.first().copy(basePlanId = "weekly")), production = true))
        assertFalse(isValidCloudBillingCatalog(listOf(plan), production = true))
        assertTrue(isValidCloudBillingCatalog(listOf(CloudBillingProduct("gallipick_cloud_pilot", "monthly", 1L shl 30))))
        assertTrue(cloud.all { isKnownGalliPickSubscription(it.productId) })
        assertFalse(isKnownGalliPickSubscription("unrelated"))
    }

    @Test fun legacyAnnualCloudCanBeRecoveredWithoutBeingOfferedAsANewPurchase() {
        val newSales = listOf(
            checkNotNull(productionBillingProduct("gallipick_ad_free", "monthly")),
            checkNotNull(productionBillingProduct("gallipick_ad_free", "annual")),
            checkNotNull(productionBillingProduct("gallipick_cloud_10gb", "monthly")),
            checkNotNull(productionBillingProduct("gallipick_cloud_50gb", "monthly")),
            checkNotNull(productionBillingProduct("gallipick_cloud_100gb", "monthly")),
        )
        val historical = listOf(
            checkNotNull(productionBillingProduct("gallipick_cloud_10gb", "annual")),
            checkNotNull(productionBillingProduct("gallipick_cloud_50gb", "annual")),
            checkNotNull(productionBillingProduct("gallipick_cloud_100gb", "annual")),
        )
        val plan = CloudBillingPlan(enabled = true, products = newSales, legacyRecoveryProducts = historical,
            obfuscatedAccountId = account)
        assertTrue(plan.products.none { it.productId == "gallipick_cloud_10gb" && it.basePlanId == "annual" })
        assertEquals(3, plan.legacyRecoveryProducts.size)
        assertTrue(cloudBillingPurchaseMatches(account, plan.products + plan.legacyRecoveryProducts,
            account, listOf("gallipick_cloud_50gb")))
        assertFalse(cloudBillingPurchaseMatches(account, plan.products + plan.legacyRecoveryProducts,
            "b".repeat(64), listOf("gallipick_cloud_50gb")))
        assertTrue(isValidCloudBillingCatalog(plan.products + plan.legacyRecoveryProducts, production = true))
    }

    @Test fun productionOriginalsRemainReadableWhileUploadRequiresActiveVerifiedStorage() {
        val product = CloudBillingProduct("gallipick_cloud_10gb", "monthly", 10_000_000_000L)
        val plan = CloudBillingPlan(
            enabled = true,
            products = listOf(product),
            activeProductId = product.productId,
            expiresAtMs = 2_000,
            quotaBytes = product.quotaBytes,
            uploadAllowed = true,
            backupAvailable = true,
            maxOriginalBytes = CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES,
            backupObjectPrefix = CloudBackupNamespace.LICENSE_TEST.objectPrefix,
        )
        val access = checkNotNull(plan.productionBackupAccess())
        assertEquals(CloudBackupNamespace.LICENSE_TEST, access.namespace)
        assertTrue(access.allowsUpload(1_999))
        assertFalse(access.allowsUpload(2_000))
        assertFalse(checkNotNull(plan.copy(activeProductId = null).productionBackupAccess()).allowsUpload(0))
        assertFalse(checkNotNull(plan.copy(uploadAllowed = false).productionBackupAccess()).allowsUpload(0))
        assertFalse(checkNotNull(plan.copy(usedBytes = product.quotaBytes).productionBackupAccess()).allowsUpload(0))
        assertNull(plan.copy(testPurchasesOnly = false).productionBackupAccess())
        assertNull(plan.copy(backupAvailable = false).productionBackupAccess())
        assertNull(plan.copy(maxOriginalBytes = CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES + 1).productionBackupAccess())

        var uid: String? = "owner-a"
        val state = CloudBackupAccessState { uid }
        state.observe("owner-a", plan)
        assertEquals(access, state.forAccount("owner-a"))
        uid = "owner-b"
        state.clearForAccountChange()
        state.observe("owner-a", plan)
        assertNull(state.forAccount("owner-b"))
        uid = "owner-a"
        assertNull(state.forAccount("owner-a"))
    }

    @Test fun backupObservationKeepsVerifiedCloudSubscriptionOnlyForItsOwner() {
        val product = checkNotNull(productionBillingProduct("gallipick_cloud_10gb", "monthly"))
        val expiry = System.currentTimeMillis() + 60_000L
        var uid = "subscriber"
        val state = CloudBackupAccessState { uid }
        val plan = CloudBillingPlan(enabled = true, products = listOf(product),
            activeProductId = product.productId, expiresAtMs = expiry, cloudReadAllowed = false)
        state.observe(uid, plan)
        assertEquals(expiry, state.observations.value?.cloudSubscriptionExpiresAtMillis)
        assertFalse(checkNotNull(state.observations.value).hasConfirmedCatalogAccess)

        state.observe(uid, plan.copy(cloudReadAllowed = true))
        state.observeReadCheckFailure(uid, cloudBackupNetworkError(CloudBackupNetworkFailure.TIMEOUT))
        assertEquals(expiry, state.observations.value?.cloudSubscriptionExpiresAtMillis)
        assertTrue(checkNotNull(state.observations.value).hasConfirmedCatalogAccess)

        uid = "ad-free"
        state.clearForAccountChange()
        state.observeReadCheckFailure(uid, cloudBackupNetworkError(CloudBackupNetworkFailure.CONNECTION))
        assertNull(state.observations.value?.cloudSubscriptionExpiresAtMillis)
        state.observe(uid, plan.copy(activeProductId = null, adFreeProductId = GALLIPICK_STANDALONE_AD_FREE,
            adFreeExpiresAtMs = expiry))
        assertNull(state.observations.value?.cloudSubscriptionExpiresAtMillis)
    }

    @Test fun storageUsageForTheCurrentSubscriberKeepsAllocatedBytesAndEffectiveCapacity() {
        val now = System.currentTimeMillis()
        val expiry = now + 60_000L
        val annual = checkNotNull(productionBillingProduct("gallipick_cloud_10gb", "annual"))
        val plan = CloudBillingPlan(
            enabled = true, backupAvailable = true, testPurchasesOnly = false,
            products = listOf(annual), activeProductId = annual.productId, activeBasePlanId = annual.basePlanId,
            expiresAtMs = expiry, usedBytes = 12_000_000_000L, quotaBytes = 10_000_000_000L,
        )
        val state = CloudBackupAccessState { "subscriber" }
        state.observe("subscriber", plan)
        val observation = checkNotNull(state.observations.value)
        val usage = checkNotNull(observation.subscriptionStorageFor("subscriber", now))
        assertEquals(12_000_000_000L, usage.usedBytes)
        assertEquals(10_000_000_000L, usage.quotaBytes)
        assertNull(observation.subscriptionStorageFor("other", now))
        assertNull(observation.subscriptionStorageFor("subscriber", expiry))

        state.observe("subscriber", plan.copy(quotaBytes = 50_000_000_000L, manualGrantKind = "CLOUD_50GB",
            manualGrantQuotaBytes = 50_000_000_000L, manualGrantExpiresAtMs = expiry,
            manualAdFreeExpiresAtMs = expiry))
        assertEquals(50_000_000_000L, state.observations.value?.subscriptionStorageFor("subscriber", now)?.quotaBytes)
    }

    @Test fun storageUsageRequiresAValidatedNonTestCloudSubscription() {
        val now = System.currentTimeMillis()
        val product = checkNotNull(productionBillingProduct("gallipick_cloud_10gb", "monthly"))
        val plan = CloudBillingPlan(
            enabled = true, backupAvailable = true, testPurchasesOnly = false,
            products = listOf(product), activeProductId = product.productId, activeBasePlanId = product.basePlanId,
            expiresAtMs = now + 60_000L, quotaBytes = product.quotaBytes,
        )
        val state = CloudBackupAccessState { "owner" }
        val ineligible = listOf(
            plan.copy(activeProductId = null, adFreeProductId = GALLIPICK_STANDALONE_AD_FREE,
                adFreeExpiresAtMs = plan.expiresAtMs),
            plan.copy(activeProductId = null, manualGrantKind = "CLOUD_10GB", manualGrantQuotaBytes = product.quotaBytes,
                manualGrantExpiresAtMs = plan.expiresAtMs, manualAdFreeExpiresAtMs = plan.expiresAtMs),
            plan.copy(expiresAtMs = now),
            plan.copy(testPurchasesOnly = true),
            plan.copy(backupAvailable = false),
            plan.copy(quotaBytes = 50_000_000_000L),
        )
        ineligible.forEach { invalid ->
            state.observe("owner", invalid)
            assertNull(state.observations.value?.subscriptionStorageFor("owner", now))
        }

        val development = CloudBackupAccessState(development = true) { "owner" }
        development.observe("owner", plan)
        assertNull(development.observations.value?.subscriptionStorageFor("owner", now))

        state.observe("owner", plan)
        assertEquals(0L, state.observations.value?.subscriptionStorageFor("owner", now)?.usedBytes)
        state.observeReadCheckFailure("owner", cloudBackupNetworkError(CloudBackupNetworkFailure.TIMEOUT))
        assertEquals(0L, state.observations.value?.subscriptionStorageFor("owner", now)?.usedBytes)
        state.observeReadCheckFailure("owner", CloudBackupException(CloudBackupResult.TEST_ACCESS_REQUIRED))
        assertNull(state.observations.value?.subscriptionStorageFor("owner", now))
    }

    @Test fun replacementsUseActualCurrentPriceAndKeepTheSameBillingPeriod() {
        val current = CloudBillingProduct("gallipick_cloud_50gb", "monthly", 50_000_000_000L)
        val smaller = CloudBillingProduct("gallipick_cloud_10gb", "monthly", 10_000_000_000L)
        val larger = CloudBillingProduct("gallipick_cloud_100gb", "monthly", 100_000_000_000L)
        val higherAnnual = larger.copy(basePlanId = "annual")
        val adFree = CloudBillingProduct(GALLIPICK_STANDALONE_AD_FREE, "monthly", 0L)
        val decision = verifiedReplacementPlan(current, listOf(current, smaller, larger, higherAnnual, adFree))

        val available = decision.replacementOffers(listOf(
            replacementQuote(larger, 10_900_000_000), replacementQuote(smaller, 1_900_000_000),
            replacementQuote(higherAnnual, 109_000_000_000), replacementQuote(current, 5_900_000_000),
            replacementQuote(adFree, 1_000_000_000),
        ), nowMillis = 100)
        assertEquals(listOf(
            "gallipick_cloud_100gb" to CloudBillingReplacementTiming.IMMEDIATE_PRORATED,
            "gallipick_cloud_10gb" to CloudBillingReplacementTiming.NEXT_RENEWAL,
            GALLIPICK_STANDALONE_AD_FREE to CloudBillingReplacementTiming.NEXT_RENEWAL,
        ), available.map { it.target.product.productId to it.timing })
        assertTrue(decision.replacementOffers(listOf(replacementQuote(larger, 5_000_000_000)), 100).isEmpty())
        assertTrue(decision.replacementOffers(listOf(replacementQuote(larger, 10_900_000_000, "USD")), 100).isEmpty())
    }

    @Test fun activeV2ReservationCanResumeWhenItAlreadyFillsThePlan() {
        val product = checkNotNull(productionBillingProduct("gallipick_cloud_100gb", "monthly"))
        val plan = CloudBillingPlan(
            enabled = true,
            products = listOf(product),
            activeProductId = product.productId,
            expiresAtMs = 2_000,
            quotaBytes = product.quotaBytes,
            usedBytes = product.quotaBytes,
            backupAvailable = true,
            maxOriginalBytes = CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES,
            backupObjectPrefix = CloudBackupNamespace.LICENSE_TEST.objectPrefix,
            supportsResumableTransfers = true,
            resumableUploadAllowed = true,
        )
        val access = checkNotNull(plan.productionBackupAccess())
        assertFalse(access.allowsUpload(1_999))
        assertTrue(access.allowsResumableUpload(1_999))
        assertTrue(access.allowsManualUpload(1_999))
        assertEquals(product.quotaBytes, access.maximumManualOriginalBytes(1_999))
        assertEquals(0L, access.lastKnownRemainingBytes)
        assertFalse(access.allowsManualUpload(2_000))
        assertFalse(checkNotNull(plan.copy(usedBytes = product.quotaBytes + 1).productionBackupAccess())
            .allowsResumableUpload(0))
        assertFalse(checkNotNull(plan.copy(supportsResumableTransfers = false).productionBackupAccess())
            .allowsResumableUpload(0))
    }

    @Test fun manualCloudGrantCanEnableBackupWithoutAPlaySubscription() {
        val expiry = System.currentTimeMillis() + 86_400_000L
        val plan = CloudBillingPlan(
            enabled = true,
            products = listOf(CloudBillingProduct("gallipick_cloud_10gb", "monthly", 10_000_000_000L)),
            manualGrantKind = "CLOUD_10GB",
            manualGrantExpiresAtMs = expiry,
            manualAdFreeExpiresAtMs = expiry,
            manualGrantQuotaBytes = 10_000_000_000L,
            quotaBytes = 10_000_000_000L,
            uploadAllowed = true,
            backupAvailable = true,
            maxOriginalBytes = CLOUD_PRODUCTION_ORIGINAL_MAX_BYTES,
            backupObjectPrefix = CloudBackupNamespace.LICENSE_TEST.objectPrefix,
        )
        assertNull(plan.activeSubscriptionProductId(System.currentTimeMillis()))
        val access = checkNotNull(plan.productionBackupAccess())
        assertTrue(access.allowsUpload(System.currentTimeMillis()))
        assertFalse(access.allowsUpload(expiry))
        assertFalse(checkNotNull(plan.copy(manualGrantKind = "AD_FREE").productionBackupAccess())
            .allowsUpload(System.currentTimeMillis()))
        assertFalse(checkNotNull(plan.copy(manualGrantQuotaBytes = 50_000_000_000L).productionBackupAccess())
            .allowsUpload(System.currentTimeMillis()))
        assertFalse(checkNotNull(plan.copy(uploadAllowed = false).productionBackupAccess())
            .allowsUpload(System.currentTimeMillis()))
    }

    @Test fun replacementRequiresFreshUnambiguousSourceAndNoScheduledChange() {
        val current = CloudBillingProduct("gallipick_cloud_10gb", "annual", 10_000_000_000L)
        val target = CloudBillingProduct("gallipick_cloud_50gb", "annual", 50_000_000_000L)
        val verified = verifiedReplacementPlan(current, listOf(current, target))
        val targetQuote = listOf(replacementQuote(target, 59_900_000_000))
        assertEquals(1, verified.replacementOffers(targetQuote, 100).size)
        for (blocked in listOf(
            verified.copy(replacementSourceAllowed = false), verified.copy(replacementSourcePrice = null),
            verified.copy(expiresAtMs = 100), verified.copy(activeBasePlanId = "monthly"),
            verified.copy(cloudCheckoutAllowed = false),
            verified.copy(adFreeProductId = GALLIPICK_STANDALONE_AD_FREE, adFreeExpiresAtMs = 200),
            verified.copy(scheduledReplacement = CloudBillingScheduledReplacement(target.productId, "annual", 200)),
        )) {
            assertTrue(blocked.replacementOffers(targetQuote, 100).isEmpty())
        }
    }

    private fun verifiedReplacementPlan(current: CloudBillingProduct, catalog: List<CloudBillingProduct>) =
        CloudBillingPlan(enabled = true, products = catalog, activeProductId = current.productId,
            activeBasePlanId = current.basePlanId, expiresAtMs = 200, cloudCheckoutAllowed = true,
            replacementSourceAllowed = true, replacementSourcePrice = CloudBillingReplacementPrice(5_900_000_000, "KRW"))

    private fun replacementQuote(product: CloudBillingProduct, price: Long, currency: String = "KRW") =
        CloudBillingOffer(product, product.productId, "Play price", price, currency)
}
