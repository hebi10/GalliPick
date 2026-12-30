package com.hebi.gallipick.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as horizontalItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.*
import kotlinx.coroutines.flow.collect

internal data class DuplicatesScreenActions(
    val startScan: () -> Unit,
    val pauseScan: () -> Unit,
    val resumeScan: () -> Unit,
    val selectRecommended: () -> Unit,
    val toggleSelection: (String) -> Unit,
    val clearSelection: () -> Unit,
    val chooseKeeper: (DuplicateGroup, String) -> Unit,
    val setProtected: (MediaItem, Boolean) -> Unit,
    val refresh: () -> Unit,
    val selectGroupCandidates: (DuplicateGroup) -> Unit = {},
    val keepAll: (Set<String>) -> Unit = {},
)

@Composable
internal fun DuplicatesScreen(
    state: AppUiState,
    vm: AppViewModel,
    trash: (List<MediaItem>) -> Unit,
    open: (MediaItem) -> Unit,
    requestAccess: () -> Unit,
    openPermissionSettings: (() -> Unit)? = null,
) {
    DuplicatesScreenContent(state, trash, open, requestAccess, DuplicatesScreenActions(
        vm::startScan, vm::pauseScan, vm::resumeScan, vm::selectRecommendedDuplicates,
        vm::toggleDuplicateCandidateSelection, vm::clearSelection, vm::chooseDuplicateKeeper,
        { item, protected -> vm.setProtected(item, protected) }, vm::refresh, vm::selectDuplicateGroupCandidates, vm::removeFileSelection,
    ), showTitle = false, openPermissionSettings = openPermissionSettings)
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun DuplicatesScreenContent(
    state: AppUiState,
    trash: (List<MediaItem>) -> Unit,
    open: (MediaItem) -> Unit,
    requestAccess: () -> Unit,
    actions: DuplicatesScreenActions,
    showTitle: Boolean = true,
    openPermissionSettings: (() -> Unit)? = null,
) {
    var locationHash by rememberSaveable { mutableStateOf<String?>(null) }
    var compareHash by rememberSaveable { mutableStateOf<String?>(null) }
    var initialCompareUri by rememberSaveable { mutableStateOf<String?>(null) }
    var retainedComparison by remember { mutableStateOf<DuplicateGroup?>(null) }
    var closedPendingHash by remember { mutableStateOf<String?>(null) }
    // Keep the group-keyed viewport while the catalog is temporarily revalidated.
    val listState = rememberLazyGridState()
    var lastVisibleGroup by remember { mutableStateOf<String?>(null) }
    var groupToRestore by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(listState) {
        snapshotFlow {
            (listState.layoutInfo.visibleItemsInfo
                .firstOrNull { (it.key as? String)?.startsWith("group:") == true }?.key as? String)
                ?.removePrefix("group:")
        }.collect { hash -> if (hash != null) lastVisibleGroup = hash }
    }
    val availability = state.catalogAvailability
    val accessAction = openPermissionSettings ?: requestAccess
    val catalogVisible = availability == MediaCatalogAvailability.READY
    LaunchedEffect(catalogVisible) {
        if (!catalogVisible) groupToRestore = lastVisibleGroup
    }
    val liveItems = remember(state.items, catalogVisible) {
        if (!catalogVisible) emptyMap() else state.items.filterNot { it.isTrashed }.associateBy { it.uri }
    }
    val ranked = remember(state.duplicates, liveItems, state.duplicateKeepers, state.protectedFolders) {
        DuplicateReviewPolicy.rankedGroups(state.duplicates, liveItems.values.toList(), state.duplicateKeepers, state.protectedFolders)
    }
    val groups = remember(ranked) { ranked.map { it.group } }
    val rolesByHash = remember(ranked, state.duplicateKeepers, state.protectedFolders) {
        ranked.associate { entry ->
            val group = entry.group
            group.hash to duplicateRoles(group, state.duplicateKeepers[group.hash], state.protectedFolders, entry.candidates)
        }
    }
    val candidates = remember(ranked) { ranked.flatMap { it.candidates }.distinctBy { it.uri } }
    val selected = remember(candidates, state.selected) { candidates.filter { it.uri in state.selected } }
    val replacementNotice = remember(candidates, state.selected) { duplicateReplacementNotice(candidates, state.selected) }
    val locationGroup = groups.firstOrNull { it.hash == locationHash }
    LaunchedEffect(availability, locationHash, locationGroup) {
        if (availability != MediaCatalogAvailability.LOADING && locationGroup == null) locationHash = null
    }
    val reviewHash = compareHash ?: closedPendingHash
    val authoritativeComparison = groups.firstOrNull { it.hash == reviewHash }
    val retainedLive = retainedComparison?.takeIf { it.hash == reviewHash }?.let { group ->
        DuplicateReviewPolicy.liveGroups(listOf(group), liveItems.values.toList()).singleOrNull()
    }
    val comparison = if (catalogVisible && compareHash != null) authoritativeComparison ?: retainedLive else null
    val checkingComparison = catalogVisible && reviewHash != null && authoritativeComparison == null && retainedLive != null
    LaunchedEffect(reviewHash, authoritativeComparison) {
        if (authoritativeComparison != null) {
            if (compareHash != null) retainedComparison = authoritativeComparison
            else { closedPendingHash = null; retainedComparison = null }
        }
    }
    LaunchedEffect(availability, state.loading, reviewHash, authoritativeComparison, retainedLive) {
        if (state.loading && compareHash == null) {
            closedPendingHash = null
            retainedComparison = null
        }
        if (availability == MediaCatalogAvailability.PERMISSION_REQUIRED || availability == MediaCatalogAvailability.ERROR ||
            (catalogVisible && reviewHash != null && authoritativeComparison == null && retainedLive == null)
        ) {
            compareHash = null
            closedPendingHash = null
            retainedComparison = null
        }
    }
    fun compare(group: DuplicateGroup, uri: String? = null) {
        closedPendingHash = null
        compareHash = group.hash
        initialCompareUri = uri
        retainedComparison = group
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val shortResults = maxHeight < 420.dp && maxWidth >= 720.dp * fontScale && groups.isNotEmpty()
        LaunchedEffect(catalogVisible, groups, shortResults) {
            val requestedHash = groupToRestore
            if (catalogVisible && requestedHash != null && groups.isNotEmpty()) {
                val index = groups.indexOfFirst { it.hash == requestedHash }
                if (index >= 0) listState.scrollToItem(index + if (shortResults) 1 else 3)
                groupToRestore = null
            }
        }
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            if (catalogVisible && !checkingComparison) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(if (shortResults) 2 else 1),
                    modifier = Modifier.weight(1f).semantics { contentDescription = "중복 파일 목록" },
                    state = listState, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(if (shortResults) 4.dp else 8.dp),
                    contentPadding = PaddingValues(top = if (shortResults) 4.dp else 12.dp, bottom = if (shortResults) 8.dp else 16.dp),
                ) {
                    if (shortResults) {
                        item("intro", span = { GridItemSpan(maxLineSpan) }) {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                if (state.access == MediaAccess.PARTIAL) DuplicateScopeNotice(accessAction, openPermissionSettings != null)
                                CompactDuplicateSummary(state.scan, groups.size, candidates, replacementNotice, liveItems.isNotEmpty(), actions, showTitle)
                            }
                        }
                    } else {
                        item("intro", span = { GridItemSpan(maxLineSpan) }) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                DuplicateIntro(showTitle)
                                if (state.access == MediaAccess.PARTIAL) DuplicateScopeNotice(accessAction, openPermissionSettings != null)
                            }
                        }
                        item("scan", span = { GridItemSpan(maxLineSpan) }) { DuplicateScanSummary(state.scan, liveItems.isNotEmpty(), actions) }
                    }
                    if (groups.isEmpty()) {
                        item("empty", span = { GridItemSpan(maxLineSpan) }) { EmptyState(
                            if (state.scan.phase == ScanPhase.COMPLETE) "현재 확인된 중복 파일이 없습니다" else "중복 사본을 찾아보세요",
                            if (state.scan.phase == ScanPhase.COMPLETE) "접근 범위나 파일이 바뀌었다면 다시 검사할 수 있습니다." else "검사를 시작하면 같은 내용의 파일이 묶여 표시됩니다.", Icons.Outlined.CopyAll,
                            scene = if (state.scan.phase == ScanPhase.COMPLETE) GalliScene.EMPTY else GalliScene.SEARCH,
                        ) }
                    } else {
                        if (!shortResults) item("selection", span = { GridItemSpan(maxLineSpan) }) {
                            Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(GalliUiMetrics.cardCorner)).padding(horizontal = 10.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Column(Modifier.weight(1f).widthIn(min = 130.dp).align(Alignment.CenterVertically)) {
                                        Text("전체 ${groups.size}묶음 · 후보 ${candidates.size}개", style = MaterialTheme.typography.titleSmall)
                                        Text("정리 후보 용량 ${bytesLabel(duplicateBytes(candidates))}", style = MaterialTheme.typography.bodySmall, color = Muted)
                                    }
                                    DuplicateGlobalSelection(candidates.size, replacementNotice, actions.selectRecommended,
                                        Modifier.align(Alignment.CenterVertically))
                                }
                                Text("정리 후보 용량순 · 보호 파일·즐겨찾기 제외", style = MaterialTheme.typography.bodySmall, color = Muted)
                                DuplicateSelectionNotice(candidates.size, replacementNotice)
                            }
                        }
                        groups.forEachIndexed { index, group ->
                            val roles = rolesByHash.getValue(group.hash)
                            val selectedInGroup = roles.candidates.count { it.uri in state.selected }
                            item("group:${group.hash}", span = { GridItemSpan(maxLineSpan) }) {
                                DuplicateGroupCard(
                                    index = index,
                                    group = group,
                                    roles = roles,
                                    selected = state.selected,
                                    selectedInGroup = selectedInGroup,
                                    totalSelected = selected.size,
                                    compact = shortResults,
                                    onLocations = { locationHash = group.hash },
                                    onCompare = { uri -> compare(group, uri) },
                                    onSelectGroup = { actions.selectGroupCandidates(group) },
                                    onToggle = actions.toggleSelection,
                                )
                            }
                        }
                    }
                }
            } else {
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(top = 12.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (showTitle) DuplicateIntro(showTitle = true, showDescription = false)
                    when (availability) {
                        MediaCatalogAvailability.PERMISSION_REQUIRED -> EmptyState(
                            "미디어 접근이 필요합니다", "접근을 허용한 사진과 동영상에서 중복 파일을 찾습니다.", Icons.Outlined.CopyAll,
                            action = { ActionButton(
                                if (openPermissionSettings == null) "접근 허용" else "앱 권한 설정",
                                accessAction, Modifier.fillMaxWidth(), filled = true,
                            ) },
                            scene = GalliScene.SEARCH,
                        )
                        MediaCatalogAvailability.ERROR -> EmptyState(
                            "파일을 불러오지 못했습니다", state.catalogError.orEmpty(), Icons.Outlined.Info,
                            action = { ActionButton("다시 시도", actions.refresh, filled = true) },
                        )
                        MediaCatalogAvailability.LOADING -> EmptyState(
                            "미디어를 불러오고 있습니다", "현재 접근 권한으로 파일을 확인하고 있습니다.", Icons.Outlined.CopyAll,
                            action = { CircularProgressIndicator(Modifier.size(28.dp)) }, scene = GalliScene.SEARCH,
                        )
                        MediaCatalogAvailability.READY -> EmptyState(
                            "중복 결과를 확인하고 있습니다", "남길 파일과 정리 후보를 다시 확인한 뒤 목록을 표시합니다.",
                            Icons.Outlined.CopyAll, scene = GalliScene.SEARCH,
                        )
                    }
                    if (state.scan.phase == ScanPhase.COMPLETE) {
                        DuplicateCompleteSummary(state.scan, false, actions.startScan, previous = true)
                    }
                }
            }
            if (!checkingComparison && selected.isNotEmpty()) DuplicateSelectionBar(selected, actions.clearSelection, shortResults) { trash(selected) }
        }
    }
    if (locationGroup != null && comparison == null && !checkingComparison) {
        DuplicateLocationDialog(
            group = locationGroup,
            roles = rolesByHash.getValue(locationGroup.hash),
            selectedUris = state.selected,
            actionsEnabled = catalogVisible && !state.loading,
            onDismiss = { locationHash = null },
            onDetails = { file -> compare(locationGroup, file.uri) },
            onChooseKeeper = actions.chooseKeeper,
            onToggle = actions.toggleSelection,
            onKeepAll = actions.keepAll,
        )
    }
    if (comparison != null) DuplicateCompareDialog(
        group = comparison, preferredKeeperUri = state.duplicateKeepers[comparison.hash], selectedUris = state.selected,
        protectedFolders = state.protectedFolders, onDismiss = {
            if (checkingComparison) closedPendingHash = compareHash else retainedComparison = null
            compareHash = null
        },
        onOpen = open, onChooseKeeper = actions.chooseKeeper, onToggleSelection = actions.toggleSelection,
        onProtect = actions.setProtected, initialItemUri = initialCompareUri, actionsEnabled = authoritativeComparison != null,
    )
}

