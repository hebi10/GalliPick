package com.hebi.gallipick.ui

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hebi.gallipick.data.cloud.CloudAccountConnection
import com.hebi.gallipick.data.cloud.CloudBackupResult
import com.hebi.gallipick.data.cloud.CloudBillingPlan
import com.hebi.gallipick.data.cloud.CloudRetention
import com.hebi.gallipick.data.cloud.CloudRetentionStage
import com.hebi.gallipick.data.cloud.activeCloudProductId
import com.hebi.gallipick.data.cloud.isCloudStorageAccessDenied
import com.hebi.gallipick.data.cloud.productionBillingProduct
import com.hebi.gallipick.data.cloud.retentionNotice
import com.hebi.gallipick.data.cloud.verifiedManualCloudQuota
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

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

internal data class CloudOverviewStorageState(
    val usage: CloudOverviewUsage?,
    val checking: Boolean,
    val error: Exception?,
    val accessDenied: Boolean,
    val checkoutPreparing: Boolean,
    val retention: CloudRetention? = null,
    val lastCheckedAtMillis: Long? = null,
) {
    val canRefresh: Boolean get() = !accessDenied && (checking || usage != null || error != null)
}

@Composable
internal fun observeCloudOverviewStorage(
    connection: CloudAccountConnection,
    uid: String,
): CloudOverviewStorageState? {
    if (connection.billing == null) return null
    val storage = connection.storageUsage
    val latestObservation by storage.observations.collectAsStateWithLifecycle()
    val latestRead by storage.read.collectAsStateWithLifecycle()
    val observation = latestObservation?.takeIf { it.uid == uid }
    val read = latestRead?.takeIf { it.uid == uid }
    val detailsLoaded = observation?.storageDetailsLoaded == true
    val plan = observation?.storagePlan
    val production = connection.usesProductionBackupPlan
    val now = System.currentTimeMillis()
    val usage = plan?.let { cloudOverviewUsage(it, production, now) }
    val error = observation?.storageFailure ?: read?.failure?.takeIf { plan == null }
    val accessDenied = error?.isCloudStorageAccessDenied() == true
    LaunchedEffect(storage, uid, detailsLoaded, plan != null, accessDenied) {
        if (!accessDenied) storage.openOverview(uid)
    }
    val checking = read?.refreshing == true || read == null && !detailsLoaded && error == null
    val checkoutPreparing = production && plan != null && (!plan.enabled || !plan.cloudCheckoutAllowed)
    val retention = if (production) plan?.retentionNotice(now) else null
    return CloudOverviewStorageState(
        usage, checking, error, accessDenied, checkoutPreparing, retention,
        lastCheckedAtMillis = read?.lastCheckFor(observation)?.atMillis,
    )
}

