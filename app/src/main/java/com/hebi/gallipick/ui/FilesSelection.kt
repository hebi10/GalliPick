package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.SelectionPolicy
import com.hebi.gallipick.AppThemeMode
import com.hebi.gallipick.AppUiState

internal data class CartReceipt(val added: Int, val requested: Int, val remaining: Set<String>)

internal class FileSectionSelection(
    val selected: Set<String>,
    val remove: (Set<String>) -> Unit,
    val add: (List<MediaItem>) -> Unit,
)

@Composable
internal fun CartNotice(
    receipt: CartReceipt,
    cart: GalleryCart,
    state: AppUiState,
    onClose: () -> Unit,
    open: () -> Unit,
) {
    val load = rememberOverviewLoad(state)
    val overview = load.value
    val available = remember(overview, cart.files, state.reviewEntries, state.protectedFolders,
        state.similarGroups, state.burstGroups) { overview?.let { reviewableCart(cart.files, it, state).size } }
    val total = cart.files.size
    val status = when {
        receipt.added == receipt.requested -> "${receipt.added}개 담음"
        receipt.added > 0 -> "${receipt.requested}개 중 ${receipt.added}개 담음"
        total == SelectionPolicy.MAX_SELECTION_SIZE -> "담을 수 있는 개수를 채웠어요"
        else -> "이미 담은 파일이에요"
    }
    GalliPickTheme(AppThemeMode.DARK) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().padding(vertical = 4.dp).galliCardSurface(AppSurface)
                .heightIn(max = 172.dp).verticalScroll(rememberScrollState()).padding(start = 12.dp, end = 4.dp),
        ) {
            val stacked = maxWidth < 340.dp * LocalDensity.current.fontScale
            Column(Modifier.padding(vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
                        Text(status, color = Ink, style = MaterialTheme.typography.titleSmall)
                        val checked = if (load.failed) "담은 파일을 다시 확인해 주세요" else available?.let { "이동 검토 가능 ${it}개" } ?: "이동 대상 확인 중"
                        Text("총 ${total}개 · $checked", color = Ink, style = MaterialTheme.typography.bodySmall)
                        if (receipt.added < receipt.requested && total == SelectionPolicy.MAX_SELECTION_SIZE) {
                            Text("최대 ${SelectionPolicy.MAX_SELECTION_SIZE}개까지 담을 수 있어요.", color = Muted,
                                style = MaterialTheme.typography.bodySmall)
                        }
                        Text("이번 실행 동안만 보관합니다", color = Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    if (!stacked) ActionButton("담은 파일 확인", open, filled = true)
                    IconAction("담은 파일 안내 닫기", Icons.Outlined.Close, onClick = onClose)
                }
                if (stacked) ActionButton("담은 파일 확인", open, Modifier.fillMaxWidth().padding(end = 8.dp), filled = true)
            }
        }
    }
}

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
        if (selected.size == SelectionPolicy.MAX_SELECTION_SIZE) {
            Text("한 번에 최대 ${SelectionPolicy.MAX_SELECTION_SIZE}개까지 선택할 수 있습니다.",
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                color = Ink, style = MaterialTheme.typography.bodySmall)
        }
        Text("즐겨찾기·보호 파일 제외 · 휴지통 이동 전 Android 확인", color = Muted, style = MaterialTheme.typography.labelSmall)
        if (clearOnSearchChange) Text("검색 조건이나 저장 위치를 바꾸면 해제됩니다.",
            color = Muted, style = MaterialTheme.typography.labelSmall)
    }
}
