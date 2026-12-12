package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.SelectionPolicy

@Composable
internal fun FilesFooterSummary(
    summary: String,
    visible: List<MediaItem>,
    cloudOnlyCount: Int,
    selectable: List<MediaItem>,
    selectAll: (List<MediaItem>) -> Unit,
) {
    val exclusions = remember(visible, cloudOnlyCount) {
        buildList {
            if (visible.any { it.isFavorite }) add("즐겨찾기")
            if (visible.any { it.isProtected }) add("보호 파일")
            if (visible.any { it.isTrashed }) add("휴지통")
            if (cloudOnlyCount > 0) add("클라우드 전용")
        }.joinToString(" · ")
    }
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
                modifier = Modifier.weight(1f, fill = false)
                    .semantics { contentDescription = "파일 목록 요약" },
            )
            if (selectable.isNotEmpty()) TextAction(
                "선택 가능 ${selectable.size}개", { selectAll(selectable) },
                Modifier.semantics { contentDescription = "선택 가능한 파일 ${selectable.size}개 모두 선택" },
            )
        }
        if (exclusions.isNotEmpty()) {
            Text("선택 제외 · $exclusions", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        if (selectable.size == SelectionPolicy.MAX_SELECTION_SIZE) {
            Text("한 번에 최대 ${SelectionPolicy.MAX_SELECTION_SIZE}개까지 선택할 수 있습니다.",
                style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

@Composable
internal fun SelectionBar(
    selected: List<MediaItem>,
    clear: () -> Unit,
    trash: () -> Unit,
    clearOnSearchChange: Boolean = false,
    uploadToCloud: (() -> Unit)? = null,
    cloudUploadEnabled: Boolean = true,
) {
    if (selected.isEmpty()) return
    Column(Modifier.fillMaxWidth().galliCardSurface(backgroundColor = Panel).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${selected.size}개 선택", style = MaterialTheme.typography.titleSmall)
            Text(bytesLabel(selected.sumOf { it.sizeBytes }), style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Min).testTag("files-selection-actions"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ActionButton("해제", clear, Modifier.weight(1f).fillMaxHeight())
            if (uploadToCloud != null) {
                ActionButton("클라우드", uploadToCloud, Modifier.weight(1f).fillMaxHeight(), enabled = cloudUploadEnabled)
            }
            ActionButton("휴지통", trash, Modifier.weight(1f).fillMaxHeight(), filled = true)
        }
        Text("즐겨찾기·보호 파일 제외 · 휴지통 이동 전 Android 확인", color = Muted, style = MaterialTheme.typography.labelSmall)
        if (clearOnSearchChange) Text("검색 조건이나 저장 위치를 바꾸면 해제됩니다.",
            color = Muted, style = MaterialTheme.typography.labelSmall)
    }
}
