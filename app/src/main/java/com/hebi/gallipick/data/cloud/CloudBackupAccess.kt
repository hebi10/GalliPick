package com.hebi.gallipick.data.cloud

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal data class CloudBackupAccess(
    val namespace: CloudBackupNamespace,
    val maximumOriginalBytes: Long,
    val uploadExpiryMillis: Long?,
    val supportsResumableTransfers: Boolean = false,
    val resumableUploadExpiryMillis: Long? = null,
    val maximumResumableOriginalBytes: Long = 0L,
    val lastKnownRemainingBytes: Long? = null,
) {
    fun allowsUpload(nowMillis: Long): Boolean = uploadExpiryMillis?.let { nowMillis < it } == true
    fun allowsResumableUpload(nowMillis: Long): Boolean =
        supportsResumableTransfers && resumableUploadExpiryMillis?.let { nowMillis < it } == true

    fun allowsManualUpload(nowMillis: Long): Boolean = allowsUpload(nowMillis) || allowsResumableUpload(nowMillis)

    fun maximumManualOriginalBytes(nowMillis: Long): Long =
        if (allowsResumableUpload(nowMillis)) maximumResumableOriginalBytes else maximumOriginalBytes

    companion object {
        val development = CloudBackupAccess(CloudBackupNamespace.DEVELOPMENT, CLOUD_BACKUP_MAX_BYTES, Long.MAX_VALUE)
    }
}

internal data class CloudSubscriptionStorageUsage(
    val usedBytes: Long,
    val quotaBytes: Long,
    val expiresAtMillis: Long,
)

private fun CloudBillingPlan.productionSubscriptionStorage(nowMillis: Long): CloudSubscriptionStorageUsage? {
    if (testPurchasesOnly || !backupAvailable || usedBytes < 0L) return null
    val productId = activeCloudProductId(nowMillis) ?: return null
    val product = productionBillingProduct(productId, activeBasePlanId.orEmpty()) ?: return null
    if (product !in products + legacyRecoveryProducts) return null
    val paidExpiry = expiresAtMs ?: return null
    val grantQuota = verifiedManualCloudQuota(nowMillis)
    if (quotaBytes != maxOf(product.quotaBytes, grantQuota)) return null
    val usageExpiry = if (grantQuota > product.quotaBytes) {
        minOf(paidExpiry, checkNotNull(manualGrantExpiresAtMs))
    } else {
        paidExpiry
    }
    return CloudSubscriptionStorageUsage(usedBytes, quotaBytes, usageExpiry)
}

internal data class CloudBackupAccessObservation(
    val uid: String,
    val access: CloudBackupAccess?,
    val mayReadCatalog: Boolean?,
    val checkFailure: Exception? = null,
    val cloudSubscriptionExpiresAtMillis: Long? = null,
    val hasConfirmedCatalogAccess: Boolean = false,
    val subscriptionStorage: CloudSubscriptionStorageUsage? = null,
) {
    fun subscriptionStorageFor(uid: String, nowMillis: Long): CloudSubscriptionStorageUsage? =
        subscriptionStorage?.takeIf { this.uid == uid && checkFailure == null && nowMillis < it.expiresAtMillis }
}

internal class CloudBackupAccessState(
    val development: Boolean = false,
    private val currentUid: () -> String?,
) {
    private val latest = MutableStateFlow<CloudBackupAccessObservation?>(null)
    val observations = latest.asStateFlow()

    fun observe(uid: String, plan: CloudBillingPlan) {
        if (currentUid() == uid) {
            val access = if (development) plan.developmentBackupAccess() else plan.productionBackupAccess()
            val nowMillis = System.currentTimeMillis()
            latest.value = CloudBackupAccessObservation(
                uid, access, mayReadCatalog = access != null && plan.cloudReadAllowed != false,
                cloudSubscriptionExpiresAtMillis = plan.expiresAtMs.takeIf {
                    plan.activeCloudProductId(nowMillis) != null
                },
                // Older server plans report stored bytes without a separate read entitlement.
                hasConfirmedCatalogAccess = development || plan.cloudReadAllowed == true ||
                    (plan.cloudReadAllowed == null && plan.usedBytes > 0L) ||
                    access?.lastKnownRemainingBytes != null,
                subscriptionStorage = if (development) null else plan.productionSubscriptionStorage(nowMillis),
            )
        }
    }

    fun observeReadCheckFailure(uid: String, error: Exception) {
        latest.update { current ->
            if (currentUid() != uid) return@update current
            val previous = current?.takeIf { it.uid == uid }
            if (previous?.mayReadCatalog == false) return@update previous.copy(subscriptionStorage = null)
            val invalidatedAccess = (error as? CloudBackupException)?.let {
                it.permissionDenied || it.result == CloudBackupResult.TEST_ACCESS_REQUIRED
            } == true
            val access = previous?.access ?: CloudBackupAccess.development.takeIf { development && previous == null }
            val observation = previous ?: CloudBackupAccessObservation(uid, access = null, mayReadCatalog = null)
            observation.copy(access = access.takeUnless { invalidatedAccess }, checkFailure = error)
        }
    }

    fun clearForAccountChange() {
        if (latest.value?.uid != currentUid()) latest.value = null
    }

    fun forAccount(uid: String): CloudBackupAccess? {
        if (currentUid() != uid) return null
        val observation = latest.value?.takeIf { it.uid == uid }
        return if (observation != null) observation.access else CloudBackupAccess.development.takeIf { development }
    }
}
