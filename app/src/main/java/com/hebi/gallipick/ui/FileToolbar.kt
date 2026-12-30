package com.hebi.gallipick.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.domain.*
import com.hebi.gallipick.data.cloud.GallerySourceFilter
import java.util.Calendar

internal enum class FileSearchMode(val label: String) {
    FILES("파일명·폴더"), OCR("사진 속 글자"),
}

private val MediaFilter.largestFirst: Boolean
    get() = sortField == SortField.SIZE && sortDirection == SortDirection.DESCENDING

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FileToolbar(
    filter: MediaFilter,
    presets: List<FilterPreset>,
    change: (MediaFilter) -> Unit,
    advanced: () -> Unit,
    save: () -> Unit,
    deletePreset: (String) -> Unit,
    gridView: Boolean = true,
    onGridViewChange: (Boolean) -> Unit = {},
    searchMode: FileSearchMode = FileSearchMode.FILES,
    ocrQuery: String = "",
    onSearchModeChange: (FileSearchMode) -> Unit = {},
    onOcrQueryChange: (String) -> Unit = {},
    sourceFilter: GallerySourceFilter = GallerySourceFilter.ALL,
    showSourceFilter: Boolean = false,
    onSourceFilterChange: (GallerySourceFilter) -> Unit = {},
    showSearch: Boolean = true,
    onStartSelection: (() -> Unit)? = null,
    onClearConditions: (() -> Unit)? = null,
    selectionMode: Boolean = false,
    folderView: Boolean = false,
    onFolderViewChange: ((Boolean) -> Unit)? = null,
    folderOrder: FileFolderOrder? = null,
    onFolderOrderChange: (FileFolderOrder) -> Unit = {},
) {
    var menu by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val photoTextSearch = searchMode == FileSearchMode.OCR
    val query = if (photoTextSearch) ocrQuery else filter.query
    val showLocation = showSourceFilter && !photoTextSearch
    val clearConditions: () -> Unit = onClearConditions ?: {
        change(MediaFilter())
        if (showLocation) onSourceFilterChange(GallerySourceFilter.ALL)
        if (photoTextSearch) onOcrQueryChange("")
    }
    val summary = activeFileConditions(filter, query)
    val oneYearAgo = remember { Calendar.getInstance().apply { add(Calendar.YEAR, -1) }.timeInMillis }
    val quickFilters = remember(oneYearAgo) {
        listOf(
            "10분 이상 영상" to MediaFilter(kind = MediaKind.VIDEO, minDurationMs = 600_000, sortField = SortField.DURATION),
            "1 GB 이상" to MediaFilter(minSizeBytes = 1_073_741_824, sortField = SortField.SIZE),
            "1년 이전 영상" to MediaFilter(kind = MediaKind.VIDEO, toDateMs = oneYearAgo),
        )
    }
    var searchWasVisible by remember { mutableStateOf(showSearch) }
    LaunchedEffect(showSearch) {
        val justOpened = showSearch && !searchWasVisible
        val justClosed = !showSearch && searchWasVisible
        searchWasVisible = showSearch
        if (justOpened) {
            withFrameNanos { }
            focus.requestFocus()
            keyboard?.show()
        } else if (justClosed) keyboard?.hide()
    }
    var searchFocused by remember(showSearch) { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    val configuration = LocalConfiguration.current
    val compactSearchScope = configuration.screenHeightDp < 520 || fontScale >= 1.5f
    val fileActions: @Composable () -> Unit = {
        Row(
            Modifier.semantics { contentDescription = "파일 도구 모음" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                IconAction("파일 조건 선택", Icons.Outlined.Tune) { advanced() }
                DropdownMenu(expanded = menu == "conditions", onDismissRequest = { menu = null },
                    modifier = Modifier.widthIn(min = 260.dp, max = 360.dp).heightIn(max = 420.dp)) {
                    DropdownMenuItem(text = { Text("상세 필터") }, onClick = { menu = null; advanced() },
                        leadingIcon = { GalliIcon(Icons.Outlined.Tune, null) })
                    if (summary.isNotEmpty()) Text("적용 중: $summary",
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                    HorizontalDivider()
                    Text("빠른 조건", Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.labelMedium, color = Muted)
                    val availableQuickFilters = quickFilters.filterNot { (_, preset) ->
                        photoTextSearch && preset.kind == MediaKind.VIDEO
                    }
                    availableQuickFilters.forEach { (label, preset) ->
                        DropdownMenuItem(text = { Text(label) }, onClick = { change(preset); menu = null })
                    }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text("즐겨찾기만") },
                        onClick = { change(filter.copy(favoritesOnly = !filter.favoritesOnly)); menu = null },
                        trailingIcon = { if (filter.favoritesOnly) GalliIcon(Icons.Outlined.Check, null) })
                    DropdownMenuItem(text = { Text("보호 파일만") },
                        onClick = { change(filter.copy(protectedOnly = !filter.protectedOnly)); menu = null },
                        trailingIcon = { if (filter.protectedOnly) GalliIcon(Icons.Outlined.Check, null) })
                    if (!photoTextSearch) {
                        HorizontalDivider()
                        Text("저장한 조건", Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            style = MaterialTheme.typography.labelMedium, color = Muted)
                        if (presets.isEmpty()) Text("저장한 조건이 없습니다.",
                            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.bodySmall, color = Muted)
                        presets.forEach { preset ->
                            DropdownMenuItem(text = { Text(preset.name) }, onClick = {
                                change(MediaFilterActions.sort(preset.filter, preset.filter.sortField, preset.filter.sortDirection))
                                menu = null
                            }, trailingIcon = {
                                IconAction("${preset.name} 필터 삭제", Icons.Outlined.Close, Modifier.size(44.dp)) {
                                    deletePreset(preset.id)
                                }
                            })
                        }
                    }
                }
            }
            if (!folderView && !photoTextSearch && onFolderViewChange != null) {
                IconAction("기기 폴더별로 보기", Icons.Outlined.Folder) { onFolderViewChange(true) }
            }
            IconAction(
                if (gridView) "목록 보기" else "격자 보기",
                if (gridView) Icons.Outlined.ViewList else Icons.Outlined.GridView,
            ) { onGridViewChange(!gridView) }
            Box {
                IconAction("파일 추가 작업", Icons.Outlined.MoreVert) { menu = "more" }
                DropdownMenu(expanded = menu == "more", onDismissRequest = { menu = null }) {
                    DropdownMenuItem(
                        text = { Text(if (gridView) "목록 보기" else "격자 보기") },
                        onClick = { menu = null; onGridViewChange(!gridView) },
                        modifier = Modifier.testTag("files-view-toggle"),
                    )
                    if (!photoTextSearch && onFolderViewChange != null) {
                        DropdownMenuItem(
                            text = { Text(if (folderView) "전체 파일 보기" else "기기 폴더 보기") },
                            leadingIcon = { GalliIcon(Icons.Outlined.Folder, null) },
                            onClick = { menu = null; onFolderViewChange(!folderView) },
                            modifier = Modifier.testTag("files-folder-toggle"),
                        )
                    }
                    if (onStartSelection != null) {
                        DropdownMenuItem(text = { Text("파일 선택") }, onClick = {
                            menu = null
                            onStartSelection()
                        })
                    }
                    if (!photoTextSearch) {
                        DropdownMenuItem(text = { Text("현재 조건 저장") }, onClick = { menu = null; save() })
                    }
                    DropdownMenuItem(text = { Text("조건 초기화") }, onClick = { clearConditions(); menu = null })
                    DropdownMenuItem(text = { Text(if (photoTextSearch) "빠른 조건" else "빠른 조건·저장한 조건") },
                        onClick = { menu = "conditions" })
                }
            }
        }
    }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (showSearch) {
            val updateQuery: (String) -> Unit = {
                if (photoTextSearch) onOcrQueryChange(it)
                else change(filter.copy(query = it))
            }
            val searchLabel = if (searchMode == FileSearchMode.OCR) "사진 속 글자 검색" else "파일 이름 또는 폴더 검색"
            val inlineScope = configuration.screenHeightDp < 520 && configuration.screenWidthDp >= 600 * fontScale
            val scopeMenu: @Composable () -> Unit = {
                Box {
                    ToolbarChoice(
                        searchMode.label, "검색 범위 변경", searchMode.label,
                        photoTextSearch, Modifier.testTag("files-search-scope"),
                    ) { menu = "search-scope" }
                    DropdownMenu(expanded = menu == "search-scope", onDismissRequest = { menu = null }) {
                        FileSearchMode.entries.forEach { mode ->
                            DropdownMenuItem(
                                text = { Text(mode.label) },
                                onClick = {
                                    onSearchModeChange(mode)
                                    menu = null
                                },
                                modifier = Modifier.testTag("files-search-scope-${mode.name.lowercase()}")
                                    .semantics { selected = searchMode == mode },
                                trailingIcon = {
                                    if (searchMode == mode) GalliIcon(Icons.Outlined.Check, null)
                                },
                            )
                        }
                    }
                }
            }
            val finishSearch: () -> Unit = {
                focusManager.clearFocus()
                keyboard?.hide()
            }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = updateQuery,
                    modifier = Modifier.weight(1f).focusRequester(focus)
                        .onFocusChanged { searchFocused = it.isFocused }
                        .semantics { contentDescription = searchLabel },
                    placeholder = { Text(searchLabel) },
                    singleLine = true,
                    shape = RoundedCornerShape(GalliUiMetrics.buttonCorner),
                    textStyle = MaterialTheme.typography.bodyMedium,
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconAction("검색어 지우기", Icons.Outlined.Close) {
                                updateQuery("")
                                focus.requestFocus()
                            }
                        }
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { finishSearch() }),
                )
                if (inlineScope) scopeMenu()
                if ((searchFocused || query.isNotBlank()) && !compactSearchScope) {
                    TextAction("검색 완료", finishSearch)
                }
            }

            if (!inlineScope) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (compactSearchScope || maxWidth < 300.dp * fontScale) scopeMenu()
                    else FileSearchScopeChips(searchMode, onSearchModeChange)
                }
            }
        }
        val shortLabels = fontScale <= 1.15f
        FlowRow(
            Modifier.fillMaxWidth().semantics { contentDescription = "파일 빠른 필터" },
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!photoTextSearch) Box {
                ToolbarChoice(
                    "유형: ${kindLabel(filter.kind)}", "미디어 유형 선택",
                    kindLabel(filter.kind), filter.kind != null,
                    Modifier.testTag("files-kind-filter"), onClick = { menu = "kind" },
                    shortLabel = "유형".takeIf { shortLabels && filter.kind == null },
                )
                DropdownMenu(expanded = menu == "kind", onDismissRequest = { menu = null }) {
                    listOf(null, MediaKind.PHOTO, MediaKind.VIDEO).forEach { kind ->
                        val label = kindLabel(kind)
                        val key = when (kind) {
                            null -> "all"
                            MediaKind.PHOTO -> "photo"
                            MediaKind.VIDEO -> "video"
                        }
                        DropdownMenuItem(
                            text = { Text(label) },
                            onClick = {
                                change(MediaFilterActions.kind(filter, kind))
                                menu = null
                            },
                            modifier = Modifier.testTag("files-kind-$key")
                                .semantics { selected = filter.kind == kind },
                            trailingIcon = {
                                if (filter.kind == kind) GalliIcon(Icons.Outlined.Check, null)
                            },
                        )
                    }
                }
            }
            if (folderOrder != null) Box {
                ToolbarChoice(
                    folderOrder.label, "폴더 정렬 선택", folderOrder.label, true,
                    Modifier.testTag("files-folder-order"),
                ) { menu = "folder-order" }
                DropdownMenu(expanded = menu == "folder-order", onDismissRequest = { menu = null }) {
                    FileFolderOrder.entries.forEach { order ->
                        DropdownMenuItem(
                            text = { Text(order.label) },
                            onClick = { menu = null; onFolderOrderChange(order) },
                            modifier = Modifier.semantics { selected = order == folderOrder },
                            trailingIcon = {
                                if (order == folderOrder) GalliIcon(Icons.Outlined.Check, null)
                            },
                        )
                    }
                }
            } else TextButton(
                enabled = !selectionMode,
                onClick = {
                    if (filter.largestFirst) advanced()
                    else change(MediaFilterActions.sort(filter, SortField.SIZE, SortDirection.DESCENDING))
                },
                shape = RoundedCornerShape(GalliUiMetrics.buttonCorner),
                contentPadding = PaddingValues(horizontal = 5.dp),
                colors = ButtonDefaults.textButtonColors(
                    containerColor = if (filter.largestFirst) SelectedContainer else AppSurface,
                    contentColor = if (filter.largestFirst) Primary else Ink,
                ),
                modifier = Modifier.testTag("files-sort-size-desc").heightIn(min = GalliUiMetrics.touchTarget)
                    .semantics {
                        selected = filter.largestFirst
                        if (selectionMode) stateDescription = "파일 선택 중에는 정렬을 변경할 수 없습니다"
                        else if (filter.largestFirst) onClick(label = "정렬 옵션 열기", action = null)
                    },
            ) {
                if (filter.largestFirst) {
                    GalliIcon(Icons.Outlined.Check, null, Modifier.size(16.dp), tint = LocalContentColor.current)
                    Spacer(Modifier.width(2.dp))
                }
                Text("용량 큰 순", style = MaterialTheme.typography.labelMedium)
            }
            if (showLocation) {
                Box {
                    ToolbarChoice(
                        "위치: ${sourceLabel(sourceFilter)}", "저장 위치 선택",
                        sourceLabel(sourceFilter), sourceFilter != GallerySourceFilter.ALL,
                        Modifier.testTag("files-source-filter"), onClick = { menu = "source" },
                        shortLabel = "위치".takeIf { shortLabels && sourceFilter == GallerySourceFilter.ALL },
                    )
                    DropdownMenu(expanded = menu == "source", onDismissRequest = { menu = null }) {
                        GallerySourceFilter.entries.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(sourceLabel(option)) },
                                onClick = {
                                    onSourceFilterChange(option)
                                    menu = null
                                },
                                modifier = Modifier.testTag("files-source-${option.name.lowercase()}")
                                    .semantics { selected = sourceFilter == option },
                                trailingIcon = {
                                    if (sourceFilter == option) GalliIcon(Icons.Outlined.Check, null)
                                },
                            )
                        }
                    }
                }
            }
            fileActions()
        }
        if (!showSearch && (summary.isNotEmpty() || photoTextSearch)) {
            Row(
                Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(GalliUiMetrics.buttonCorner))
                    .padding(start = 10.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val context = if (photoTextSearch && summary.isNotEmpty()) {
                    "${FileSearchMode.OCR.label} · $summary"
                } else if (photoTextSearch) FileSearchMode.OCR.label else summary
                Text(context, Modifier.weight(1f), color = Ink, style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium, maxLines = if (fontScale >= 1.5f) 2 else 1,
                    overflow = TextOverflow.Ellipsis)
                if (summary.isNotEmpty()) ActionButton("조건 지우기", clearConditions)
            }
        }
    }
}

