package com.hebi.gallipick.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudBackupException
import com.hebi.gallipick.data.cloud.CloudBackupResult
import com.hebi.gallipick.data.cloud.CloudBillingException
import com.hebi.gallipick.data.cloud.CloudBillingNotice
import com.hebi.gallipick.data.cloud.CloudBillingPlan
import com.hebi.gallipick.data.cloud.activeCloudProductId
import com.hebi.gallipick.data.cloud.productionBillingProduct
import java.text.NumberFormat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal data class CloudUsageBreakdown(val verifiedBytes: Long, val reservedBytes: Long)

internal data class CloudOverviewUsage(
    val usedBytes: Long,
    val quotaBytes: Long?,
    val verifiedMediaCount: Int? = null,
    val breakdown: CloudUsageBreakdown? = null,
    val quotaLabel: String = "요금제 용량",
    val reportBreakdownStatus: Boolean = false,
) {
    val usedFraction: Double? get() = quotaBytes?.let { usedBytes.toDouble() / it }
    val remainingBytes: Long? get() = quotaBytes?.let { (it - usedBytes).coerceAtLeast(0L) }
}
internal fun cloudOverviewUsage(
    plan: CloudBillingPlan,
    production: Boolean,
    nowMillis: Long,
): CloudOverviewUsage? {
    if (!plan.enabled || plan.usedBytes < 0L || plan.quotaBytes < 0L || (production && !plan.backupAvailable)) {
        return null
    }
    val count = plan.verifiedMediaCount?.takeIf { production && it >= 0 }
    if (!production) return CloudOverviewUsage(plan.usedBytes, null, count)
    val active = plan.activeCloudProductId(nowMillis)?.let { activeId ->
        val product = productionBillingProduct(activeId, plan.activeBasePlanId.orEmpty()) ?: return null
        if (product.isStandaloneAdFree || product !in plan.products + plan.legacyRecoveryProducts) return null
        product
    }
    val paidQuota = active?.quotaBytes ?: 0L
    val manualQuota = plan.verifiedManualCloudQuota(nowMillis)
    val effectiveQuota = maxOf(paidQuota, manualQuota)
    if (effectiveQuota > 0L && effectiveQuota != plan.quotaBytes) return null
    val verified = plan.verifiedBytes
    val reserved = plan.reservedBytes
    val breakdown = if (verified != null && reserved != null &&
        verified in 0L..plan.usedBytes && reserved == plan.usedBytes - verified
    ) CloudUsageBreakdown(verified, reserved) else null
    val quotaLabel = when {
        manualQuota > paidQuota -> "제공 용량"
        plan.testPurchasesOnly -> "테스트 요금제 용량"
        else -> "요금제 용량"
    }
    return CloudOverviewUsage(plan.usedBytes, effectiveQuota.takeIf { it > 0L }, count,
        breakdown, quotaLabel, reportBreakdownStatus = true)
}

private fun CloudBillingPlan.verifiedManualCloudQuota(nowMillis: Long): Long {
    val expectedQuota = when (manualGrantKind) {
        "CLOUD_10GB" -> 10_000_000_000L
        "CLOUD_50GB" -> 50_000_000_000L
        "CLOUD_100GB" -> 100_000_000_000L
        else -> return 0L
    }
    return expectedQuota.takeIf {
        manualGrantQuotaBytes == it && manualGrantExpiresAtMs == manualAdFreeExpiresAtMs &&
            manualGrantExpiresAtMs?.let { expiry -> expiry > nowMillis } == true
    } ?: 0L
}

private sealed interface CloudOverviewUsageStatus {
    data object Loading : CloudOverviewUsageStatus
    data object AccountRestricted : CloudOverviewUsageStatus
    data object Failed : CloudOverviewUsageStatus
    data class Loaded(val usage: CloudOverviewUsage?, val checkoutPreparing: Boolean) : CloudOverviewUsageStatus
}

