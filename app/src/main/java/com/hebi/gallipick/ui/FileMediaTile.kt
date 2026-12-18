package com.hebi.gallipick.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.domain.DateField
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.PhotoOcrIndexPolicy
import com.hebi.gallipick.domain.SelectionPolicy
import com.hebi.gallipick.domain.SortField

@Composable
internal fun <T> FileSectionHeader(
    group: FileSection<T>,
    field: DateField,
    selection: FileSectionSelection?,
    device: (T) -> MediaItem?,
) {
    val includesAddedDate = remember(group, field) {
        group.isDate && field == DateField.CAPTURED && group.items.any { entry ->
            device(entry)?.let { it.dateTakenMs <= 0 && it.dateAddedMs > 0 } == true
        }
    }
    // Index only composed headers during multi-select. Count changes only inspect the selection.
    val candidates = if (selection == null) emptyMap() else remember(group.items) {
        group.items.asSequence().mapNotNull(device).filter { !it.isTrashed && it.canTrash() }
            .associateBy { it.uri }
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = GalliUiMetrics.touchTarget).padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(group.title, modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleSmall, color = Ink)
            if (includesAddedDate) {
                Text("촬영 정보가 없는 기기 파일은 추가일 기준", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
        if (selection != null && candidates.isNotEmpty()) {
            SectionCheckbox(group.title, group.items.size, candidates, selection)
        } else {
            Text("${group.items.size}개", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

@Composable
private fun SectionCheckbox(
    title: String,
    count: Int,
    candidates: Map<String, MediaItem>,
    selection: FileSectionSelection,
) {
    val selected = selection.selected.filterTo(mutableSetOf()) { it in candidates }
    val remaining = (SelectionPolicy.MAX_SELECTION_SIZE - selection.selected.size).coerceAtLeast(0)
    val state = when (selected.size) {
        0 -> ToggleableState.Off
        candidates.size -> ToggleableState.On
        else -> ToggleableState.Indeterminate
    }
    val clear = state == ToggleableState.On || (remaining == 0 && selected.isNotEmpty())
    val limited = remaining in 1 until (candidates.size - selected.size)
    val label = when {
        clear -> "선택 해제"
        remaining == 0 -> "선택 한도 도달"
        limited -> "${remaining}개 추가 선택"
        else -> "전체 선택"
    }
    Column(Modifier.widthIn(max = 112.dp), horizontalAlignment = Alignment.End) {
        Text("${count}개", style = MaterialTheme.typography.bodySmall, color = Muted)
        if (limited) Text("${remaining}개 추가 가능", style = MaterialTheme.typography.labelSmall, color = Primary)
        else if (count > candidates.size) {
            Text("선택 가능 ${candidates.size}개", style = MaterialTheme.typography.labelSmall, color = Muted)
        }
    }
    TriStateCheckbox(
        state = state,
        enabled = clear || remaining > 0,
        modifier = Modifier.size(GalliUiMetrics.touchTarget).semantics {
            contentDescription = "$title 묶음 $label"
            stateDescription = "선택 가능한 ${candidates.size}개 중 ${selected.size}개 선택됨"
        },
        onClick = {
            if (clear) selection.remove(selected)
            else if (remaining > 0) {
                selection.add(candidates.values.asSequence().filterNot { it.uri in selected }.take(remaining).toList())
            }
        },
    )
}

@Composable
internal fun MediaTile(
    item: MediaItem,
    selected: Boolean,
    toggle: () -> Unit,
    onOpen: () -> Unit,
    sortField: SortField,
    listView: Boolean = false,
    dateMs: Long = item.capturedAt,
    tabletGrid: Boolean = false,
    showGridName: Boolean = false,
    ocrText: String? = null,
    ocrQuery: String = "",
    hasCloudOriginal: Boolean = false,
    allowSelection: Boolean = true,
    selectionMode: Boolean,
) {
    var tileFocused by remember(item.uri) { mutableStateOf(false) }
    val selectable = allowSelection && !item.isTrashed && item.canTrash()
    val showSelection = selectionMode && allowSelection
    val hiddenGridName = !listView && !showGridName
    val mediaType = if (item.kind == MediaKind.VIDEO) "동영상" else "사진"
    val tileAction = Modifier.onFocusChanged { tileFocused = it.isFocused }.then(
        if (selectionMode && selectable) {
            Modifier.semantics { contentDescription = "${item.displayName} 선택" }
                .toggleable(value = selected, role = Role.Checkbox, onValueChange = { toggle() })
        } else {
            val selectionAction = if (selectable) Modifier.semantics {
                onLongClick(label = "선택 시작") {
                    toggle()
                    true
                }
            } else Modifier
            val label = if (hiddenGridName) Modifier.semantics {
                contentDescription = item.displayName
                stateDescription = mediaType
            } else Modifier
            label.then(selectionAction).clickable(
                role = Role.Button,
                onClickLabel = "갤러리에서 열기",
                onClick = onOpen,
            )
        },
    )
    val showOutline = (selected && showSelection) || tileFocused
    if (listView) {
        Row(
            Modifier.fillMaxWidth().galliCardSurface()
                .then(if (showOutline) Modifier.border(
                    2.dp, Primary, RoundedCornerShape(GalliUiMetrics.cardCorner),
                ) else Modifier)
                .then(tileAction).padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.size(76.dp)) {
                MediaThumbnail(item, Modifier.fillMaxSize(), contentDescription = null)
                if (showSelection) SelectionIndicator(selected, selectable,
                    Modifier.align(Alignment.TopStart).padding(4.dp))
                if (hasCloudOriginal) CloudFileBadge(Modifier.align(Alignment.TopEnd).padding(4.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(item.displayName, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(bytesLabel(item.sizeBytes) + " · " + dateLabel(dateMs).substringBefore(" "),
                    style = MaterialTheme.typography.bodySmall, color = Muted)
                if (ocrText != null) {
                    Text("인식된 글자: " + PhotoOcrIndexPolicy.snippet(ocrText, ocrQuery),
                        style = MaterialTheme.typography.labelSmall, color = Muted,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (item.kind == MediaKind.VIDEO) {
                    Text(durationLabel(item.durationMs), style = MaterialTheme.typography.labelSmall, color = Muted)
                }
            }
        }
    } else {
        Column(Modifier.fillMaxWidth().then(
            if (tabletGrid) Modifier.testTag("tablet-media-${item.id}") else Modifier,
        ).then(tileAction), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                MediaThumbnail(item, Modifier.fillMaxSize(), contentDescription = null)
                if (showOutline) {
                    Box(Modifier.matchParentSize().border(2.dp, Primary)
                        .padding(2.dp).border(1.dp, AppSurface))
                }
                if (showSelection) SelectionIndicator(selected, selectable,
                    Modifier.align(Alignment.TopStart).padding(4.dp).testTag("grid-selection-indicator"))
                if (item.isFavorite || item.isProtected || hasCloudOriginal) {
                    Row(
                        Modifier.align(Alignment.TopEnd).padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (item.isFavorite || item.isProtected) {
                            GalliIcon(
                                if (item.isProtected) Icons.Outlined.Shield else Icons.Outlined.Star,
                                if (item.isProtected) "보호됨" else "즐겨찾기",
                                tint = Color.White,
                                modifier = Modifier.thumbnailBadge().padding(4.dp).size(16.dp),
                            )
                        }
                        if (hasCloudOriginal) CloudFileBadge()
                    }
                }
                FileGridMetadata(
                    sizeBytes = item.sizeBytes.takeIf { sortField == SortField.SIZE },
                    durationMs = item.durationMs.takeIf { item.kind == MediaKind.VIDEO },
                )
            }
            if (showGridName) {
                Text(item.displayName, style = if (tabletGrid) MaterialTheme.typography.bodySmall
                    else MaterialTheme.typography.labelSmall, maxLines = if (tabletGrid) 2 else 1,
                    overflow = if (tabletGrid) TextOverflow.Ellipsis else TextOverflow.MiddleEllipsis,
                    modifier = Modifier.fillMaxWidth())
            }
            if (ocrText != null) {
                Text("인식된 글자: " + PhotoOcrIndexPolicy.snippet(ocrText, ocrQuery, 72),
                    style = MaterialTheme.typography.labelSmall, color = Muted,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private fun Modifier.thumbnailBadge(): Modifier =
    background(Color.Black.copy(alpha = .76f), RoundedCornerShape(GalliUiMetrics.buttonCorner))

@Composable
internal fun BoxScope.FileGridMetadata(sizeBytes: Long?, durationMs: Long?) {
    if (sizeBytes == null && durationMs == null) return
    val badge = Modifier.thumbnailBadge().padding(horizontal = 4.dp, vertical = 2.dp)
    Layout(
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(4.dp),
        content = {
            if (sizeBytes != null) Text(bytesLabel(sizeBytes), modifier = badge, color = Color.White,
                style = MaterialTheme.typography.labelSmall, maxLines = 1)
            if (durationMs != null) Text(durationLabel(durationMs), modifier = badge, color = Color.White,
                style = MaterialTheme.typography.labelSmall, maxLines = 1)
        },
    ) { labels, constraints ->
        val loose = constraints.copy(minWidth = 0)
        val size = if (sizeBytes != null) labels.first().measure(loose) else null
        val duration = if (durationMs != null) labels.last().measure(loose) else null
        val width = constraints.maxWidth
        val gap = 4.dp.roundToPx()
        // Keep size at the bottom start, moving the duration up only when both labels cannot fit.
        val height = if (size != null && duration != null && size.width + gap + duration.width > width) {
            size.height + gap + duration.height
        } else maxOf(size?.height ?: 0, duration?.height ?: 0)
        layout(width, height) {
            size?.placeRelative(0, height - size.height)
            duration?.placeRelative(width - duration.width, 0)
        }
    }
}
