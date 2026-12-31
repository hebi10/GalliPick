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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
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
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val inset = 18.dp
        val doneHeight = 54.dp
        val singleSummary = title == null && kept.size in 1..3 && onArchive != null
        val spacing = if (singleSummary) GalliUiMetrics.cardSpacing else 14.dp
        val photoHeight = if (singleSummary) {
            // Budget for the header, original-file notice, review rows and both actions.
            // Keep the list scrollable if text wraps or the window is too short.
            val rows = (if (summary.deferredCount > 0) 1 else 0) + (if (summary.candidates.isNotEmpty()) 1 else 0)
            val notice = with(LocalDensity.current) { MaterialTheme.typography.bodyMedium.lineHeight.toDp() }
            val controls = GalliUiMetrics.touchTarget * 2 + doneHeight + notice + CleanupNavigationRowHeight * rows
            (maxHeight - inset * 2 - controls - spacing * (3 + rows)).coerceAtLeast(240.dp)
        } else Dp.Infinity
        LazyColumn(Modifier.widthIn(max = 720.dp).fillMaxSize(), contentPadding = PaddingValues(inset),
            verticalArrangement = Arrangement.spacedBy(spacing)) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    GalliBrandMark(Modifier.size(34.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(title ?: if (kept.isEmpty()) "이번 검토를 마쳤어요" else "오늘 고른 사진 ${kept.size}장",
                        Modifier.weight(1f).semantics { heading() }, fontWeight = FontWeight.Bold,
                        style = MaterialTheme.typography.titleLarge)
                    IconAction("닫기", Icons.Outlined.Close, onClick = onDone)
                }
                if (title != null && kept.isNotEmpty()) Text("기기에서 원본을 열어 볼 수 있어요.",
                    Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyLarge, color = Muted)
            }
            items(kept.chunked(3), key = { it.first().uri }) { row ->
                PickedPhotos(row, photoHeight) { preview = it }
            }
            if (title == null) item {
                Text("원본은 제자리에 있어요.", style = MaterialTheme.typography.bodyMedium, color = Muted)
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
                    Modifier.fillMaxWidth().heightIn(min = doneHeight), filled = true)
                if (kept.isNotEmpty() && onArchive != null) {
                    TextAction("원본 보관 알아보기", onArchive, Modifier.fillMaxWidth())
                }
            }
        }
    }
    preview?.takeIf { it in kept }?.let { MediaPreviewDialog(it, { preview = null }, open) }
}

@Composable
private fun PickedPhotos(photos: List<MediaItem>, maxHeight: Dp, onPreview: (MediaItem) -> Unit) {
    val first = photos.first()
    val aspect = if (first.width > 0 && first.height > 0) first.width.toFloat() / first.height else 1f
    val gap = 6.dp
    val gutter = Arrangement.spacedBy(gap)
    val tile: @Composable (MediaItem, Modifier) -> Unit = { photo, size ->
        MediaThumbnail(photo, size.clip(MaterialTheme.shapes.medium)
            .semantics {
                role = Role.Button
                contentDescription = "원본 미리보기 · ${photo.displayName}"
            }.plainClick { onPreview(photo) },
            contentScale = ContentScale.Fit, contentDescription = null)
    }
    if (photos.size == 1 || aspect >= 1f) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = gutter, horizontalAlignment = Alignment.CenterHorizontally) {
            val leadHeight = if (photos.size == 1) maxHeight else (maxHeight - gap) * .66f
            tile(first, Modifier.heightIn(max = minOf(440.dp, leadHeight)).aspectRatio(aspect.coerceIn(.5f, 2.4f)))
            if (photos.size > 1) {
                Row(Modifier.fillMaxWidth().heightIn(max = (maxHeight - gap) * .34f), horizontalArrangement = gutter) {
                    photos.drop(1).forEach { photo ->
                        tile(photo, Modifier.weight(1f).wrapContentWidth().aspectRatio(if (photos.size == 2) 2f else 1.3f))
                    }
                }
            }
        }
    } else {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            Row(Modifier.heightIn(max = minOf(520.dp, maxHeight)).aspectRatio((aspect * 1.8f).coerceIn(1f, 1.55f)),
                horizontalArrangement = gutter) {
                tile(first, Modifier.weight(1.25f).fillMaxHeight())
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = gutter) {
                    photos.drop(1).forEach { tile(it, Modifier.weight(1f).fillMaxWidth()) }
                }
            }
        }
    }
}