@Composable
internal fun CloudOverviewStorageCard(
    connection: CloudAccountConnection,
    uid: String,
    showLibraryStatus: Boolean,
) {
    val billing = connection.billing
    if (billing == null) {
        if (showLibraryStatus) CloudAccountCard { CloudStatusMessage("이 빌드에서 보관함 이용 상태를 확인할 수 없습니다.") }
        return
    }
    val production = connection.usesProductionBackupPlan
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var retry by remember(connection, uid) { mutableIntStateOf(0) }
    var status by remember(connection, uid) { mutableStateOf<CloudOverviewUsageStatus>(CloudOverviewUsageStatus.Loading) }
    val backup = connection.backup
    val usageRevision = backup?.usageRevision?.collectAsStateWithLifecycle()?.value
    val owner = backup?.accessFor(uid)?.let { CloudManualUploadOwner(uid, it.namespace) }
    val pendingVerification = owner?.let { LocalCloudManualUpload.current?.stateFor(it) }?.result ==
        CloudBackupResult.VERIFICATION_PENDING
    LaunchedEffect(connection, uid, lifecycle, retry, usageRevision, pendingVerification) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (status !is CloudOverviewUsageStatus.Loaded) status = CloudOverviewUsageStatus.Loading
            repeat(if (pendingVerification) 6 else 1) { attempt ->
                if (connection.session.account.value?.uid != uid) return@repeatOnLifecycle
                // The resumable worker runs every two minutes.
                if (attempt > 0) delay(30_000L)
                val result = try {
                    val plan = billing.open(uid).use { it.loadOverviewPlan() }
                    CloudOverviewUsageStatus.Loaded(
                        usage = cloudOverviewUsage(plan, production, System.currentTimeMillis()),
                        checkoutPreparing = production && (!plan.enabled || !plan.cloudCheckoutAllowed),
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if ((error as? CloudBackupException)?.permissionDenied == true ||
                        (error as? CloudBillingException)?.notice == CloudBillingNotice.ACCOUNT_ACCESS_REQUIRED
                    ) CloudOverviewUsageStatus.AccountRestricted else CloudOverviewUsageStatus.Failed
                }
                if (connection.session.account.value?.uid != uid) return@repeatOnLifecycle
                status = result
                if ((result as? CloudOverviewUsageStatus.Loaded)?.usage?.breakdown?.reservedBytes == 0L ||
                    result == CloudOverviewUsageStatus.AccountRestricted
                ) return@repeatOnLifecycle
            }
        }
    }
    CloudAccountCard {
        val current = status
        if ((current as? CloudOverviewUsageStatus.Loaded)?.usage == null) CloudOverviewStorageHeading()
        when (current) {
            CloudOverviewUsageStatus.Loading -> CloudStatusMessage(
                if (showLibraryStatus) "저장공간 사용량과 보관함 이용 상태를 확인하는 중입니다."
                else "저장공간 사용량을 확인하는 중입니다.",
            )
            CloudOverviewUsageStatus.AccountRestricted -> CloudStatusMessage(
                "현재 계정은 클라우드 저장공간 정보를 확인할 수 없습니다. Google 계정을 확인해 주세요.",
            )
            CloudOverviewUsageStatus.Failed -> {
                CloudStatusMessage(
                    if (showLibraryStatus) "저장공간과 보관함 정보를 불러오지 못했습니다. 연결을 확인해 주세요."
                    else "저장공간 사용량을 확인하지 못했습니다. 연결을 확인해 주세요.",
                )
                ActionButton("다시 확인", { retry++ })
            }
            is CloudOverviewUsageStatus.Loaded -> {
                if (current.checkoutPreparing) CloudStatusMessage("클라우드 요금제는 준비 중입니다.")
                if (current.usage != null) {
                    CloudOverviewStorageDetails(current.usage)
                    if (current.usage.reportBreakdownStatus && current.usage.breakdown == null) {
                        ActionButton("상세 용량 다시 확인", { retry++ })
                    }
                    if (showLibraryStatus) CloudStatusMessage("현재 계정에서 보관함을 열 수 없습니다.")
                } else if (!current.checkoutPreparing) {
                    CloudStatusMessage(
                        if (showLibraryStatus) "현재 계정에서는 저장공간과 보관함 정보를 확인할 수 없습니다."
                        else "저장공간 정보를 사용할 수 없습니다.",
                    )
                }
            }
        }
    }
}

@Composable
private fun CloudOverviewStorageHeading(summary: String? = null) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        CloudFeatureIcon(Icons.Outlined.Storage)
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("저장공간 사용량", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
            summary?.let { Text(it, color = Muted, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun CloudOverviewStorageDetails(usage: CloudOverviewUsage) {
    val context = LocalContext.current
    val used = Formatter.formatShortFileSize(context, usage.usedBytes)
    val quota = usage.quotaBytes?.let { Formatter.formatShortFileSize(context, it) }
    val fraction = usage.usedFraction

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CloudOverviewStorageHeading(if (quota == null) null else "${usage.quotaLabel} $quota")
        if (fraction != null) {
            LinearProgressIndicator(
                progress = { fraction.coerceIn(0.0, 1.0).toFloat() },
                modifier = Modifier.fillMaxWidth(),
                color = Primary,
                trackColor = Panel,
            )
        } else {
            Text("이용 중인 저장공간 요금제가 없습니다.", color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        val breakdown = usage.breakdown
        if (breakdown != null) {
            CloudUsageRow("저장 완료", Formatter.formatShortFileSize(context, breakdown.verifiedBytes))
            CloudUsageRow("업로드 예약", Formatter.formatShortFileSize(context, breakdown.reservedBytes))
        } else {
            CloudUsageRow("사용 합계", used)
            if (usage.reportBreakdownStatus) {
                Text("저장 완료 용량과 예약 용량을 아직 확인하지 못했습니다.", color = Muted,
                    style = MaterialTheme.typography.bodySmall)
            } else if (usage.usedBytes > 0L) {
                Text("백업을 위해 예약한 공간이 포함됩니다.", color = Muted,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        usage.remainingBytes?.let { remaining ->
            CloudUsageRow("남은 용량", Formatter.formatShortFileSize(context, remaining))
        }
        usage.verifiedMediaCount?.let { count ->
            Text("일반 보관함의 검증 항목 ${NumberFormat.getIntegerInstance().format(count)}개",
                color = Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun CloudUsageRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(1f), color = Muted, style = MaterialTheme.typography.bodySmall)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}