@Composable
private fun FileSearchScopeChips(
    searchMode: FileSearchMode,
    onSearchModeChange: (FileSearchMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier.semantics { contentDescription = "검색 범위 선택" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilterChip(
            selected = searchMode == FileSearchMode.FILES,
            onClick = { onSearchModeChange(FileSearchMode.FILES) },
            label = { Text(FileSearchMode.FILES.label, maxLines = 1) },
        )
        FilterChip(
            selected = searchMode == FileSearchMode.OCR,
            onClick = { onSearchModeChange(FileSearchMode.OCR) },
            label = { Text(FileSearchMode.OCR.label, maxLines = 1) },
        )
    }
}

@Composable
private fun ToolbarChoice(
    label: String,
    description: String,
    state: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    shortLabel: String? = null,
    onClick: () -> Unit,
) {
    val compact = shortLabel != null
    TextButton(onClick = onClick,
        modifier = modifier.heightIn(min = GalliUiMetrics.touchTarget)
            .then(if (compact) Modifier.width(GalliUiMetrics.touchTarget) else Modifier)
            .background(if (active) SelectedContainer else MaterialTheme.colorScheme.surface, RoundedCornerShape(GalliUiMetrics.buttonCorner))
            .semantics { contentDescription = description; stateDescription = state },
        contentPadding = PaddingValues(horizontal = if (compact) 2.dp else 10.dp),
    ) {
        Text(shortLabel ?: label, color = Ink,
            style = if (compact) MaterialTheme.typography.labelMedium else MaterialTheme.typography.labelLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!compact) Spacer(Modifier.width(4.dp))
        GalliIcon(Icons.Outlined.KeyboardArrowDown, null, Modifier.size(if (compact) 14.dp else 18.dp), tint = Ink)
    }
}

private fun kindLabel(kind: MediaKind?): String = when (kind) { null -> "전체"; MediaKind.PHOTO -> "사진"; MediaKind.VIDEO -> "동영상" }

internal fun fileGroupModeLabel(mode: FileGroupMode): String = when (mode) {
    FileGroupMode.AUTO -> "자동"
    FileGroupMode.NONE -> "없음"
    FileGroupMode.DATE -> "날짜별"
    FileGroupMode.KIND -> "종류별"
    FileGroupMode.FOLDER -> "폴더별"
    FileGroupMode.SIZE -> "크기별"
}

internal fun sourceLabel(source: GallerySourceFilter): String = when (source) {
    GallerySourceFilter.ALL -> "전체"
    GallerySourceFilter.DEVICE -> "기기"
    GallerySourceFilter.CLOUD -> "클라우드"
}

internal fun CleanupCategory.label(): String = when (this) {
    CleanupCategory.SCREENSHOT -> "스크린샷 후보"
    CleanupCategory.SCREEN_RECORDING -> "화면 녹화 후보"
}

private fun activeFileConditions(filter: MediaFilter, query: String): String = buildList {
    filter.category?.let { add(it.label()) }
    if (filter.volume.isNotEmpty()) add(storageVolumeLabel(filter.volume))
    if (filter.groupMode != FileGroupMode.AUTO) {
        add("${fileGroupModeLabel(FileSections.mode(filter))} 그룹")
    }
    if (!filter.largestFirst && (filter.sortField != SortField.CAPTURED || filter.sortDirection != SortDirection.DESCENDING)) {
        add(sortChoiceLabel(filter))
    }
    if (query.isNotBlank()) add("검색어 ‘${query.trim()}’")
    if (filter.downloadsOnly) add("다운로드 폴더")
    if (filter.folder.isNotBlank()) add(filter.folder.trimEnd('/').ifEmpty { "기본 폴더" })
    if (filter.mimeType.isNotBlank()) add(filter.mimeType)
    filter.minSizeBytes?.let { add("${bytesLabel(it).replace(".0 ", " ")} 이상") }
    filter.maxSizeBytes?.let { add("${bytesLabel(it).replace(".0 ", " ")} 이하") }
    filter.minDurationMs?.let { add("${durationLabel(it)} 이상") }
    filter.maxDurationMs?.let { add("${durationLabel(it)} 이하") }
    val dateBasis = dateFieldLabel(filter.dateField)
    val from = filter.fromDateMs?.takeUnless { it == 1L }?.let { dateLabel(it).substringBefore(" ") }
    val to = filter.toDateMs?.let { dateLabel(it).substringBefore(" ") }
    when {
        from != null && to != null -> add("$dateBasis $from–$to")
        from != null -> add("$dateBasis $from 이후")
        to != null -> add("$dateBasis $to 이전")
    }
    filter.minPixels?.let { add("%.1f MP 이상".format(it / 1_000_000.0)) }
    filter.orientation?.let { add(when (it) { Orientation.LANDSCAPE -> "가로"; Orientation.PORTRAIT -> "세로"; Orientation.SQUARE -> "정사각형" }) }
    if (filter.favoritesOnly) add("즐겨찾기")
    if (filter.protectedOnly) add("보호 파일")
}.joinToString(" · ")
