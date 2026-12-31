package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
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
    val historyId: String? = null,
) {
    companion object {
        fun verified(outcome: TrashOutcome, restore: Boolean, requestedCount: Int, requestedBytes: Long): CleanupOperationResult {
            val reported = outcome.completed.toLong() + outcome.unchanged + outcome.unknown
            if (requestedCount < 0 || outcome.completed < 0 || outcome.unchanged < 0 || outcome.unknown < 0 ||
                reported > requestedCount || outcome.confirmedCompletedBytes !in 0L..requestedBytes ||
                (outcome.completed == 0 && outcome.confirmedCompletedBytes != 0L)
            ) return unknown(restore, requestedCount.coerceAtLeast(0), requestedBytes.coerceAtLeast(0))

            // Absence of a row is not proof that Android moved it.
            val unknown = outcome.unknown + (requestedCount - reported.toInt())
            val status = when {
                requestedCount > 0 && outcome.completed == requestedCount -> CleanupResultStatus.SUCCESS
                outcome.completed > 0 -> CleanupResultStatus.PARTIAL
                unknown > 0 -> CleanupResultStatus.UNKNOWN
                else -> CleanupResultStatus.FAILED
            }
            return CleanupOperationResult(status, restore, requestedCount, outcome.completed, outcome.unchanged,
                unknown, requestedBytes, outcome.confirmedCompletedBytes)
        }

        fun cancelled(restore: Boolean, requestedCount: Int, requestedBytes: Long) =
            CleanupOperationResult(CleanupResultStatus.CANCELED, restore, requestedCount, requestedBytes = requestedBytes)

        fun failed(restore: Boolean, requestedCount: Int, requestedBytes: Long) =
            CleanupOperationResult(CleanupResultStatus.FAILED, restore, requestedCount, requestedBytes = requestedBytes)

        fun unknown(restore: Boolean, requestedCount: Int, requestedBytes: Long) =
            CleanupOperationResult(CleanupResultStatus.UNKNOWN, restore, requestedCount, unknownCount = requestedCount, requestedBytes = requestedBytes)
    }

    val fullyConfirmed: Boolean get() = status == CleanupResultStatus.SUCCESS && requestedCount > 0 &&
        completedCount == requestedCount && unchangedCount == 0 && unknownCount == 0 &&
        confirmedCompletedBytes in 0L..requestedBytes

    private val displayedStatus: CleanupResultStatus get() =
        if (status == CleanupResultStatus.SUCCESS && !fullyConfirmed) CleanupResultStatus.UNKNOWN else status

    val title: String
        get() = when (displayedStatus) {
            CleanupResultStatus.SUCCESS -> if (restore) "${completedCount}개를 복원했어요" else "${completedCount}개를 휴지통에 옮겼어요"
            CleanupResultStatus.PARTIAL -> "일부 파일만 처리 확인"
            CleanupResultStatus.CANCELED -> "작업 취소"
            CleanupResultStatus.FAILED -> "작업 완료 실패"
            CleanupResultStatus.UNKNOWN -> "파일 상태 확인 불가"
        }

    val description: String
        get() = when (displayedStatus) {
            CleanupResultStatus.SUCCESS -> title
            CleanupResultStatus.PARTIAL -> "확인된 파일만 집계했어요. 나머지는 기기에서 다시 확인해 주세요."
            CleanupResultStatus.CANCELED -> "Android 확인을 취소했어요."
            CleanupResultStatus.FAILED -> "요청한 변경을 확인하지 못했어요. 파일과 접근 권한을 확인해 주세요."
            CleanupResultStatus.UNKNOWN -> if (restore) "복원 결과를 확인하지 못했어요." else "이동 결과를 확인하지 못했어요."
        }
}

