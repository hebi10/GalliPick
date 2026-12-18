package com.hebi.gallipick.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import com.hebi.gallipick.domain.DateField
import com.hebi.gallipick.domain.DuplicateGroup
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.SelectionPolicy
import java.util.Locale

@Composable
internal fun DuplicateCompareDialog(
    group: DuplicateGroup,
    preferredKeeperUri: String?,
    selectedUris: Set<String>,
    protectedFolders: Set<String>,
    onDismiss: () -> Unit,
    onOpen: (MediaItem) -> Unit,
    onChooseKeeper: (DuplicateGroup, String) -> Unit,
    onToggleSelection: (String) -> Unit,
    onProtect: (MediaItem, Boolean) -> Unit,
    initialItemUri: String? = null,
    actionsEnabled: Boolean = true,
) {
    MediaViewerDialog(onDismiss) { modifier ->
        DuplicateCompareContent(group, preferredKeeperUri, selectedUris, protectedFolders, onDismiss, onOpen,
            onChooseKeeper, onToggleSelection, onProtect, modifier, initialItemUri, actionsEnabled)
    }
}

@Composable
internal fun DuplicateCompareContent(
    group: DuplicateGroup,
    preferredKeeperUri: String?,
    selectedUris: Set<String>,
    protectedFolders: Set<String>,
    onDismiss: () -> Unit,
    onOpen: (MediaItem) -> Unit,
    onChooseKeeper: (DuplicateGroup, String) -> Unit,
    onToggleSelection: (String) -> Unit,
    onProtect: (MediaItem, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    initialItemUri: String? = null,
    actionsEnabled: Boolean = true,
) {
    if (group.items.size < 2) return
    val roles = remember(group, preferredKeeperUri, protectedFolders) {
        duplicateRoles(group, preferredKeeperUri, protectedFolders)
    }
    // The results screen shares its selection across groups. Only live candidates in this one can move.
    val selectedInGroup = roles.candidates.filter { it.uri in selectedUris }
    val selectionAtLimit = selectedUris.size >= SelectionPolicy.MAX_SELECTION_SIZE
    val ordered = remember(group.items, roles) {
        (listOf(roles.keeper) + roles.kept.filterNot { it.uri == roles.keeper.uri } + roles.candidates)
            .distinctBy { it.uri }
    }
    var focusedUri by rememberSaveable(group.hash, initialItemUri) {
        mutableStateOf(initialItemUri?.takeIf { uri -> ordered.any { it.uri == uri } } ?: roles.keeper.uri)
    }
    val focusedIndex = ordered.indexOfFirst { it.uri == focusedUri }.coerceAtLeast(0)
    val focused = ordered[focusedIndex]
    val photos = ordered.filter { it.kind == MediaKind.PHOTO }
    var compareAB by rememberSaveable(group.hash) { mutableStateOf(false) }
    var showAdvanced by rememberSaveable(group.hash) { mutableStateOf(false) }
    var firstUri by rememberSaveable(group.hash) { mutableStateOf<String?>(null) }
    var secondUri by rememberSaveable(group.hash) { mutableStateOf<String?>(null) }
    var showPhotoPicker by rememberSaveable(group.hash) { mutableStateOf(false) }
    val defaultFirst = photos.firstOrNull { it.uri == roles.keeper.uri } ?: photos.firstOrNull()
    val defaultSecond = photos.firstOrNull { it.uri != defaultFirst?.uri && it.uri in roles.candidateUris }
        ?: photos.firstOrNull { it.uri != defaultFirst?.uri }
    val firstPhoto = photos.firstOrNull { it.uri == firstUri } ?: defaultFirst
    val secondPhoto = photos.firstOrNull { it.uri == secondUri && it.uri != firstPhoto?.uri }
        ?: defaultSecond?.takeIf { it.uri != firstPhoto?.uri }
        ?: photos.firstOrNull { it.uri != firstPhoto?.uri }
    val showingAB = compareAB && firstPhoto != null && secondPhoto != null
    val comparisonScroll = key(showingAB) { rememberScrollState() }
    val rowState = rememberLazyListState()
    LaunchedEffect(roles.keeper.uri, initialItemUri) { rowState.scrollToItem(focusedIndex) }
    val coordinator = remember(group.hash) { PreviewPlaybackCoordinator() }
    DisposableEffect(coordinator) { onDispose { coordinator.pauseActive() } }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val compact = maxHeight < 420.dp || maxWidth < 350.dp
        val compactTitle = maxWidth < 380.dp * fontScale
        val pinDecision = maxHeight >= 500.dp * fontScale
        val pagePadding = 12.dp
        val stripPadding = 2.dp
        val cardSpacing = 8.dp
        val visibleCount = minOf(ordered.size, 3)
        val available = maxWidth - (pagePadding + stripPadding) * 2 - cardSpacing * (visibleCount - 1)
        val maxCardWidth = if (maxWidth >= 900.dp) 184.dp else 164.dp
        val cardWidth = (available / visibleCount).coerceIn(104.dp * fontScale, maxCardWidth * fontScale)
        val thumbnailHeight = when {
            compact -> 72.dp
            maxWidth >= 900.dp -> 124.dp
            else -> minOf(106.dp, cardWidth * .8f)
        }.coerceAtLeast(64.dp * fontScale)
        val previewHeight = when {
            maxHeight < 420.dp -> 180.dp
            maxWidth >= 900.dp -> 380.dp
            maxWidth >= 720.dp -> 320.dp
            else -> 260.dp
        }
        val chooser: @Composable () -> Unit = {
            DuplicateKeeperActions(
                keeper = roles.keeper,
                remainingCount = ordered.size - selectedInGroup.size,
                selectedItems = selectedInGroup,
                item = focused.takeUnless { showingAB },
                selected = focused.uri in roles.candidateUris && focused.uri in selectedUris,
                canSelect = focused.uri in roles.candidateUris,
                selectionAtLimit = selectionAtLimit,
                actionsEnabled = actionsEnabled,
                onChooseKeeper = { onChooseKeeper(group, focused.uri) },
                onToggleSelection = { onToggleSelection(focused.uri) },
            )
        }
        Column(Modifier.fillMaxSize().padding(horizontal = pagePadding)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("중복 파일 비교", Modifier.weight(1f).semantics { heading() },
                    style = if (compactTitle) MaterialTheme.typography.titleMedium
                        else MaterialTheme.typography.titleLarge)
                if (photos.size >= 2) TextButton(onClick = {
                    if (!showingAB) {
                        firstUri = defaultFirst?.uri
                        secondUri = defaultSecond?.uri
                    }
                    showPhotoPicker = false
                    compareAB = !showingAB
                },
                    modifier = Modifier.semantics { contentDescription = "중복 A/B 사진 비교 전환" }) {
                    Text(if (showingAB) "한 장 보기" else "두 장 비교")
                }
                IconAction("비교 닫기", Icons.Outlined.Close, onClick = { coordinator.pauseActive(); onDismiss() })
            }
            if (!actionsEnabled) Text(
                "중복 결과를 다시 확인하고 있습니다. 확인 후 변경할 수 있습니다.",
                style = MaterialTheme.typography.bodySmall,
                color = Muted,
                modifier = Modifier.semantics { contentDescription = "중복 결과 확인 중" },
            )
            Column(Modifier.weight(1f).fillMaxWidth().testTag("duplicate-comparison-content").verticalScroll(comparisonScroll)) {
                if (!showingAB) {
                    Text("미리 보는 사본 ${focusedIndex + 1} / ${ordered.size} · 다른 사본을 눌러 비교",
                        style = MaterialTheme.typography.bodySmall, color = Muted,
                        modifier = Modifier.padding(bottom = 8.dp))
                    LazyRow(
                        Modifier.fillMaxWidth().semantics { contentDescription = "중복 파일 가로 비교 목록" },
                        state = rowState,
                        horizontalArrangement = Arrangement.spacedBy(cardSpacing),
                        contentPadding = PaddingValues(vertical = 4.dp, horizontal = stripPadding),
                    ) {
                        itemsIndexed(ordered, key = { _, item -> item.uri }) { index, item ->
                            val active = focused.uri == item.uri
                            val path = item.relativePath.ifBlank { "기본 폴더" }
                            val status = roles.comparisonLabel(item, selectedUris)
                            val shape = RoundedCornerShape(GalliUiMetrics.buttonCorner)
                            Column(
                                Modifier.width(cardWidth)
                                    .clip(shape)
                                    .then(if (active) Modifier.border(2.dp, Primary, shape) else Modifier)
                                    .plainClick(action = {
                                        coordinator.pauseActive()
                                        focusedUri = item.uri
                                    })
                                    .padding(4.dp)
                                    .semantics {
                                        contentDescription = "${item.displayName} 비교 대상"
                                        val view = if (active) "현재 미리 보는 파일, " else ""
                                        stateDescription = "사본 ${index + 1} / ${ordered.size}, $path, $view$status"
                                    },
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Box(Modifier.fillMaxWidth().height(thumbnailHeight)) {
                                    MediaThumbnail(item, Modifier.fillMaxSize(), contentDescription = null)
                                    if (item.uri == roles.keeper.uri) {
                                        KeeperBadge(Modifier.align(Alignment.TopStart))
                                    }
                                    if (active) Text("미리보기", style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.align(Alignment.BottomStart)
                                            .background(Ink, RoundedCornerShape(topEnd = 6.dp))
                                            .padding(horizontal = 6.dp, vertical = 2.dp), color = AppSurface)
                                }
                                Text(item.displayName, maxLines = 1, softWrap = false, overflow = TextOverflow.MiddleEllipsis,
                                    style = MaterialTheme.typography.labelMedium)
                                Text(path.trimEnd('/'), maxLines = 1, softWrap = false, overflow = TextOverflow.StartEllipsis,
                                    style = MaterialTheme.typography.bodySmall, color = Muted)
                                Text(roles.thumbnailStatus(item, selectedUris),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = roles.comparisonStatusColor(item, selectedUris))
                            }
                        }
                    }
                }
                Spacer(Modifier.height(8.dp))
                if (showingAB && firstPhoto != null && secondPhoto != null) {
                    if (!pinDecision) chooser()
                    if (photos.size > 2) {
                        ActionButton("비교할 사진 변경", { showPhotoPicker = true })
                        Spacer(Modifier.height(8.dp))
                    }
                    ABPhotoComparison(
                        a = firstPhoto, b = secondPhoto,
                        selectedUris = selectedInGroup.mapTo(hashSetOf()) { it.uri },
                        canSelect = { item -> item.uri in roles.candidateUris },
                        onToggleCandidate = { item -> onToggleSelection(item.uri) },
                        onOpenMedia = { item -> coordinator.pauseActive(); onOpen(item) },
                        modifier = Modifier.fillMaxWidth(),
                        allowEditing = actionsEnabled,
                        keeperUri = roles.keeper.uri,
                        onChooseKeeper = { item -> onChooseKeeper(group, item.uri) },
                        onProtect = { item -> onProtect(item, !item.isProtected) },
                        canProtect = { item -> !item.hasFolderProtection(roles.protectedFolders) },
                        statusLabel = { item -> roles.comparisonLabel(item, selectedUris) },
                        duplicateControls = true,
                        selectionAtLimit = selectionAtLimit,
                    )
                } else key(focused.uri, focused.fingerprint, focused.volumeVersion) {
                    DuplicateComparePanel(
                        slot = "선택 파일",
                        item = focused,
                        roles = roles,
                        selectedUris = selectedUris,
                        coordinator = coordinator,
                        actionsEnabled = actionsEnabled,
                        onOpen = { coordinator.pauseActive(); onOpen(focused) },
                        onProtect = { onProtect(focused, !focused.isProtected) },
                        previewHeight = previewHeight,
                        decision = chooser.takeUnless { pinDecision },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                TextButton(onClick = { showAdvanced = !showAdvanced }, modifier = Modifier.semantics {
                    stateDescription = if (showAdvanced) "펼쳐짐" else "접힘"
                }) {
                    GalliIcon(if (showAdvanced) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("고급 검사 정보")
                }
                if (showAdvanced) {
                    Text("SHA-256 · 파일 전체 내용", style = MaterialTheme.typography.bodySmall, color = Muted)
                    SelectionContainer { Text(group.hash, style = MaterialTheme.typography.bodySmall) }
                }
                Spacer(Modifier.height(12.dp))
            }
            if (pinDecision) Box(Modifier.padding(vertical = 8.dp)) { chooser() }
        }
    }
    if (showPhotoPicker && showingAB && photos.size > 2 && firstPhoto != null && secondPhoto != null) {
        DuplicatePhotoPicker(
            photos, firstPhoto, secondPhoto, onDismiss = { showPhotoPicker = false },
            onChoose = { left, item ->
                if (left) {
                    if (item.uri == secondPhoto.uri) secondUri = firstPhoto.uri
                    firstUri = item.uri
                } else {
                    if (item.uri == firstPhoto.uri) firstUri = secondPhoto.uri
                    secondUri = item.uri
                }
                showPhotoPicker = false
            },
        )
    }
}

@Composable
private fun DuplicatePhotoPicker(
    photos: List<MediaItem>,
    first: MediaItem,
    second: MediaItem,
    onDismiss: () -> Unit,
    onChoose: (Boolean, MediaItem) -> Unit,
) {
    var left by rememberSaveable { mutableStateOf(true) }
    val selectedUri = if (left) first.uri else second.uri
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("비교할 사진 변경") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ActionButton("왼쪽 사진", { left = true },
                        Modifier.weight(1f).fillMaxHeight().semantics { selected = left }, filled = left)
                    ActionButton("오른쪽 사진", { left = false },
                        Modifier.weight(1f).fillMaxHeight().semantics { selected = !left }, filled = !left)
                }
                LazyColumn(Modifier.heightIn(max = 248.dp)) {
                    items(photos, key = { it.uri }) { item ->
                        val chosen = item.uri == selectedUri
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = GalliUiMetrics.touchTarget)
                                .selectable(chosen, role = Role.RadioButton, onClick = { onChoose(left, item) })
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = chosen, onClick = null, modifier = Modifier.padding(end = 10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.displayName, style = MaterialTheme.typography.labelLarge)
                                Text(item.relativePath.ifBlank { "기본 폴더" }, style = MaterialTheme.typography.bodySmall,
                                    color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextAction("닫기", onDismiss) },
    )
}

@Composable
private fun KeeperBadge(modifier: Modifier = Modifier) {
    Row(
        modifier.background(Primary, RoundedCornerShape(bottomEnd = 8.dp))
            .padding(horizontal = 6.dp, vertical = 4.dp)
            .testTag("duplicate-keeper-badge")
            // The thumbnail already announces the keeper and the reason it is kept.
            .clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GalliIcon(Icons.Outlined.PushPin, null, Modifier.size(16.dp), tint = OnPrimary)
        Text("남길 파일", style = MaterialTheme.typography.labelMedium, color = OnPrimary)
    }
}

private fun DuplicateRoles.comparisonLabel(item: MediaItem, selected: Set<String>): String = when {
    item.uri == keeper.uri -> label(item, selected)
    item.hasFolderProtection(protectedFolders) -> "폴더 보호 · 남김"
    item.isProtected -> "정리에서 제외됨"
    item.uri in candidateUris && item.uri in selected -> "휴지통 대상 · 선택됨"
    else -> label(item, selected)
}

// Keep the distinguishing state visible even when the full label would wrap below the thumbnail.
private fun DuplicateRoles.thumbnailStatus(item: MediaItem, selected: Set<String>): String = when {
    item.uri in candidateUris -> if (item.uri in selected) "선택됨" else "정리 후보"
    item.hasFolderProtection(protectedFolders) -> "폴더 보호"
    item.isProtected -> "보호됨"
    item.isFavorite -> "즐겨찾기"
    item.uri == preferredUri -> "직접 남김"
    else -> "남김 추천"
}

@Composable
private fun DuplicateRoles.comparisonStatusColor(item: MediaItem, selected: Set<String>) = when {
    item.uri !in candidateUris -> GalliTone.Safe.colors.accent
    item.uri in selected -> GalliTone.Destructive.colors.accent
    else -> Muted
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun DuplicateKeeperActions(
    keeper: MediaItem,
    remainingCount: Int,
    selectedItems: List<MediaItem>,
    item: MediaItem?,
    selected: Boolean,
    canSelect: Boolean,
    selectionAtLimit: Boolean,
    actionsEnabled: Boolean,
    onChooseKeeper: () -> Unit,
    onToggleSelection: () -> Unit,
) {
    val limitMessage = "전체 선택 한도 ${SelectionPolicy.MAX_SELECTION_SIZE}개"
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(GalliUiMetrics.cardCorner), color = Panel) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(
                Modifier.fillMaxWidth().semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("이 묶음에 남는 파일 ${remainingCount}개", style = MaterialTheme.typography.labelLarge,
                    color = GalliTone.Safe.colors.accent)
                Text("선택 ${selectedItems.size}개 (${bytesLabel(duplicateBytes(selectedItems))})",
                    style = MaterialTheme.typography.labelLarge, color = Ink)
                if (item == null && selectionAtLimit) {
                    Text(limitMessage, style = MaterialTheme.typography.labelMedium, color = Muted)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("남길 파일", style = MaterialTheme.typography.labelMedium, color = Muted)
                Text(keeper.displayName, Modifier.weight(1.5f, fill = false),
                    style = MaterialTheme.typography.labelMedium, maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis)
                if (keeper.relativePath.isNotBlank()) {
                    Text(keeper.relativePath.trimEnd('/'), Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodySmall, color = Muted,
                        maxLines = 1, overflow = TextOverflow.StartEllipsis)
                }
            }
            if (item != null && item.uri != keeper.uri) {
                val limitReached = selectionAtLimit && !selected
                val toggleEnabled = actionsEnabled && !limitReached
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    ActionButton(
                        "이 파일 남기기", onChooseKeeper,
                        Modifier.align(Alignment.CenterVertically)
                            .semantics { contentDescription = "선택 파일 남길 파일로 지정" },
                        enabled = actionsEnabled, icon = Icons.Outlined.PushPin, tone = GalliTone.Safe,
                    )
                    if (canSelect) Row(
                        Modifier.heightIn(min = GalliUiMetrics.touchTarget)
                            .toggleable(value = selected, enabled = toggleEnabled, role = Role.Checkbox,
                                onValueChange = { onToggleSelection() })
                            .semantics {
                                contentDescription = "선택 파일 정리 후보 선택"
                                if (limitReached) stateDescription = limitMessage
                            }
                            .padding(end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(GalliUiMetrics.touchTarget), contentAlignment = Alignment.Center) {
                            SelectionIndicator(selected, toggleEnabled)
                        }
                        Text(when {
                            selected -> "선택 해제"
                            limitReached -> limitMessage
                            else -> "휴지통 대상에 추가"
                        }, style = MaterialTheme.typography.labelMedium, color = if (toggleEnabled) Ink else Muted)
                    }
                }
            }
        }
    }
}

