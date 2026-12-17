package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hebi.gallipick.domain.TrashOutcome

enum class CleanupResultStatus { SUCCESS, PARTIAL, CANCELED, FAILED, UNKNOWN }

data class CleanupOperationResult(
    val status: CleanupResultStatus,
    val restore: Boolean,
    val requestedCount: Int,
    val completedCount: Int = 0,
    val unchangedCount: Int = 0,
    val unknownCount: Int = 0,
    val requestedBytes: Long = 0,
    val confirmedCompletedBytes: Long = 0,
    val internalFreeBefore: Long? = null,
    val internalFreeAfter: Long? = null,
) {
    companion object {
        fun verified(outcome: TrashOutcome, restore: Boolean, requestedCount: Int, requestedBytes: Long): CleanupOperationResult {
            val status = when {
                outcome.completed > 0 && outcome.unchanged == 0 && outcome.unknown == 0 -> CleanupResultStatus.SUCCESS
                outcome.completed > 0 -> CleanupResultStatus.PARTIAL
                outcome.unknown > 0 -> CleanupResultStatus.UNKNOWN
                else -> CleanupResultStatus.FAILED
            }
            return CleanupOperationResult(status, restore, requestedCount, outcome.completed, outcome.unchanged, outcome.unknown, requestedBytes, outcome.confirmedCompletedBytes)
        }

        fun cancelled(restore: Boolean, requestedCount: Int, requestedBytes: Long) =
            CleanupOperationResult(CleanupResultStatus.CANCELED, restore, requestedCount, requestedBytes = requestedBytes)

        fun failed(restore: Boolean, requestedCount: Int, requestedBytes: Long) =
            CleanupOperationResult(CleanupResultStatus.FAILED, restore, requestedCount, requestedBytes = requestedBytes)

        fun unknown(restore: Boolean, requestedCount: Int, requestedBytes: Long) =
            CleanupOperationResult(CleanupResultStatus.UNKNOWN, restore, requestedCount, unknownCount = requestedCount, requestedBytes = requestedBytes)
    }

    val title: String
        get() = when (status) {
            CleanupResultStatus.SUCCESS -> if (restore) "파일 복원 완료" else "휴지통 이동 완료"
            CleanupResultStatus.PARTIAL -> "일부 파일만 처리 확인"
            CleanupResultStatus.CANCELED -> "작업 취소"
            CleanupResultStatus.FAILED -> "작업 완료 실패"
            CleanupResultStatus.UNKNOWN -> "파일 상태 확인 불가"
        }

    val description: String
        get() = when (status) {
            CleanupResultStatus.SUCCESS -> "파일 상태를 다시 조회해 처리 완료를 확인했습니다."
            CleanupResultStatus.PARTIAL -> "일부 항목만 처리 상태가 확인되었습니다. 남은 항목은 파일 목록에서 확인해 주세요."
            CleanupResultStatus.CANCELED -> "Android 확인을 취소했습니다. 작업을 완료한 것으로 표시하지 않습니다."
            CleanupResultStatus.FAILED -> "요청한 변경이 확인되지 않았거나 작업을 시작하지 못했습니다. 접근 권한과 파일을 확인해 주세요."
            CleanupResultStatus.UNKNOWN -> "Android 요청 후 파일 상태를 확인하지 못했습니다. 성공으로 간주하지 않으며 다시 확인이 필요합니다."
        }
}