@Composable
private fun DuplicateGroupCard(
    index: Int,
    group: DuplicateGroup,
    roles: DuplicateRoles,
    selected: Set<String>,
    selectedInGroup: Int,
    totalSelected: Int,
    compact: Boolean,
    onLocations: () -> Unit,
    onCompare: (String?) -> Unit,
    onSelectGroup: () -> Unit,
    onToggle: (String) -> Unit,
) {
    val ordered = remember(group.items, roles) {
        (listOf(roles.keeper) + roles.kept.filterNot { it.uri == roles.keeper.uri } + roles.candidates)
            .distinctBy { it.uri }
    }
    val rowState = rememberLazyListState()
    val additions = duplicateGroupAdditionCount(roles.candidates.size, selectedInGroup, totalSelected)
    val groupLabel = duplicateGroupSelectionLabel(roles.candidates.size, selectedInGroup, totalSelected)
    LaunchedEffect(roles.keeper.uri) { rowState.scrollToItem(0) }
    Column(
        Modifier.fillMaxWidth()
            .background(Panel, RoundedCornerShape(GalliUiMetrics.cardCorner))
            .padding(horizontal = if (compact) 8.dp else 10.dp, vertical = if (compact) 4.dp else 10.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 8.dp),
    ) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 0.dp else 4.dp),
        ) {
            Column(Modifier.weight(1f).widthIn(min = if (compact) 100.dp else 130.dp)
                .align(Alignment.CenterVertically)) {
                Text("중복 묶음 ${index + 1} · ${group.items.size}개",
                    style = MaterialTheme.typography.titleSmall)
                Text(
                    "정리 후보 ${roles.candidates.size}개 · ${bytesLabel(duplicateBytes(roles.candidates))}",
                    style = MaterialTheme.typography.bodySmall, color = Muted,
                )
                if (selectedInGroup > 0) Text(
                    "이 묶음 ${selectedInGroup}개 선택", style = MaterialTheme.typography.labelSmall, color = Primary,
                )
            }
            ActionButton("남길 위치", onLocations, Modifier.align(Alignment.CenterVertically)
                .semantics { contentDescription = "중복 묶음 ${index + 1} 남길 위치" }, filled = totalSelected == 0)
            ActionButton("비교", { onCompare(null) }, Modifier.align(Alignment.CenterVertically)
                .semantics { contentDescription = "중복 묶음 ${index + 1} 비교" })
            ActionButton(
                groupLabel,
                onSelectGroup,
                Modifier.align(Alignment.CenterVertically).semantics {
                    contentDescription = "중복 묶음 ${index + 1} 후보 선택"
                    stateDescription = if (additions > 0 && totalSelected > 0) "$groupLabel, 현재 ${totalSelected}개 선택 유지" else groupLabel
                },
                enabled = additions > 0,
            )
        }
        if (additions > 0 && additions < roles.candidates.size - selectedInGroup) {
            val prefix = if (totalSelected > 0) "현재 선택한 ${totalSelected}개를 유지하고 " else ""
            Text("${prefix}남은 후보 ${roles.candidates.size - selectedInGroup}개 중 앞 ${additions}개만 선택합니다.",
                style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = "중복 묶음 ${index + 1} 파일 가로 목록"
            },
            state = rowState,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(top = 4.dp, bottom = 4.dp, end = 12.dp),
        ) {
            horizontalItems(ordered, key = { it.uri }) { item ->
                DuplicateHorizontalMediaCard(
                    item = item,
                    roles = roles,
                    selected = selected,
                    atLimit = totalSelected >= SelectionPolicy.MAX_SELECTION_SIZE,
                    compact = compact,
                    onCompare = { onCompare(item.uri) },
                    onToggle = { onToggle(item.uri) },
                )
            }
        }
    }
}

