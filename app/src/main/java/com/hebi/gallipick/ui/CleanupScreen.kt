package com.hebi.gallipick.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.domain.PhotoReviewInboxPolicy
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.CleanupCategory
import com.hebi.gallipick.domain.DateField
import com.hebi.gallipick.domain.MediaFilter
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.MediaQuery
import com.hebi.gallipick.domain.SortDirection
import com.hebi.gallipick.domain.SortField

internal data class CleanupSuggestion(val title: String, val description: String, val filter: MediaFilter, val items: List<MediaItem>)

internal fun recentDeviceFilesFilter() = MediaFilter(
    deviceOnly = true, dateField = DateField.ADDED,
    sortField = SortField.ADDED, sortDirection = SortDirection.DESCENDING,
)

internal fun cleanupSuggestions(
    items: List<MediaItem>,
    days: Int = 0,
    minSizeMb: Int = 0,
    nowMs: Long = System.currentTimeMillis(),
): List<CleanupSuggestion> {
    // The default keeps recent recordings visible, as in the original cleanup list.
    val age = days.takeIf { it > 0 } ?: 365
    val cutoff = nowMs - age * 86_400_000L
    val minimum = minSizeMb.takeIf { it > 0 }?.let { it * 1_048_576L }
    fun suggestion(title: String, description: String, filter: MediaFilter): CleanupSuggestion {
        val local = filter.copy(deviceOnly = true)
        return CleanupSuggestion(title, description, local, MediaQuery.apply(items, local))
    }
    return listOf(
        suggestion("오래된 다운로드 파일", "기기에 추가한 지 ${age}일 이상", MediaFilter(
            downloadsOnly = true, groupByDate = true, minSizeBytes = minimum,
            dateField = DateField.ADDED, fromDateMs = 1L, toDateMs = cutoff,
            sortField = SortField.ADDED, sortDirection = SortDirection.ASCENDING,
        )),
        suggestion("큰 동영상", "500 MB 이상", MediaFilter(
            kind = MediaKind.VIDEO, minSizeBytes = LARGE_VIDEO_BYTES, sortField = SortField.SIZE,
        )),
        suggestion("용량 큰 사진", "10 MB 이상", MediaFilter(
            kind = MediaKind.PHOTO, minSizeBytes = 10L * 1024 * 1024, sortField = SortField.SIZE,
        )),
        suggestion("오래된 스크린샷 후보", "${age}일 이전 · 폴더명 또는 파일명 기준", MediaFilter(
            kind = MediaKind.PHOTO, category = CleanupCategory.SCREENSHOT, minSizeBytes = minimum,
            fromDateMs = 1L, toDateMs = cutoff,
        )),
        suggestion("화면 녹화 후보", (if (days > 0) "${days}일 이전" else "전체 기간") + " · 폴더명 또는 파일명 기준",
            MediaFilter(
                kind = MediaKind.VIDEO, category = CleanupCategory.SCREEN_RECORDING,
                minSizeBytes = minimum, sortField = SortField.SIZE,
                fromDateMs = if (days > 0) 1L else null, toDateMs = cutoff.takeIf { days > 0 },
            )),
    )
}