@Composable
fun CleanupResultDialog(
    result: CleanupOperationResult,
    onDismiss: () -> Unit,
    onHome: () -> Unit,
    onNext: () -> Unit,
    onOpenTrash: (() -> Unit)? = null,
) {
    val action = if (result.restore) "복원" else "이동"
    val recovery = onOpenTrash?.takeIf {
        !result.restore && result.completedCount > 0 &&
            (result.status == CleanupResultStatus.SUCCESS || result.status == CleanupResultStatus.PARTIAL)
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BoxWithConstraints(
            Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp),
            contentAlignment = Alignment.Center,
        ) {
            val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val success = result.status == CleanupResultStatus.SUCCESS
            val dialogHeight = minOf(
                maxHeight,
                (if (success) 640.dp else 520.dp) * fontScale.coerceAtMost(1.4f),
            )
            Surface(
                Modifier.widthIn(max = 640.dp).fillMaxWidth().height(dialogHeight),
                shape = RoundedCornerShape(GalliUiMetrics.dialogCorner),
                color = AppSurface,
                tonalElevation = 0.dp,
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("정리 작업 결과", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                        IconAction("결과 닫기", Icons.Outlined.Close, onClick = onDismiss)
                    }
                    val bodyScroll = key(result) { rememberScrollState() }
                    Column(
                        Modifier.weight(1f).verticalScroll(bodyScroll)
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (success) {
                            Column(
                                Modifier.fillMaxWidth(),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                GalliIllustration(GalliScene.COMPLETE, Modifier.size(116.dp))
                                Text(result.title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                                Text(
                                    result.description, style = MaterialTheme.typography.bodySmall,
                                    color = Muted, textAlign = TextAlign.Center,
                                )
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                GalliIllustration(GalliScene.SEARCH, Modifier.size(60.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(result.title, style = MaterialTheme.typography.titleLarge)
                                    Text(result.description, style = MaterialTheme.typography.bodySmall, color = Muted)
                                }
                            }
                        }
                        Surface(shape = RoundedCornerShape(12.dp), color = Panel) {
                            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (success) Text(
                                    "${result.completedCount}개", style = MaterialTheme.typography.headlineLarge,
                                    color = Ink, modifier = Modifier.fillMaxWidth(),
                                    textAlign = TextAlign.Center,
                                )
                                Text(
                                    "요청 ${result.requestedCount}개 · 확인 완료 ${result.completedCount}개",
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.fillMaxWidth(),
                                    textAlign = if (success) TextAlign.Center else TextAlign.Start,
                                )
                                if (result.unchangedCount > 0) Text("미${action} ${result.unchangedCount}개", style = MaterialTheme.typography.bodySmall)
                                if (result.unknownCount > 0) Text("확인 불가 ${result.unknownCount}개", style = MaterialTheme.typography.bodySmall)
                                if (result.completedCount > 0) {
                                    Text(if (result.restore) "복원 확인 파일 크기" else "휴지통 이동 확인 파일 크기", style = MaterialTheme.typography.titleSmall)
                                    Text(bytesLabel(result.confirmedCompletedBytes), style = MaterialTheme.typography.headlineMedium, color = Ink)
                                }
                                Text("요청한 파일의 용량 ${bytesLabel(result.requestedBytes)}", style = MaterialTheme.typography.bodySmall, color = Muted)
                                if (result.completedCount > 0) {
                                    if (result.internalFreeBefore != null && result.internalFreeAfter != null) {
                                        Text(
                                            "내부 여유 공간 ${bytesLabel(result.internalFreeBefore)} → ${bytesLabel(result.internalFreeAfter)}",
                                            style = MaterialTheme.typography.titleSmall,
                                        )
                                        Text("작업 전후 측정값에는 다른 앱의 사용량 변화도 반영됩니다.",
                                            style = MaterialTheme.typography.bodySmall, color = Muted)
                                    } else {
                                        Text("내부 여유 공간 확인 필요", style = MaterialTheme.typography.bodySmall, color = Muted)
                                    }
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GalliIcon(Icons.Outlined.Info, null, Modifier.size(22.dp))
                            Text(
                                if (result.restore)
                                    "복원 확인 파일 크기는 Android에서 복원 상태가 재확인된 파일의 용량입니다. 요청한 전체 용량과 구분합니다."
                                else
                                    "휴지통 이동 확인 파일 크기는 상태를 재확인한 파일의 합계이며 실제 확보된 저장공간이 아닙니다. 영구 제거 전에는 여유 공간이 늘어나지 않을 수 있습니다.",
                                style = MaterialTheme.typography.bodySmall, color = Muted, modifier = Modifier.weight(1f),
                            )
                        }
                    }
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (recovery != null) {
                            ActionButton("휴지통에서 확인", recovery, Modifier.fillMaxWidth(), filled = true,
                                icon = Icons.Outlined.RestoreFromTrash)
                        }
                        val nextLabel = if (result.restore) "휴지통 확인" else "다음 정리 후보 확인"
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val stacked = maxWidth < (if (recovery != null) 300.dp else 420.dp) * fontScale
                            if (stacked) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ActionButton("홈으로", onHome, Modifier.fillMaxWidth())
                                    ActionButton(nextLabel, onNext, Modifier.fillMaxWidth(), filled = recovery == null)
                                }
                            } else {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ActionButton("홈으로", onHome, Modifier.weight(1f))
                                    ActionButton(nextLabel, onNext, Modifier.weight(1f), filled = recovery == null)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