@Composable
private fun DuplicateHorizontalMediaCard(
    item: MediaItem,
    roles: DuplicateRoles,
    selected: Set<String>,
    atLimit: Boolean,
    compact: Boolean,
    onCompare: () -> Unit,
    onToggle: () -> Unit,
) {
    val isKeeper = item.uri == roles.keeper.uri
    val candidate = item.uri in roles.candidateUris
    val checked = candidate && item.uri in selected
    val path = item.relativePath.ifBlank { "기본 폴더" }
    val shape = RoundedCornerShape(GalliUiMetrics.cardCorner)
    val safe = GalliTone.Safe.colors
    val statusColor = when {
        checked -> Ink
        !candidate -> safe.accent
        else -> Muted
    }
    val borderColor = if (isKeeper || checked) statusColor else Line
    val candidateControl: @Composable () -> Unit = {
        if (candidate) {
            SelectBox(checked, enabled = checked || !atLimit, description = "${item.displayName}, $path 정리 후보 선택",
                onClick = onToggle, modifier = Modifier.semantics {
                    stateDescription = when {
                        checked -> "선택됨, 이 파일 선택 해제"
                        atLimit -> "선택 한도 ${SelectionPolicy.MAX_SELECTION_SIZE}개에 도달했습니다."
                        else -> "선택 안 됨"
                    }
                })
        } else {
            Box(Modifier.size(48.dp).semantics { contentDescription = "${item.displayName} 남김" },
                contentAlignment = Alignment.Center) {
                Box(Modifier.size(28.dp).background(safe.container, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center) {
                    GalliIcon(if (item.isProtected || item.hasFolderProtection(roles.protectedFolders))
                        Icons.Outlined.Lock else Icons.Outlined.PushPin, null, Modifier.size(17.dp), tint = safe.onContainer)
                }
            }
        }
    }
    Column(
        Modifier.width((if (compact) 112.dp else 132.dp) * LocalDensity.current.fontScale.coerceAtLeast(1f))
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .border(if (isKeeper || checked) 2.dp else 1.dp, borderColor, shape)
            .padding(6.dp)
            .semantics { contentDescription = "${item.displayName}, $path, ${roles.label(item, selected)}" },
        verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp),
    ) {
        Box(
            Modifier.fillMaxWidth().height(if (compact) 68.dp else 116.dp)
                .clip(RoundedCornerShape(GalliUiMetrics.buttonCorner)),
        ) {
            MediaThumbnail(item, Modifier.fillMaxSize().plainClick(action = onCompare))
            Box(Modifier.align(Alignment.TopEnd)) { candidateControl() }
        }
        Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).plainClick(action = onCompare)) {
            Text(item.displayName, maxLines = 1, overflow = TextOverflow.StartEllipsis,
                style = MaterialTheme.typography.labelSmall)
            Text(path, maxLines = 1, overflow = TextOverflow.StartEllipsis,
                style = MaterialTheme.typography.labelSmall, color = Muted)
            if (!compact) Text(
                bytesLabel(item.sizeBytes) +
                    if (item.kind == MediaKind.VIDEO) " · ${durationLabel(item.durationMs)}" else "",
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = Muted,
            )
            Text(
                roles.label(item, selected), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall, color = statusColor,
            )
        }
    }
}

