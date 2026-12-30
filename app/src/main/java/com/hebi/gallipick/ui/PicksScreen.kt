package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.domain.*

@Composable
internal fun PicksScreen(
    summary: PickSummary,
    open: (MediaItem) -> Unit,
    onDone: () -> Unit,
    onDeferred: () -> Unit,
    onReview: (List<MediaItem>) -> Unit,
    onArchive: (() -> Unit)?,
    title: String? = null,
) {
    var preview by remember { mutableStateOf<MediaItem?>(null) }
    val kept = summary.kept
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize(), contentPadding = PaddingValues(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GalliBrandMark(Modifier.size(34.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(title ?: if (kept.isEmpty()) "이번 검토를 마쳤어요" else "오늘 고른 사진 ${kept.size}장",
                        Modifier.weight(1f).semantics { heading() }, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.headlineSmall)
                    IconAction("닫기", Icons.Outlined.Close, onClick = onDone)
                }
                if (title == null || kept.isNotEmpty()) Text(if (title == null) "원본은 제자리에 있어요." else "기기에서 원본을 열어 볼 수 있어요.",
                    Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyLarge, color = Muted)
            }
            items(kept.chunked(3), key = { it.first().uri }) { row ->
                Row(Modifier.fillMaxWidth().heightIn(max = 400.dp).aspectRatio(1.25f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val tile: @Composable (MediaItem, Modifier) -> Unit = { photo, size ->
                        MediaThumbnail(photo, size.clip(MaterialTheme.shapes.medium)
                            .semantics { role = Role.Button }.plainClick { preview = photo },
                            contentScale = ContentScale.Crop, contentDescription = "원본 미리보기 · ${photo.displayName}")
                    }
                    tile(row.first(), Modifier.weight(1.25f).fillMaxHeight())
                    if (row.size > 1) Column(Modifier.weight(1f).fillMaxHeight(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.drop(1).forEach { tile(it, Modifier.weight(1f).fillMaxWidth()) }
                    }
                }
            }
            if (summary.deferredCount > 0) item {
                CleanupNavigationRow("보류한 사진 ${summary.deferredGroups}묶음", "${summary.deferredCount}장 · 검토함에서 이어 봐요",
                    Icons.Outlined.Schedule, "보류한 사진 보기", onDeferred)
            }
            if (summary.candidates.isNotEmpty()) item {
                val label = "정리 후보 ${summary.candidates.size}장 확인"
                CleanupNavigationRow(label, "이번에 담은 사진만 확인해요.", Icons.Outlined.Inbox, label) {
                    onReview(summary.candidates)
                }
            }
            item {
                ActionButton(if (title == null) "오늘은 여기까지" else "홈으로", onDone,
                    Modifier.fillMaxWidth().heightIn(min = 54.dp), filled = true)
                if (kept.isNotEmpty() && onArchive != null) {
                    TextAction("원본 보관 알아보기", onArchive, Modifier.fillMaxWidth())
                }
            }
        }
    }
    preview?.takeIf { it in kept }?.let { MediaPreviewDialog(it, { preview = null }, open) }
}
