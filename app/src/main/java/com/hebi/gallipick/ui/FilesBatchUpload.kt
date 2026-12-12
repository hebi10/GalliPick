package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.data.cloud.CloudBackupResult

@Composable
internal fun BatchCloudUploadConfirmation(
    count: Int,
    canStart: Boolean,
    online: Boolean,
    accountLabel: String,
    totalBytes: Long,
    remainingBytes: Long?,
    metered: Boolean,
    onCancel: () -> Unit,
    onStart: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        containerColor = AppSurface,
        title = { Text("파일 ${count}개를 클라우드에 보관할까요?") },
        text = {
            val message = when {
                !online -> "인터넷에 연결한 뒤 다시 시도해 주세요."
                !canStart -> "파일 선택이나 보관 권한이 변경됐습니다. 다시 확인해 주세요."
                else -> "휴대폰에 있는 원본도 그대로 보관합니다."
            }
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(message)
                CloudOriginalTransferNotice(
                    accountLabel, "총 ${bytesLabel(totalBytes)}", lastKnownRemainingBytes = remainingBytes,
                )
                if (totalBytes > (remainingBytes ?: Long.MAX_VALUE)) {
                    Text("마지막으로 확인한 남은 공간보다 원본 합계가 큽니다. 일부 파일만 저장될 수 있습니다.")
                }
                if (online && metered) Text("데이터 요금이 발생할 수 있는 네트워크입니다.")
            }
        },
        confirmButton = { ActionButton("보관 시작", onStart, filled = true, enabled = canStart && online) },
        dismissButton = { TextAction("취소", onCancel) },
    )
}

@Composable
internal fun BatchCloudUploadStatus(state: CloudManualUploadBatchState, onStop: () -> Unit) {
    val succeeded = state.outcomes.count { it.result == CloudBackupResult.VERIFIED }
    val pending = state.outcomes.count { it.result == CloudBackupResult.VERIFICATION_PENDING }
    val failed = state.completed - succeeded - pending
    val summary = listOfNotNull(
        "저장 완료 ${succeeded}개",
        "검증 대기 ${pending}개".takeIf { pending > 0 },
        "실패 ${failed}개".takeIf { failed > 0 },
    ).joinToString(" · ")
    var showResults by remember(state.owner, state.items) { mutableStateOf(false) }
    val current = state.current
    val limit = state.limit
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val title = when {
                limit != null -> "파일 ${state.total - state.completed}개 보관 대기 중"
                state.running -> "선택 파일 클라우드에 보관 중"
                state.completed < state.total -> "선택 파일 보관 중지"
                else -> "선택 파일 보관 결과"
            }
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            if (state.running) ActionButton("보관 중지", onStop)
            else if (state.outcomes.isNotEmpty()) TextAction("결과 보기", { showResults = true })
        }
        if (state.running) {
            LinearProgressIndicator(progress = { state.completed.toFloat() / state.total },
                modifier = Modifier.fillMaxWidth(), color = Primary, trackColor = Panel)
            if (limit != null) {
                Text(
                    cloudRequestLimitMessage(limit.retryAtMs, limit.autoResume),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall,
                )
                Text("앱이 완전히 종료되면 남은 파일을 다시 선택해야 합니다.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
                if (limit.autoResume) TextAction("자동 재개 끄기", limit::disableAutoResume)
                else ActionButton("이어서 올리기", limit::resume, enabled = limit.ready)
            }
            current?.let { upload ->
                val currentLabel = upload.progress?.let {
                    "${bytesLabel(it.uploadedBytes)} / ${bytesLabel(it.totalBytes)}"
                }
                Text(
                    listOfNotNull(upload.item.displayName, currentLabel).joinToString(" · "),
                    color = Muted, style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Text("${state.completed}/${state.total}개 처리 · $summary",
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall, color = Muted)
    }
    if (showResults) AlertDialog(
        onDismissRequest = { showResults = false },
        containerColor = AppSurface,
        title = { Text("클라우드 보관 결과") },
        text = {
            LazyColumn(Modifier.heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(state.outcomes, key = { it.item.uri }) { outcome ->
                    Column {
                        Text(outcome.item.displayName, style = MaterialTheme.typography.bodyMedium)
                        Text(batchResultLabel(outcome.result), style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                }
            }
        },
        confirmButton = { TextAction("닫기", { showResults = false }) },
    )
}

private fun batchResultLabel(result: CloudBackupResult): String = when (result) {
    CloudBackupResult.VERIFIED -> "저장 완료"
    CloudBackupResult.VERIFICATION_PENDING -> "서버 검증 대기"
    CloudBackupResult.QUOTA_REACHED -> "클라우드 저장 용량 부족"
    CloudBackupResult.RATE_LIMITED -> "클라우드 요청 한도 도달"
    CloudBackupResult.UNSUPPORTED_MEDIA -> "지원하지 않는 형식 또는 크기"
    CloudBackupResult.ORIGINAL_UNAVAILABLE -> "휴대폰 원본을 읽을 수 없음"
    CloudBackupResult.ACCOUNT_CHANGED -> "계정이 변경됨"
    CloudBackupResult.TEST_ACCESS_REQUIRED -> "클라우드 보관 권한을 확인해 주세요"
    CloudBackupResult.NETWORK_ERROR -> "연결을 확인한 뒤 다시 시도해 주세요"
    CloudBackupResult.INTEGRITY_ERROR -> "원본 검증 실패"
    CloudBackupResult.DEVICE_STORAGE_ERROR -> "기기 저장공간을 확인해 주세요"
    CloudBackupResult.FAILED -> "보관 실패"
}