@Composable
internal fun CleanupScreen(
    state: AppUiState,
    onOpenDuplicates: (() -> Unit)? = null,
    onOpenFolderStorage: (() -> Unit)? = null,
    onOpenPhotoAnalysis: (() -> Unit)? = null,
    onOpenHistory: (() -> Unit)? = null,
    onOpenReviewInbox: (() -> Unit)? = null,
    onOpenTrash: (() -> Unit)? = null,
    onRequestAccess: (() -> Unit)? = null,
    onOpenPermissionSettings: (() -> Unit)? = null,
    onRetryCatalog: (() -> Unit)? = null,
    onStorageGoal: (() -> Unit)? = null,
    onLargeVideos: (() -> Unit)? = null,
    cartCount: Int = 0,
    onOpenArchive: (() -> Unit)? = null,
    onTool: ((GalleryTool) -> Unit)? = null,
    onCompare: (() -> Unit)? = null,
    onFolders: (() -> Unit)? = null,
    basket: List<MediaItem> = emptyList(),
    browse: (MediaFilter) -> Unit,
) {
    val catalogIssue = when {
        state.access == MediaAccess.NONE -> "사진·동영상 접근이 필요합니다."
        state.catalogError != null -> state.catalogError
        state.loading || (!state.catalogReady && state.items.isEmpty()) -> "정리할 수 있는 기기 파일을 확인하고 있습니다."
        else -> null
    }
    val previewsAllowed = catalogIssue == null && state.catalogReady && !state.homePreviewHidden
    val shortcuts = if (catalogIssue == null && (onLargeVideos != null || onCompare != null || onTool != null))
        rememberOverviewResult(state, active = true) { overview ->
            val clips = overview.eligible.count { it.kind == MediaKind.VIDEO }
            clips.coerceAtMost(10) to overview.swipePool()
        }.value else null
    val videoCount = shortcuts?.first
    val deck = remember(shortcuts, previewsAllowed, basket) {
        if (previewsAllowed) shortcuts?.second.orEmpty().swipeDeck(basket.mapTo(hashSetOf()) { it.uri }) else emptyList()
    }
    val pending = remember(state.items, state.reviewEntries, state.similarGroups, state.burstGroups,
        state.photoAnalysis.phase, state.protectedFolders, state.access, state.catalogReady, catalogIssue) {
        if (catalogIssue != null || !state.catalogReady) emptyList()
        else PhotoReviewInboxPolicy.summaries(state.inboxGroups(), state.reviewEntries, state.protectedFolders)
    }
    val deferred = pending.sumOf { it.deferredCount }
    val compare = if (!previewsAllowed) emptyList() else pending.firstOrNull {
        !it.completed && it.group.photos.size >= 2
    }?.group?.items?.take(2) ?: deck.take(2)
    var days by rememberSaveable { mutableIntStateOf(0) }
    var minimumMb by rememberSaveable { mutableIntStateOf(0) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val wide = maxWidth >= 700.dp * fontScale
        val stackCart = maxWidth < 350.dp * fontScale
        val pinnedHeader = maxHeight >= 280.dp * fontScale
        val scroll = rememberScrollState()
        Column(
            Modifier.align(Alignment.TopCenter).fillMaxHeight().widthIn(max = 780.dp).fillMaxWidth()
                .then(if (pinnedHeader) Modifier else Modifier.verticalScroll(scroll))
                .padding(horizontal = if (wide) 28.dp else 16.dp),
        ) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GalliBrandMark(Modifier.size(32.dp))
                Box(Modifier.weight(1f)) { SectionTitle("정리") }
                if (onTool != null && !stackCart) GalleryToolMenuItem(GalleryTool.CART, onTool, cartCount)
            }
            if (onTool != null && stackCart) GalleryToolMenuItem(GalleryTool.CART, onTool, cartCount)
            Column(
                Modifier.fillMaxWidth().then(if (pinnedHeader) Modifier.weight(1f).verticalScroll(scroll) else Modifier)
                    .padding(top = 8.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (catalogIssue != null) {
                    GalliCard(Modifier.fillMaxWidth()) {
                        Text(catalogIssue, style = MaterialTheme.typography.bodyMedium)
                        val action = when {
                            state.access == MediaAccess.NONE && onOpenPermissionSettings != null -> "앱 권한 설정" to onOpenPermissionSettings
                            state.access == MediaAccess.NONE && onRequestAccess != null -> "접근 허용" to onRequestAccess
                            state.catalogError != null && onRetryCatalog != null -> "다시 시도" to onRetryCatalog
                            else -> null
                        }
                        action?.let { (label, open) -> ActionButton(label, open, Modifier.fillMaxWidth(), filled = true) }
                    }
                } else if (state.access == MediaAccess.PARTIAL) {
                    GalliCard(Modifier.fillMaxWidth()) {
                        Text("허용한 사진과 동영상에서 정리 후보를 찾습니다.",
                            style = MaterialTheme.typography.bodyMedium, color = Muted)
                        (onOpenPermissionSettings ?: onRequestAccess)?.let { changeAccess ->
                            TextAction(if (onOpenPermissionSettings == null) "접근 변경" else "앱 권한 설정", changeAccess)
                        }
                    }
                }
                if (onCompare != null || onTool != null) {
                    Text("어떤 정리를 할까요?", style = MaterialTheme.typography.headlineMedium, color = Ink,
                        modifier = Modifier.semantics { heading() })
                    Column(Modifier.fillMaxWidth().galliCardSurface()) {
                        onCompare?.let {
                            CleanupMenuRow("비슷한 사진 비교", "", Icons.Outlined.PhotoLibrary,
                                previews = compare.takeIf { it.size == 2 }.orEmpty(), open = it)
                        }
                        onTool?.let {
                            if (onCompare != null) HorizontalDivider(color = Line)
                            CleanupMenuRow(GalleryTool.SWIPE.label, "", Icons.Outlined.Swipe,
                                previews = deck.take(1), open = { it(GalleryTool.SWIPE) })
                        }
                        onOpenReviewInbox?.let {
                            HorizontalDivider(color = Line)
                            CleanupMenuRow("저장한 검토", if (deferred > 0) "보류 ${deferred}장" else "",
                                Icons.Outlined.FactCheck, "스마트 사진 검토함 열기",
                                highlighted = deferred > 0, open = it)
                        }
                    }
                }
                if (onOpenDuplicates != null || onLargeVideos != null || onStorageGoal != null) {
                    CleanupHeading("중복과 용량 정리")
                    Column(Modifier.fillMaxWidth().galliCardSurface()) {
                        onOpenDuplicates?.let {
                            CleanupMenuRow("중복 찾기", "같은 파일을 찾고 남길 위치를 골라요.",
                                Icons.Outlined.CopyAll, "사진·동영상 중복 검사 열기", recommended = state.scan.phase == com.hebi.gallipick.domain.ScanPhase.COMPLETE && state.duplicates.isNotEmpty(), open = it)
                        }
                        onLargeVideos?.let {
                            CleanupMenuRow("영상 세 장면 보기",
                                if (videoCount != null && videoCount > 0) "용량순 ${videoCount}개 · 시작·중간·끝" else "시작·중간·끝을 확인해요.",
                                Icons.Outlined.PlayArrow, "영상 세 장면 검토 열기", open = it)
                            if (catalogIssue == null) CleanupMenuRow("500 MB 이상 모두 보기",
                                "허용한 영상 전체에서 용량순으로 찾아요.", Icons.Outlined.VideoLibrary) {
                                browse(MediaFilter(kind = MediaKind.VIDEO, minSizeBytes = LARGE_VIDEO_BYTES,
                                    deviceOnly = true, sortField = SortField.SIZE))
                            }
                        }
                        onStorageGoal?.let {
                            CleanupMenuRow("목표 용량", "목표 용량을 정하고 검토할 파일을 모아요.",
                                Icons.Outlined.Storage, "목표 용량 정리 열기", open = it)
                        }
                    }
                }
                if (onTool != null || onFolders != null) {
                    CleanupHeading("파일 찾기")
                    Column(Modifier.fillMaxWidth().galliCardSurface()) {
                        onFolders?.let {
                            CleanupMenuRow("기기 폴더별 관리", "저장소와 폴더별로 찾아요.", Icons.Outlined.Folder, open = it)
                        }
                        onTool?.let { GalleryToolMenuItem(GalleryTool.CLASSIFY, it) }
                    }
                }
                CleanupHeading("더 많은 도구")
                Column(Modifier.fillMaxWidth().galliCardSurface()) {
                    CleanupGroup("직접 고르기", "최근 파일이나 종류별 목록에서 선택합니다.", Icons.Outlined.TouchApp) {
                        if (catalogIssue == null) {
                            CleanupMenuRow("최근 파일", "기기에 최근 추가한 파일부터 봅니다.",
                                Icons.Outlined.Schedule) { browse(recentDeviceFilesFilter()) }
                        }
                        CleanupCategories(
                            state, catalogIssue == null, days, minimumMb,
                            onDaysChange = { days = it }, onMinimumChange = { minimumMb = it }, browse = browse,
                        )
                    }
                    if (onTool != null || onOpenPhotoAnalysis != null || onOpenReviewInbox != null || onOpenFolderStorage != null) {
                        CleanupGroup("분석", "사진과 영상을 분류하고 용량을 확인합니다.", Icons.Outlined.Analytics) {
                            onOpenPhotoAnalysis?.let {
                                CleanupMenuRow("사진 분석", "유사 사진·연사·흐린 사진을 찾습니다.",
                                    Icons.Outlined.Collections, "유사 사진 분석 열기", open = it)
                            }
                            if (onTool != null) GalleryToolMenuItem(GalleryTool.RELATED, onTool)
                            if (onCompare == null && onTool == null) onOpenReviewInbox?.let {
                                CleanupMenuRow("사진 검토함", "검토하던 사진을 이어서 확인합니다.",
                                    Icons.Outlined.FactCheck, "스마트 사진 검토함 열기", open = it)
                            }
                            onOpenFolderStorage?.let {
                                CleanupMenuRow("폴더별 용량 분석", "폴더별로 사진과 영상의 용량을 봅니다.",
                                    Icons.Outlined.Folder, "폴더별 용량 분석 열기", open = it)
                            }
                            if (onTool != null) GalleryToolMenuItem(GalleryTool.REPORT, onTool)
                        }
                    }
                    if (onTool != null || onOpenArchive != null) {
                        CleanupGroup("보관", "사본을 만들거나 원본을 백업합니다.", Icons.Outlined.Archive) {
                            if (onTool != null) {
                                GalleryToolMenuItem(GalleryTool.COMPRESS, onTool)
                                GalleryToolMenuItem(GalleryTool.BACKUP, onTool)
                            }
                            onOpenArchive?.let {
                                CleanupMenuRow("클라우드 보관함", "클라우드 백업과 보관함을 확인합니다.",
                                    Icons.Outlined.Cloud, open = it)
                            }
                        }
                    }
                }
                if (onTool != null || onOpenHistory != null || onOpenTrash != null) {
                    CleanupHeading("관리·복원")
                    Column(Modifier.fillMaxWidth().galliCardSurface()) {
                        if (onTool != null) GalleryToolMenuItem(GalleryTool.RULES, onTool)
                        onOpenHistory?.let {
                            CleanupMenuRow("정리 기록 보기", "확인된 휴지통 이동·복원 내역 · ${state.cleanupHistory.size}건",
                                Icons.Outlined.History, "정리 기록 열기", open = it)
                        }
                        onOpenTrash?.let {
                            CleanupMenuRow("휴지통·복원", "Android 휴지통에 보관된 원본을 확인합니다.",
                                Icons.Outlined.RestoreFromTrash, "휴지통 확인 및 복원 열기", open = it)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CleanupHeading(label: String) {
    Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
}

@Composable
private fun CleanupGroup(title: String, subtitle: String, icon: ImageVector, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    CleanupMenuRow(title, subtitle, icon, expanded = expanded) { expanded = !expanded }
    if (expanded) {
        HorizontalDivider(color = Line)
        content()
    }
}

@Composable
internal fun CleanupMenuRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    description: String? = null,
    recommended: Boolean = false,
    expanded: Boolean? = null,
    previews: List<MediaItem> = emptyList(),
    highlighted: Boolean = false,
    open: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = GalliUiMetrics.touchTarget)
            .then(if (highlighted) Modifier.background(SelectedContainer) else Modifier)
            .semantics {
                role = Role.Button
                if (description != null) contentDescription = description
                if (expanded != null) stateDescription = if (expanded) "펼쳐짐" else "접힘"
            }
            .plainClick(action = open).padding(GalliUiMetrics.cardPadding),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (previews.isEmpty()) {
            GalliIcon(icon, null, Modifier.size(GalliUiMetrics.navigationIcon), tint = Primary)
        } else {
            Row(Modifier.size(76.dp, 56.dp).clip(MaterialTheme.shapes.small),
                horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                previews.forEach { file ->
                    MediaThumbnail(file, Modifier.weight(1f).fillMaxHeight(), contentDescription = null)
                }
            }
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall)
                if (recommended) Text("추천", style = MaterialTheme.typography.labelMedium, color = Primary)
            }
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Muted)
        }
        val arrow = when (expanded) {
            true -> Icons.Outlined.ExpandLess
            false -> Icons.Outlined.ExpandMore
            null -> Icons.Outlined.ChevronRight
        }
        GalliIcon(arrow, null, Modifier.size(22.dp))
    }
}