@Composable
fun CleanupResultDialog(
    result: CleanupOperationResult,
    onDismiss: () -> Unit,
    onHome: () -> Unit,
    onNext: () -> Unit,
    onOpenTrash: (() -> Unit)? = null,
    onOpenHistory: ((String) -> Unit)? = null,
    hasNext: Boolean = false,
    onCheckStatus: (() -> Unit)? = null,
) {
    val success = result.fullyConfirmed
    val confirmed = success || (result.status == CleanupResultStatus.PARTIAL && result.completedCount > 0)
    val action = if (result.restore) "복원" else "이동"
    val history = result.historyId?.takeIf { it.isNotBlank() && !result.restore && confirmed }
    val showNext = result.restore || (hasNext && confirmed)
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = AppSurface) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
                val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
                val compact = maxHeight < 440.dp * fontScale
                val wide = maxWidth >= 460.dp * fontScale
                val illustrationSize = when {
                    maxHeight >= 760.dp * fontScale -> 216.dp
                    maxHeight >= 680.dp * fontScale -> 176.dp
                    else -> 140.dp
                }
                Column(Modifier.widthIn(max = 640.dp).fillMaxSize().padding(horizontal = 16.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        IconAction("결과 닫기", Icons.Outlined.Close, onClick = onDismiss)
                        if (wide || !compact) GalliBrandMark(Modifier.size(30.dp))
                        Text("정리 결과", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    }
                    val scroll = key(result) { rememberScrollState() }
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll).padding(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (success) {
                            if (!compact && !result.restore) GalliIllustration(GalliScene.COMPLETE,
                                Modifier.size(illustrationSize)
                                    .align(Alignment.CenterHorizontally))
                            Text(result.title, Modifier.fillMaxWidth().semantics { heading() },
                                style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
                        } else {
                            Text(result.title, style = MaterialTheme.typography.headlineMedium)
                            Text(result.description, style = MaterialTheme.typography.bodyMedium, color = Muted)
                        }
                        if (result.unchangedCount > 0 || result.unknownCount > 0) {
                            val counts = buildList {
                                if (confirmed) add("${result.completedCount}개 $action")
                                if (result.unchangedCount > 0) add("${result.unchangedCount}개 실패")
                                if (result.unknownCount > 0) add("${result.unknownCount}개 확인 필요")
                            }
                            Text(counts.joinToString(" · "), style = MaterialTheme.typography.titleMedium)
                        }
                        if (!success) Text("요청 ${result.requestedCount}개 · 확인 완료 ${if (confirmed) result.completedCount else 0}개",
                            style = MaterialTheme.typography.bodyMedium)
                        if (confirmed) {
                            CleanupResultMeasure(if (result.restore) "복원한 파일" else "옮긴 파일",
                                bytesLabel(result.confirmedCompletedBytes))
                            if (result.internalFreeAfter != null) {
                                CleanupResultMeasure("현재 남은 공간", bytesLabel(result.internalFreeAfter))
                                if (result.internalFreeBefore != null) {
                                    Text("내부 여유 공간 ${bytesLabel(result.internalFreeBefore)} → ${bytesLabel(result.internalFreeAfter)}",
                                        style = MaterialTheme.typography.bodySmall, color = Muted)
                                    Text("다른 앱의 사용량 변화도 포함돼요.", style = MaterialTheme.typography.bodySmall, color = Muted)
                                }
                            } else {
                                Text("내부 여유 공간 확인 필요", style = MaterialTheme.typography.bodySmall, color = Muted)
                            }
                            if (!result.restore) Text(
                                "옮긴 파일의 크기는 실제 확보된 저장공간이 아닙니다. 여유 공간은 바로 늘지 않을 수 있어요.",
                                style = MaterialTheme.typography.bodyMedium, color = Muted)
                        }
                        if (!success) Text("요청한 파일의 용량 ${bytesLabel(result.requestedBytes)}",
                            style = MaterialTheme.typography.bodySmall, color = Muted)
                        if (confirmed && !result.restore) {
                            when {
                                history != null && onOpenHistory != null -> {
                                    ActionButton("정리 기록과 복원", { onOpenHistory(history) }, Modifier.fillMaxWidth(),
                                        icon = Icons.Outlined.RestoreFromTrash)
                                    Text("기기 휴지통에서 상태를 확인한 파일만 복원할 수 있어요.",
                                        style = MaterialTheme.typography.bodyMedium, color = Muted)
                                }
                                onOpenTrash != null -> ActionButton("휴지통에서 확인", onOpenTrash,
                                    Modifier.fillMaxWidth(), icon = Icons.Outlined.RestoreFromTrash)
                            }
                        }
                        if (onCheckStatus != null && (result.unknownCount > 0 ||
                                result.status == CleanupResultStatus.UNKNOWN ||
                                (result.status == CleanupResultStatus.SUCCESS && !success))) {
                            ActionButton("기기 휴지통 다시 확인", onCheckStatus, Modifier.fillMaxWidth())
                        }
                        if (compact && !wide && showNext) TextAction("홈으로", onHome, Modifier.fillMaxWidth())
                    }
                    val nextLabel = if (result.restore) "휴지통 확인" else "다음 정리 후보 확인"
                    val footer = Modifier.fillMaxWidth().padding(vertical = 8.dp)
                    if (showNext && wide) {
                        Row(footer, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ActionButton("홈으로", onHome, Modifier.weight(1f))
                            ActionButton(nextLabel, onNext, Modifier.weight(1f).heightIn(min = 52.dp), filled = true)
                        }
                    } else {
                        Column(footer) {
                            ActionButton(if (showNext) nextLabel else "오늘은 여기까지",
                                if (showNext) onNext else onHome, Modifier.fillMaxWidth().heightIn(min = 52.dp), filled = true)
                            if (showNext && !compact) TextAction("홈으로", onHome, Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CleanupResultMeasure(label: String, value: String) {
    HorizontalDivider(color = Line)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, Modifier.padding(end = 8.dp), style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}
