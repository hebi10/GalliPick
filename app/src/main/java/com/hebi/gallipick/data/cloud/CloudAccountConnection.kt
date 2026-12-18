package com.hebi.gallipick.data.cloud

import android.app.Activity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

internal class CloudAccountConnection(
    val session: CloudAccountSession,
    private val backupTransport: CloudBackup? = null,
    val billing: CloudBilling? = null,
    private val productionBackupAccess: CloudBackupAccessState? = null,
    val secretVault: CloudSecretVault? = null,
    val accountExit: CloudAccountExit? = null,
    val support: SupportSender? = null,
    private val getGoogleIdToken: suspend (Activity) -> String,
) {
    val backupAvailability = productionBackupAccess?.observations
    val backupPlanLookupUid = productionBackupAccess?.planLookupUid
    val storageUsage by lazy {
        CloudStorageUsageRequests(
            session,
            productionBackupAccess ?: CloudBackupAccessState(development = true) { session.account.value?.uid },
            backupTransport?.usageRevision,
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        ) { uid, detailed ->
            billing?.open(uid)?.use { if (detailed) it.loadOverviewPlan() else it.loadPlan() }
        }
    }

    val backup: CloudBackup?
        get() = backupTransport?.takeIf {
            productionBackupAccess == null ||
                session.account.value?.uid?.let(productionBackupAccess::forAccount) != null
        }

    val usesProductionBackupPlan: Boolean get() = productionBackupAccess?.development == false

    suspend fun refreshBackupAccess(uid: String) {
        if (productionBackupAccess == null || session.account.value?.uid != uid) return
        billing?.open(uid)?.use { it.loadPlan() }
    }

    suspend fun chooseAccount(activity: Activity) = session.chooseAccount { getGoogleIdToken(activity) }
}