@Composable
private fun CleanupCategories(
    state: AppUiState,
    catalogReady: Boolean,
    days: Int,
    minimumMb: Int,
    onDaysChange: (Int) -> Unit,
    onMinimumChange: (Int) -> Unit,
    browse: (MediaFilter) -> Unit,
) {
    val accessibleItems = if (catalogReady) state.items else emptyList()
    val suggestions = remember(accessibleItems, days, minimumMb) {
        cleanupSuggestions(accessibleItems, days, minimumMb)
    }
    Column(Modifier.padding(GalliUiMetrics.cardPadding), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("종류별 정리", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        if (catalogReady) {
            Text("다운로드·스크린샷·화면 녹화 조건", style = MaterialTheme.typography.bodyMedium)
            val ages = listOf(0 to "기본 기간", 30 to "30일 이전", 90 to "90일 이전", 365 to "365일 이전")
            val sizes = listOf(0 to "모든 크기", 1 to "1 MB 이상", 10 to "10 MB 이상", 100 to "100 MB 이상")
            val ageFilter: @Composable () -> Unit = {
                FilterDropdown("기간", ages.first { it.first == days }.second, ages, onDaysChange)
            }
            val sizeFilter: @Composable () -> Unit = {
                FilterDropdown("최소 크기", sizes.first { it.first == minimumMb }.second, sizes, onMinimumChange)
            }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth >= 304.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.weight(1f)) { ageFilter() }
                        Box(Modifier.weight(1f)) { sizeFilter() }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        ageFilter()
                        sizeFilter()
                    }
                }
            }
        }
    }
    suggestions.forEach { suggestion ->
        CleanupSuggestionRow(suggestion, catalogReady) { browse(suggestion.filter) }
    }
    Column(Modifier.padding(GalliUiMetrics.cardPadding), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (catalogReady && suggestions.none { it.items.any { item -> item.canTrash() } }) {
            Text(if (state.access == MediaAccess.PARTIAL) "허용한 파일 중 정리 후보가 없습니다."
                else "현재 확인된 정리 후보가 없습니다.", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Text(
            "스크린샷·화면 녹화 후보는 폴더 및 파일명 기준입니다. 실제 내용을 확인해 주세요. 자동 삭제하지 않습니다.",
            color = Muted, style = MaterialTheme.typography.bodySmall,
        )
    }
}

internal val CleanupNavigationRowHeight = 76.dp

@Composable
internal fun CleanupNavigationRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    description: String,
    open: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = CleanupNavigationRowHeight)
            .galliCardSurface(AppSurface)
            .semantics { role = Role.Button; contentDescription = description }
            .plainClick(action = open).padding(GalliUiMetrics.cardPadding),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier.size(44.dp).background(Panel, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            GalliIcon(icon, null, Modifier.size(24.dp), tint = Primary)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        GalliIcon(Icons.Outlined.ChevronRight, null, Modifier.size(22.dp))
    }
}