@Composable
internal fun CloudOverviewStorageCard(
    state: CloudOverviewStorageState?,
    showLibraryStatus: Boolean,
    onRestore: (() -> Unit)? = null,
) {
    if (state == null) {
        if (showLibraryStatus) CloudAccountCard { CloudStatusMessage("이 빌드에서 보관함 이용 상태를 확인할 수 없습니다.") }
        return
    }
    val (usage, checking, error, accessDenied, checkoutPreparing) = state
    val context = LocalContext.current
    val hasUsage = !accessDenied && usage != null
    var expanded by remember(hasUsage) { mutableStateOf(false) }

    CloudAccountCard {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CloudFeatureIcon(Icons.Outlined.Storage)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("저장공간 사용량", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                if (!accessDenied && usage != null) {
                    usage.quotaBytes?.let { bytes ->
                        val quota = Formatter.formatShortFileSize(context, bytes)
                        Text("${usage.quotaLabel} $quota", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (hasUsage) {
                TextButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.heightIn(min = GalliUiMetrics.touchTarget).semantics {
                        contentDescription = "저장공간 상세 내역"
                        stateDescription = if (expanded) "펼쳐짐" else "접힘"
                    },
                ) {
                    Text(if (expanded) "접기" else "상세", color = Primary)
                    GalliIcon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null, tint = Primary)
                }
            }
        }
        when {
            accessDenied -> CloudStatusMessage(
                "현재 계정은 클라우드 저장공간 정보를 확인할 수 없습니다. Google 계정을 확인해 주세요.",
            )
            usage != null -> {
                if (checkoutPreparing) CloudStatusMessage("클라우드 요금제는 준비 중입니다.")
                val confirmed = !checking && error == null
                if (confirmed && state.retention != null) {
                    CloudRetentionNotice(state.retention, onRestore)
                }
                CloudOverviewStorageDetails(usage, confirmed, state.lastCheckedAtMillis, expanded)
                when {
                    checking -> CloudStatusMessage("저장공간 사용량을 확인하는 중입니다.")
                    error != null -> CloudStatusMessage("사용량을 다시 확인하지 못했습니다. 마지막으로 확인한 값입니다.")
                }
                if (showLibraryStatus) CloudStatusMessage("현재 계정에서 보관함을 열 수 없습니다.")
            }
            checking -> CloudStatusMessage(
                if (showLibraryStatus) "저장공간 사용량과 보관함 이용 상태를 확인하는 중입니다."
                else "저장공간 사용량을 확인하는 중입니다.",
            )
            error != null -> CloudStatusMessage(
                if (showLibraryStatus) "저장공간과 보관함 정보를 불러오지 못했습니다. 연결을 확인해 주세요."
                else "저장공간 사용량을 확인하지 못했습니다. 연결을 확인해 주세요.",
            )
            checkoutPreparing -> CloudStatusMessage("클라우드 요금제는 준비 중입니다.")
            else -> CloudStatusMessage(
                if (showLibraryStatus) "현재 계정에서는 저장공간과 보관함 정보를 확인할 수 없습니다."
                else "저장공간 정보를 사용할 수 없습니다.",
            )
        }
    }
}

@Composable
private fun CloudRetentionNotice(retention: CloudRetention, onRestore: (() -> Unit)?) {
    val canRestore = retention.canRestore(System.currentTimeMillis())
    val message = when (retention.stage) {
        CloudRetentionStage.READ_ONLY_RECOVERY -> if (canRestore) {
            "유료 이용 기간이 끝났습니다. 복원 기한까지 원본을 열람하고 복원할 수 있지만 새 백업은 제한됩니다."
        } else "복원 기한이 지났습니다. 이용 상태를 새로고침해 주세요."
        CloudRetentionStage.LOCKED_AWAITING_PURGE -> "복원 기한이 지나 원본 열람과 복원이 중지되었습니다."
        CloudRetentionStage.PURGE_DUE -> "삭제 검토 기준일이 지났습니다. 실제 삭제 여부는 확인되지 않았습니다."
    }
    CloudStatusMessage(message)
    val formatter = DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm z", Locale.KOREA).withZone(ZoneId.systemDefault())
    Text("복원 기한 ${formatter.format(Instant.ofEpochMilli(retention.recoveryEndsAtMs))}",
        color = Ink, style = MaterialTheme.typography.bodyMedium)
    Text("삭제 검토 기준일 ${formatter.format(Instant.ofEpochMilli(retention.deletionDueAtMs))}",
        color = Muted, style = MaterialTheme.typography.bodySmall)
    if (canRestore && onRestore != null) {
        ActionButton("보관함에서 복원하기", onRestore, Modifier.fillMaxWidth())
    }
}

@Composable
internal fun RefreshPendingCloudStorage(connection: CloudAccountConnection?) {
    val storage = connection?.storageUsage ?: return
    val account by connection.session.account.collectAsStateWithLifecycle()
    val observation by storage.observations.collectAsStateWithLifecycle()
    val uid = account?.uid ?: return
    val snapshot = observation?.takeIf { it.uid == uid }
    val owner = snapshot?.access?.let { CloudManualUploadOwner(uid, it.namespace) }
    val pendingItem = owner?.let { LocalCloudManualUpload.current?.stateFor(it) }
        ?.takeIf { it.result == CloudBackupResult.VERIFICATION_PENDING }?.item?.uri
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(storage, uid, pendingItem, lifecycle) {
        if (pendingItem == null) return@LaunchedEffect
        // The server may finish checking an upload after the local transfer returns.
        repeat(5) {
            delay(30_000L)
            lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
            storage.refreshOverview(uid)?.join() ?: return@LaunchedEffect
            val latest = storage.observations.value?.takeIf { it.uid == uid } ?: return@LaunchedEffect
            val verified = latest.storageFailure == null && latest.storagePlan?.reservedBytes == 0L
            if (verified || latest.storageFailure?.isCloudStorageAccessDenied() == true) {
                return@LaunchedEffect
            }
        }
    }
}

@Composable
private fun CloudOverviewStorageDetails(
    usage: CloudOverviewUsage,
    confirmed: Boolean,
    lastCheckedAtMillis: Long?,
    expanded: Boolean,
) {
    val context = LocalContext.current
    val used = Formatter.formatShortFileSize(context, usage.usedBytes)
    val fraction = usage.usedFraction

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        CloudUsageRow("사용 합계", used, emphasize = true)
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
        usage.remainingBytes?.let { remaining ->
            CloudUsageRow(
                "남은 용량", Formatter.formatShortFileSize(context, remaining),
                caution = confirmed && remaining == 0L,
            )
        }
        val breakdown = usage.breakdown
        if (breakdown == null) {
            if (usage.reportBreakdownStatus) {
                Text("저장 완료 용량과 예약 용량을 아직 확인하지 못했습니다.", color = Muted,
                    style = MaterialTheme.typography.bodySmall)
            } else if (usage.usedBytes > 0L) {
                Text("백업을 위해 예약한 공간이 포함됩니다.", color = Muted,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!expanded) return@Column
        if (breakdown != null) {
            CloudUsageRow("저장 완료", Formatter.formatShortFileSize(context, breakdown.verifiedBytes))
            CloudUsageRow("업로드 예약", Formatter.formatShortFileSize(context, breakdown.reservedBytes))
        }
        usage.verifiedMediaCount?.let { count ->
            val libraryStatus = if (confirmed && count == 0) {
                "일반 보관함에 저장된 파일이 없습니다."
            } else {
                "일반 보관함의 검증 항목 ${NumberFormat.getIntegerInstance().format(count)}개"
            }
            Text(libraryStatus, color = Muted, style = MaterialTheme.typography.bodySmall)
        }
        val lastCheck = lastCheckedAtMillis?.takeIf { it > 0L }?.let { "최근 확인 ${dateLabel(it)}" }
        Text(lastCheck ?: "최근 확인 시각을 알 수 없습니다.", color = Muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun CloudUsageRow(label: String, value: String, caution: Boolean = false, emphasize: Boolean = false) {
    val accent = if (caution) GalliTone.Caution.colors.accent else null
    val style = if (emphasize) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodySmall
    Row(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(label, Modifier.weight(1f), color = accent ?: if (emphasize) Ink else Muted, style = style)
        Text(value, color = accent ?: Ink, style = style)
    }
}
