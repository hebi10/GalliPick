package com.hebi.gallipick.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.domain.CleanupHistoryAction
import com.hebi.gallipick.domain.CleanupHistoryEntry
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val historyDateFormat = DateTimeFormatter.ofPattern("yyyy년 M월 d일 EEEE", Locale.KOREA)
private val historyTimeFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.KOREA)

@Composable
internal fun CleanupHistoryScreen(
    entries: List<CleanupHistoryEntry>,
    onBack: () -> Unit,
    onDelete: (String) -> Unit,
    onClear: () -> Unit,
    onOpenTrash: (() -> Unit)? = null,
) {
    var deleteId by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()
    val historyByDate = remember(entries, zone) {
        entries.sortedByDescending(CleanupHistoryEntry::occurredAtMs).groupBy { entry ->
            Instant.ofEpochMilli(entry.occurredAtMs).atZone(zone).toLocalDate()
        }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxSize().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction("정리로 돌아가기", Icons.AutoMirrored.Outlined.ArrowBack, onClick = onBack)
                Text("정리 기록", style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f).semantics { heading() })
                if (entries.isNotEmpty()) {
                    HistoryOptions(
                        description = "정리 기록 더보기",
                        actionLabel = "전체 기록 삭제",
                        onDelete = { confirmClear = true },
                    )
                }
            }
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                if (entries.isNotEmpty() || onOpenTrash != null) {
                    item("overview") {
                        FlowRow(
                            Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (entries.isNotEmpty()) {
                                Text("총 ${entries.size}건", Modifier.align(Alignment.CenterVertically),
                                    style = MaterialTheme.typography.titleMedium)
                            }
                            if (onOpenTrash != null) {
                                ActionButton("휴지통·복원", onOpenTrash, icon = Icons.Outlined.RestoreFromTrash)
                            }
                        }
                    }
                }
                if (entries.isEmpty()) {
                    item("empty") {
                        EmptyState("정리 기록이 없습니다", "확인된 휴지통 이동이나 복원 작업이 이곳에 표시됩니다.")
                    }
                }
                historyByDate.forEach { (date, records) ->
                    item("date-$date") {
                        Text(
                            historyDateFormat.format(date),
                            Modifier.padding(top = 16.dp, bottom = 4.dp)
                                .testTag("cleanup-history-date-$date").semantics { heading() },
                            color = Ink, style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    itemsIndexed(records, key = { _, entry -> "record-${entry.id}" }) { index, entry ->
                        CleanupHistoryRow(entry, zone, onDelete = { deleteId = entry.id })
                        if (index < records.lastIndex) HorizontalDivider(color = Line)
                    }
                }
            }
        }
    }
    if (deleteId != null) {
        AlertDialog(
            onDismissRequest = { deleteId = null },
            shape = RoundedCornerShape(GalliUiMetrics.dialogCorner),
            containerColor = AppSurface,
            title = { Text("정리 기록 삭제") },
            text = { Text("선택한 작업의 기록을 지웁니다. 사진과 동영상은 그대로 보관합니다.") },
            confirmButton = {
                ActionButton(
                    "삭제 확인",
                    onClick = {
                        val id = deleteId
                        deleteId = null
                        if (id != null) onDelete(id)
                    },
                    filled = true, tone = GalliTone.Destructive,
                )
            },
            dismissButton = { TextAction("취소", { deleteId = null }) },
        )
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            shape = RoundedCornerShape(GalliUiMetrics.dialogCorner),
            containerColor = AppSurface,
            title = { Text("전체 정리 기록 삭제") },
            text = { Text("기기에 저장된 정리 기록 ${entries.size}건을 모두 지웁니다. 사진과 동영상은 그대로 보관합니다.") },
            confirmButton = {
                ActionButton(
                    "전체 삭제 확인",
                    onClick = {
                        confirmClear = false
                        onClear()
                    },
                    enabled = entries.isNotEmpty(), filled = true, tone = GalliTone.Destructive,
                )
            },
            dismissButton = { TextAction("취소", { confirmClear = false }) },
        )
    }
}

@Composable
private fun CleanupHistoryRow(entry: CleanupHistoryEntry, zone: ZoneId, onDelete: () -> Unit) {
    val restore = entry.action == CleanupHistoryAction.RESTORE
    val title = if (restore) "파일 복원" else "휴지통 이동"
    val action = if (restore) "복원" else "이동"
    val confirmed = "${entry.confirmedCount}개 $action"
    val result = if (entry.confirmedCount < entry.requestedCount) {
        "요청 ${entry.requestedCount}개 중 $confirmed"
    } else confirmed
    val amount = if (restore) "복원한 파일 용량" else "옮긴 파일 용량"
    val time = historyTimeFormat.format(Instant.ofEpochMilli(entry.occurredAtMs).atZone(zone))

    Row(
        Modifier.fillMaxWidth().testTag("cleanup-history-entry-${entry.id}").padding(vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.padding(top = 6.dp).size(36.dp).background(Panel, RoundedCornerShape(GalliUiMetrics.buttonCorner)),
            contentAlignment = Alignment.Center) {
            GalliIcon(if (restore) Icons.Outlined.Restore else Icons.Outlined.DeleteOutline, null,
                Modifier.size(20.dp), tint = Ink)
        }
        Column(
            Modifier.weight(1f).padding(start = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                HistoryOptions(
                    description = "$title 기록 더보기",
                    actionLabel = "기록 삭제",
                    onDelete = onDelete,
                    modifier = Modifier.testTag("cleanup-history-entry-options-${entry.id}"),
                )
            }
            Text(result, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("$amount ${bytesLabel(entry.confirmedBytes)}", color = Muted, style = MaterialTheme.typography.bodySmall)
                Text(time, color = Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun HistoryOptions(
    description: String,
    actionLabel: String,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconAction(description, Icons.Outlined.MoreVert, modifier) { expanded = true }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(actionLabel) },
                onClick = {
                    expanded = false
                    onDelete()
                },
            )
        }
    }
}