@Composable
private fun CleanupSuggestionRow(suggestion: CleanupSuggestion, catalogReady: Boolean, open: () -> Unit) {
    val deletable = suggestion.items.filter { it.canTrash() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 76.dp)
            .semantics { role = Role.Button }
            .plainClick(action = open).padding(GalliUiMetrics.cardPadding),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CleanupCategoryIcon(suggestion, Modifier.size(44.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(suggestion.title, style = MaterialTheme.typography.titleSmall)
            Text(suggestion.description, style = MaterialTheme.typography.labelSmall, color = Muted)
            if (catalogReady) Text(
                if (deletable.isEmpty()) "현재 선택 가능한 후보 없음"
                else "${deletable.size}개 · ${bytesLabel(deletable.sumOf { it.sizeBytes })}",
                style = MaterialTheme.typography.bodySmall, color = Muted,
            )
            if (deletable.size < suggestion.items.size) {
                Text("즐겨찾기·보호 파일 제외", style = MaterialTheme.typography.labelSmall, color = Muted)
            }
        }
        GalliIcon(Icons.Outlined.ChevronRight, null, Modifier.size(22.dp))
    }
}

@Composable
private fun CleanupResultCard(suggestion: CleanupSuggestion, open: () -> Unit, modifier: Modifier = Modifier) {
    val deletable = suggestion.items.filter { it.canTrash() }
    val excludedCount = suggestion.items.size - deletable.size
    val shape = RoundedCornerShape(GalliUiMetrics.cardCorner)
    Column(modifier.background(AppSurface, shape).border(1.dp, Line, shape).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CleanupCategoryIcon(suggestion, Modifier.size(42.dp))
            Text(suggestion.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        }
        Text("${suggestion.items.size}개 · ${bytesLabel(suggestion.items.sumOf { it.sizeBytes })}", style = MaterialTheme.typography.headlineSmall)
        Text("정리 가능 ${deletable.size}개 · ${bytesLabel(deletable.sumOf { it.sizeBytes })}", style = MaterialTheme.typography.bodyMedium, color = Muted)
        Text(suggestion.description, style = MaterialTheme.typography.bodySmall, color = Muted)
        if (excludedCount > 0) {
            Text(
                if (deletable.isEmpty()) "모두 즐겨찾기·보호 파일입니다." else "즐겨찾기·보호 파일 ${excludedCount}개 제외 · 정리 가능 ${deletable.size}개 (${bytesLabel(deletable.sumOf { it.sizeBytes })})",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
            )
        }
        ActionButton("파일 살펴보기", open, icon = Icons.Outlined.ArrowForward)
    }
}

@Composable
private fun CleanupEmptyRow(suggestion: CleanupSuggestion, open: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 64.dp).clip(RoundedCornerShape(GalliUiMetrics.cardCorner)).background(AppSurface)
            .border(1.dp, Line, RoundedCornerShape(GalliUiMetrics.cardCorner)).semantics { role = Role.Button }.plainClick(action = open).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CleanupCategoryIcon(suggestion, Modifier.size(36.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(suggestion.title, style = MaterialTheme.typography.titleMedium)
            Text("현재 후보 없음 · 조건 보기", style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        GalliIcon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp))
    }
}

@Composable
private fun CleanupCategoryIcon(suggestion: CleanupSuggestion, modifier: Modifier) {
    val downloads = suggestion.filter.downloadsOnly
    val photo = suggestion.filter.kind == MediaKind.PHOTO
    Box(modifier.background(if (downloads) Panel else IconContainer, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) {
        GalliIcon(if (downloads) Icons.Outlined.Folder else if (photo) Icons.Outlined.Image else Icons.Outlined.Videocam, null, Modifier.size(26.dp))
    }
}