@Composable
private fun DuplicateComparePanel(
    slot: String,
    item: MediaItem,
    roles: DuplicateRoles,
    selectedUris: Set<String>,
    coordinator: PreviewPlaybackCoordinator,
    actionsEnabled: Boolean,
    onOpen: () -> Unit,
    onProtect: () -> Unit,
    previewHeight: Dp,
    decision: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val candidate = item.uri in roles.candidateUris
    val selected = candidate && item.uri in selectedUris
    val folderProtected = item.hasFolderProtection(roles.protectedFolders)
    Surface(modifier.semantics { contentDescription = "$slot 파일 비교 패널" },
        color = MaterialTheme.colorScheme.surface) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val metadataBeside = maxWidth >= 560.dp * fontScale.coerceAtMost(1.4f)
            val header: @Composable () -> Unit = {
                Column(Modifier.fillMaxWidth().padding(horizontal = if (metadataBeside) 12.dp else 4.dp,
                    vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(roles.comparisonLabel(item, selectedUris), style = MaterialTheme.typography.labelLarge,
                        color = roles.comparisonStatusColor(item, selectedUris))
                    Text(item.displayName, style = MaterialTheme.typography.titleSmall)
                    Text(item.relativePath.ifBlank { "기본 폴더" }, style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
            val details: @Composable (Modifier) -> Unit = { detailModifier ->
                Column(detailModifier.padding(horizontal = if (metadataBeside) 12.dp else 4.dp,
                    vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("파일 정보", style = MaterialTheme.typography.titleSmall, color = Muted)
                    Text("${bytesLabel(item.sizeBytes)} · ${String.format(Locale.KOREA, "%,d", item.sizeBytes)} B", style = MaterialTheme.typography.bodySmall)
                    Text("${item.width} × ${item.height}" + if (item.kind == MediaKind.VIDEO) " · ${durationLabel(item.durationMs)}" else "", style = MaterialTheme.typography.bodySmall)
                    val dateField = if (item.dateTakenMs > 0) DateField.CAPTURED else DateField.ADDED
                    Text("${dateFieldLabel(dateField)} ${dateLabel(item.capturedAt)}", style = MaterialTheme.typography.bodySmall)
                    if (!candidate) Text(roles.reason(item), style = MaterialTheme.typography.bodySmall, color = Muted)
                    else if (selected) Text("휴지통 이동은 결과 화면에서 한 번 더 확인합니다.",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                    DuplicateFileActions(item, folderProtected, actionsEnabled, onProtect, onOpen, actionContext = slot)
                }
            }
            val preview: @Composable (Modifier) -> Unit = { previewModifier ->
                if (item.kind == MediaKind.VIDEO) VideoPreview(item, previewModifier, coordinator = coordinator, controlLabel = slot)
                else PhotoPreview(item, previewModifier, compact = true, scrollingGestures = true)
            }
            Column(Modifier.fillMaxWidth()) {
                if (metadataBeside) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            preview(Modifier.fillMaxWidth().height(previewHeight))
                            if (decision != null) Box(Modifier.padding(8.dp)) { decision() }
                        }
                        Column(Modifier.weight(1f)) {
                            header()
                            details(Modifier.fillMaxWidth())
                        }
                    }
                } else {
                    preview(Modifier.fillMaxWidth().height(previewHeight))
                    header()
                    if (decision != null) Box(Modifier.padding(8.dp)) { decision() }
                    details(Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
internal fun DuplicateFileActions(
    item: MediaItem,
    folderProtected: Boolean,
    actionsEnabled: Boolean,
    onExclude: () -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    actionContext: String? = null,
) {
    val exclusionLabel = when {
        folderProtected -> "폴더 보호로 제외됨"
        item.isProtected -> "제외 해제"
        else -> "정리에서 제외"
    }
    val openLabel = "다른 앱에서 열기"
    val buttons: @Composable (Modifier) -> Unit = { button ->
        ActionButton(exclusionLabel, onExclude,
            button.semantics { if (actionContext != null) contentDescription = "$actionContext $exclusionLabel" },
            enabled = actionsEnabled && !folderProtected, labelStyle = MaterialTheme.typography.labelMedium,
            tone = GalliTone.Safe.takeUnless { item.isProtected || folderProtected })
        ActionButton(openLabel, onOpen,
            button.semantics { if (actionContext != null) contentDescription = "$actionContext $openLabel" },
            icon = Icons.Outlined.OpenInNew, labelStyle = MaterialTheme.typography.labelMedium)
    }
    BoxWithConstraints(modifier.fillMaxWidth()) {
        if (maxWidth >= 304.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                buttons(Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                buttons(Modifier.fillMaxWidth())
            }
        }
    }
}