@Composable
private fun DuplicateIntro(showTitle: Boolean, showDescription: Boolean = true) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (showTitle) Text("중복 정리", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        if (showDescription) Text(
            "허용한 사진과 영상에서 내용이 같은 파일을 찾아요. 남길 위치를 정하고 정리할 사본만 고르세요.",
            style = MaterialTheme.typography.bodyMedium, color = Muted,
        )
    }
}

@Composable
private fun DuplicateScopeNotice(accessAction: () -> Unit, useSettings: Boolean) {
    GalliInlineNotice(
        "접근을 허용한 사진·동영상만 검사하고 결과에 표시합니다.",
        if (useSettings) "앱 권한 설정" else "접근 범위 변경", accessAction, Icons.Outlined.PhotoLibrary,
    )
}

@Composable
private fun DuplicateGlobalSelection(count: Int, replacementNotice: String?, select: () -> Unit, modifier: Modifier = Modifier) {
    val limit = SelectionPolicy.MAX_SELECTION_SIZE
    val label = if (replacementNotice != null) "앞 ${limit}개로 변경" else duplicateSelectionLabel(count)
    ActionButton(label, select, modifier.semantics {
        contentDescription = "중복 정리 후보 선택"
        stateDescription = replacementNotice ?: if (count > limit) "전체 묶음에서 앞 ${limit}개 선택" else "전체 묶음, $label"
    }, enabled = count > 0)
}

