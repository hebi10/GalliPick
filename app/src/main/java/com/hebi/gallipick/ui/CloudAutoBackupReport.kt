package com.hebi.gallipick.ui

import android.database.sqlite.SQLiteException
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.hebi.gallipick.data.cloud.CloudAutoBackupBatch
import com.hebi.gallipick.data.cloud.CloudAutoBackupExclusion
import com.hebi.gallipick.data.cloud.CloudAutoBackupIssue
import com.hebi.gallipick.data.cloud.CloudAutoBackupSchedule
import com.hebi.gallipick.data.cloud.CloudAutoBackupSettings
import com.hebi.gallipick.data.cloud.CloudBackup
import com.hebi.gallipick.data.cloud.CloudBackupAccess
import com.hebi.gallipick.data.cloud.CloudBackupPhase
import com.hebi.gallipick.data.cloud.CloudBackupResult
import com.hebi.gallipick.data.cloud.canOfferManual
import com.hebi.gallipick.data.cloud.cloudAutoBackupBatch
import com.hebi.gallipick.data.cloud.cloudAutoBackupVersion
import com.hebi.gallipick.data.cloud.hasFullAutoBackupPermission
import com.hebi.gallipick.domain.MediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun CloudAutoBackupReport(
    settings: CloudAutoBackupSettings,
    schedule: CloudAutoBackupSchedule,
    items: List<MediaItem>,
    access: CloudBackupAccess,
    uid: String,
    backup: CloudBackup,
    accountLabel: String,
) {
    val consent = schedule.consent
    var batch by remember(items, access.maximumOriginalBytes) { mutableStateOf<CloudAutoBackupBatch?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(schedule, items, access.maximumOriginalBytes, retry) {
        if (batch != null) delay(300)
        failed = false
        try {
            batch = withContext(Dispatchers.IO) {
                val history = settings.processedHistory(consent) ?: return@withContext null
                cloudAutoBackupBatch(consent.folder, items, history.versions, access.maximumOriginalBytes, history.skipped) {
                    ensureActive()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
            batch = null
        }
    }
    val report = batch
    if (report == null) {
        if (failed) {
            Text("자동 백업 기록을 확인하지 못했습니다.", color = Muted)
            TextButton({ retry++ }) { Text("다시 확인") }
        } else Text("자동 백업 대상을 확인하는 중입니다.", color = Muted)
        return
    }
    Text("현재 폴더 · 보관 확인 ${report.verifiedCount}개 · 대기 ${report.pendingCount}개 · 제외 ${report.excluded.size}개",
        style = MaterialTheme.typography.bodySmall)
    val context = LocalContext.current.applicationContext
    val owner = CloudManualUploadOwner(uid, access.namespace)
    val upload = LocalCloudManualUpload.current ?: rememberCloudManualUpload()
    val active = upload.stateFor(owner)
    var show by remember(items) { mutableStateOf(false) }
    var selected by remember(items, access.maximumOriginalBytes) { mutableStateOf<CloudAutoBackupExclusion?>(null) }
    var attempted by remember { mutableStateOf<MediaItem?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    if (report.excluded.isNotEmpty()) {
        val counts = remember(report.excluded) {
            report.excluded.groupingBy { it.reason }.eachCount().entries.joinToString(" · ") {
                "${it.key.label()} ${it.value}개"
            }
        }
        Text(counts, color = Muted, style = MaterialTheme.typography.bodySmall)
        ActionButton("제외된 파일 확인", { show = true }, Modifier.fillMaxWidth())
        if (show) {
            CloudAutoBackupExclusionDialog(report.excluded, access, active?.phase == null,
                onDismiss = { show = false },
                onReview = {
                    show = false
                    selected = it
                },
            )
        }
    }
    val review = selected
    if (review != null && review in report.excluded) {
        val item = review.item
        CloudStorageChoiceDialog(
            item, accountLabel, resumeAvailable = item.sizeBytes > access.maximumOriginalBytes,
            canKeepOnlyCloud = false, lastKnownRemainingBytes = access.lastKnownRemainingBytes,
            onDismiss = { selected = null },
            onConfirm = {
                selected = null
                val latest = backup.accessFor(uid)
                if (latest?.namespace != access.namespace || !settings.matches(consent) ||
                    !hasFullAutoBackupPermission(context) || !review.canOfferManual(latest, System.currentTimeMillis())
                ) {
                    message = "계정이나 접근 권한이 바뀌었습니다. 다시 확인해 주세요."
                } else {
                    message = null
                    val started = upload.start(owner, item) { onProgress, onPhase ->
                        val result = backup.upload(item, uid, onProgress = onProgress, onPhase = onPhase)
                        if (result == CloudBackupResult.VERIFIED) {
                            try {
                                withContext(Dispatchers.IO) { settings.confirmManual(consent, cloudAutoBackupVersion(item)) }
                            } catch (_: SQLiteException) {
                                message = "파일을 보관했지만 자동 백업 기록을 갱신하지 못했습니다."
                            }
                        }
                        result
                    }
                    if (started) attempted = item
                    else message = "진행 중인 보관 작업을 마친 뒤 다시 시도해 주세요."
                }
            },
        )
    }
    val transfer = active?.takeIf { attempted?.let(it::matches) == true }
    if (message != null) CloudStatusMessage(message.orEmpty())
    else if (transfer != null) {
        val status = when (transfer.result) {
            CloudBackupResult.VERIFIED -> "클라우드 보관을 확인했습니다. 기기 원본도 유지됩니다."
            CloudBackupResult.VERIFICATION_PENDING -> "서버에서 원본을 검증하고 있습니다. 나중에 다시 확인해 주세요."
            CloudBackupResult.RATE_LIMITED -> cloudRequestLimitMessage(transfer.retryAtMs)
            CloudBackupResult.QUOTA_REACHED -> "저장공간이 부족합니다. 남은 공간을 확인해 주세요."
            CloudBackupResult.ORIGINAL_UNAVAILABLE -> "원본을 읽을 수 없습니다. 파일과 권한을 확인해 주세요."
            null -> when {
                transfer.paused -> "일시중지했습니다. 같은 파일을 선택하면 이어서 올릴 수 있습니다."
                transfer.progress != null -> "전송 중 · ${bytesLabel(transfer.progress.uploadedBytes)} / ${bytesLabel(transfer.progress.totalBytes)}"
                else -> "원본 보관을 확인하고 있습니다."
            }
            else -> "수동 보관을 확인하지 못했습니다. 같은 파일을 선택해 다시 시도해 주세요."
        }
        CloudStatusMessage(status)
        if (transfer.phase == CloudBackupPhase.UPLOADING && transfer.item.sizeBytes > access.maximumOriginalBytes) {
            TextAction("업로드 일시중지", onClick = { upload.pause(owner) })
        }
    }
}

@Composable
internal fun CloudAutoBackupExclusionDialog(
    excluded: List<CloudAutoBackupExclusion>,
    access: CloudBackupAccess,
    canStart: Boolean,
    onDismiss: () -> Unit,
    onReview: (CloudAutoBackupExclusion) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("자동 백업 제외 · ${excluded.size}개") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(excluded, key = { it.item.uri }) { exclusion ->
                    Column {
                        Text(exclusion.item.displayName, style = MaterialTheme.typography.titleSmall)
                        Text("${exclusion.reason.label()} · ${bytesLabel(exclusion.item.sizeBytes)}",
                            color = Muted, style = MaterialTheme.typography.bodySmall)
                        if (exclusion.canOfferManual(access, System.currentTimeMillis())) {
                            TextButton({ onReview(exclusion) }, enabled = canStart) { Text("수동 보관 검토") }
                        } else if (exclusion.reason != CloudAutoBackupIssue.UNSUPPORTED) {
                            Text("현재 권한 또는 파일 크기 제한으로 수동 보관할 수 없습니다.", color = Muted,
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("닫기") } },
    )
}

private fun CloudAutoBackupIssue.label(): String = when (this) {
    CloudAutoBackupIssue.TOO_LARGE -> "자동 백업 크기 초과"
    CloudAutoBackupIssue.UNSUPPORTED -> "지원하지 않는 파일"
    CloudAutoBackupIssue.READ_FAILED -> "원본 읽기 실패"
    CloudAutoBackupIssue.PREVIOUSLY_SKIPPED -> "이전 버전에서 제외"
}