@Composable
private fun DuplicateSelectionNotice(count: Int, replacementNotice: String?, modifier: Modifier = Modifier) {
    val limit = SelectionPolicy.MAX_SELECTION_SIZE
    if (count > limit) Text(replacementNotice ?: "전체 ${count}개 중 한 번에 최대 ${limit}개를 선택합니다.",
        modifier, style = MaterialTheme.typography.labelMedium, color = if (replacementNotice == null) Muted else Ink)
}

@Composable
private fun CompactDuplicateSummary(scan: ScanState, groupCount: Int, candidates: List<MediaItem>, replacementNotice: String?, canScan: Boolean, actions: DuplicatesScreenActions, showTitle: Boolean) {
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(GalliUiMetrics.cardCorner))) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f).semantics {
                if (scan.phase == ScanPhase.COMPLETE) contentDescription = "중복 검사 완료 요약"
                liveRegion = LiveRegionMode.Polite
            }) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (showTitle) Text("중복 정리", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                    Text("전체 ${groupCount}묶음 · 정리 후보 ${candidates.size}개", style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                val status = if (scan.phase == ScanPhase.COMPLETE) completedScanLabel(scan)
                    else scanTitle(scan) + if (scan.total > 0) " · ${scan.completed} / ${scan.total}개" else ""
                Text("정리 후보 용량 ${bytesLabel(duplicateBytes(candidates))} · $status", style = MaterialTheme.typography.bodySmall, color = Muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            DuplicateGlobalSelection(candidates.size, replacementNotice, actions.selectRecommended)
            when (scan.phase) {
                ScanPhase.RUNNING, ScanPhase.QUEUED -> ActionButton("일시정지", actions.pauseScan, icon = Icons.Outlined.Pause)
                ScanPhase.PAUSED -> ActionButton("계속 검사", actions.resumeScan, filled = true, icon = Icons.Outlined.PlayArrow)
                ScanPhase.COMPLETE -> ActionButton("다시 검사", actions.startScan, enabled = canScan)
                else -> ActionButton("검사 시작", actions.startScan, filled = true, enabled = canScan, icon = Icons.Outlined.Search)
            }
        }
        if (scan.phase != ScanPhase.COMPLETE) {
            Text("상태 · ${scanTitle(scan)}", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelMedium, color = Muted)
            DuplicateScanProgress(scan)
            if (scan.message.isNotBlank()) Text(scan.message, Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        DuplicateSelectionNotice(candidates.size, replacementNotice, Modifier.padding(horizontal = 8.dp))
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun DuplicateScanSummary(scan: ScanState, canScan: Boolean, actions: DuplicatesScreenActions) {
    if (scan.phase == ScanPhase.COMPLETE) {
        DuplicateCompleteSummary(scan, canScan, actions.startScan)
        return
    }
    Column(Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(GalliUiMetrics.cardCorner)).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(scanTitle(scan), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (scan.total > 0) Text("${scan.completed} / ${scan.total}개 · 건너뜀 ${scan.skipped}개", style = MaterialTheme.typography.bodySmall, color = Muted)
                if (scan.phase == ScanPhase.FAILED) Text("기존 검사 결과는 확인 후 사용하세요. 다시 검사할 수 있습니다.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                if (scan.phase == ScanPhase.PAUSED) Text("일시정지 중입니다. 계속 검사를 눌러 재개할 수 있습니다.", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            when (scan.phase) {
                ScanPhase.RUNNING, ScanPhase.QUEUED -> ActionButton("일시정지", actions.pauseScan, icon = Icons.Outlined.Pause)
                ScanPhase.PAUSED -> ActionButton("계속 검사", actions.resumeScan, filled = true, icon = Icons.Outlined.PlayArrow)
                else -> ActionButton("검사 시작", actions.startScan, filled = true, enabled = canScan, icon = Icons.Outlined.Search)
            }
        }
        DuplicateScanProgress(scan)
        if (scan.message.isNotBlank()) Text(scan.message, style = MaterialTheme.typography.bodySmall, color = if (scan.phase == ScanPhase.FAILED) MaterialTheme.colorScheme.error else Muted)
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun DuplicateCompleteSummary(scan: ScanState, canScan: Boolean, startScan: () -> Unit, previous: Boolean = false) {
    FlowRow(
        Modifier.fillMaxWidth().background(Panel, RoundedCornerShape(GalliUiMetrics.cardCorner)).padding(12.dp)
            .semantics { contentDescription = if (previous) "이전 중복 검사 기록" else "중복 검사 완료 요약" },
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            completedScanLabel(scan, previous),
            Modifier.weight(1f).widthIn(min = 130.dp).align(Alignment.CenterVertically)
                .semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall, color = Muted,
        )
        if (!previous) ActionButton("다시 검사", startScan, Modifier.align(Alignment.CenterVertically), enabled = canScan)
    }
}

private fun completedScanLabel(scan: ScanState, previous: Boolean = false): String =
    "${if (previous) "이전" else "최근"} 검사 기록 · 해시를 확인한 파일 ${scan.completed}개" +
        if (scan.skipped > 0) " · ${scan.skipped}개 건너뜀" else ""

@Composable
private fun DuplicateScanProgress(scan: ScanState) {
    if (scan.total > 0 || scan.phase == ScanPhase.RUNNING || scan.phase == ScanPhase.QUEUED) {
        val processed = (scan.completed.toLong() + scan.skipped).coerceIn(0L, scan.total.coerceAtLeast(0).toLong())
        val progress = if (scan.total > 0) processed.toFloat() / scan.total else 0f
        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(12.dp)).background(Line).semantics {
            contentDescription = "중복 검사 진행률"
            progressBarRangeInfo = if (scan.total > 0) ProgressBarRangeInfo(progress, 0f..1f) else ProgressBarRangeInfo.Indeterminate
            stateDescription = if (scan.total > 0) "전체 ${scan.total}개 중 ${processed}개 처리" else "검사할 파일을 확인하고 있습니다"
        }) {
            if (progress > 0) Box(Modifier.fillMaxWidth(progress).fillMaxHeight().background(Ink, RoundedCornerShape(12.dp)))
        }
    }
}

@Composable
private fun DuplicateSelectionBar(selected: List<MediaItem>, clear: () -> Unit, compact: Boolean = false, trash: () -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(vertical = if (compact) 4.dp else 6.dp),
        shape = RoundedCornerShape(GalliUiMetrics.cardCorner), color = Panel) {
        BoxWithConstraints(if (compact) Modifier.padding(horizontal = 8.dp) else Modifier.padding(10.dp)) {
            if (maxWidth >= 620.dp) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("총 ${selected.size}개 선택 · 파일 용량 ${bytesLabel(duplicateBytes(selected))}", Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
                TextAction("선택 해제", clear, Modifier.semantics { contentDescription = "전체 ${selected.size}개 선택 해제" })
                ActionButton("이번에 담은 파일 ${selected.size}개 확인", trash, filled = true, icon = Icons.Outlined.Inbox)
            } else Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("총 ${selected.size}개 선택 · ${bytesLabel(duplicateBytes(selected))}", Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
                    TextAction("선택 해제", clear, Modifier.semantics { contentDescription = "전체 ${selected.size}개 선택 해제" })
                }
                ActionButton("이번에 담은 파일 ${selected.size}개 확인", trash, Modifier.fillMaxWidth(), filled = true, icon = Icons.Outlined.Inbox)
            }
        }
    }
}

private fun scanTitle(scan: ScanState): String = when (scan.phase) {
    ScanPhase.IDLE -> "아직 검사하지 않았습니다"
    ScanPhase.QUEUED -> "검사를 준비하고 있습니다"
    ScanPhase.RUNNING -> "중복 파일을 검사하고 있습니다"
    ScanPhase.PAUSED -> "검사를 일시정지했습니다"
    ScanPhase.COMPLETE -> "검사를 마쳤습니다"
    ScanPhase.FAILED -> "검사를 완료하지 못했습니다"
}
