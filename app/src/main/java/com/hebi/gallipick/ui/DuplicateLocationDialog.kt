package com.hebi.gallipick.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.domain.DuplicateGroup
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.SelectionPolicy
import com.hebi.gallipick.domain.storageVolumeLabel

/** Only an already verified group enters this view. Its single preview never implies selection. */
@Composable
internal fun DuplicateLocationDialog(
    group: DuplicateGroup,
    roles: DuplicateRoles,
    selectedUris: Set<String>,
    actionsEnabled: Boolean,
    onDismiss: () -> Unit,
    onOpen: (MediaItem) -> Unit,
    onProtect: (MediaItem, Boolean) -> Unit,
    onApply: (DuplicateGroup, String?, Set<String>) -> Boolean,
) {
    // Location choices, including edits made from the detail view, stay local until confirmed.
    var preferred by rememberSaveable(group, roles, selectedUris) { mutableStateOf(roles.preferredUri) }
    var checked by rememberSaveable(group, roles, selectedUris) {
        mutableStateOf(roles.candidateUris.intersect(selectedUris).toList())
    }
    var detailUri by rememberSaveable(group.hash) { mutableStateOf<String?>(null) }
    var rejected by remember { mutableStateOf(false) }
    val staged = remember(group, roles, preferred) {
        if (preferred == roles.preferredUri) roles else duplicateRoles(group, preferred, roles.protectedFolders)
    }
    val copies = remember(staged) { (staged.kept + staged.candidates).distinctBy { it.uri } }
    val outside = remember(group, selectedUris) { selectedUris - group.items.map { it.uri }.toSet() }
    val selected = staged.candidates.filter { it.uri in checked }
    val draft = outside + selected.map { it.uri }
    val photos = copies.all { it.kind == MediaKind.PHOTO }
    val unit = if (photos) "장" else "개"
    val kind = if (photos) "사진" else "파일"
    val keeper = staged.keeper
    val missingKeeper = preferred != null && copies.none { it.uri == preferred }
    val atLimit = draft.size >= SelectionPolicy.MAX_SELECTION_SIZE
    val listState = rememberLazyListState()
    var choosing by rememberSaveable(group.hash, missingKeeper) { mutableStateOf(missingKeeper) }
    fun chooseKeeper(uri: String) {
        preferred = uri
        checked = emptyList()
        rejected = false
        choosing = false
    }
    fun toggle(uri: String) {
        if (uri !in staged.candidateUris) return
        checked = when {
            uri in checked -> checked - uri
            outside.size + checked.size < SelectionPolicy.MAX_SELECTION_SIZE -> checked + uri
            else -> checked
        }
        rejected = false
    }
    fun confirm(uris: Set<String>) {
        if (!actionsEnabled) return
        if (onApply(group, preferred, uris)) onDismiss() else rejected = true
    }

    if (detailUri != null) {
        DuplicateCompareDialog(
            group, preferred, draft, roles.protectedFolders,
            onDismiss = { detailUri = null }, onOpen = onOpen,
            onChooseKeeper = { _, uri -> chooseKeeper(uri) }, onToggleSelection = ::toggle,
            onProtect = onProtect, initialItemUri = detailUri, actionsEnabled = actionsEnabled,
        )
        return
    }
    LaunchedEffect(choosing, keeper.uri) {
        if (choosing) listState.scrollToItem(1) else listState.scrollToItem(0)
    }

    MediaViewerDialog(onDismiss) { modifier ->
        BoxWithConstraints(modifier, contentAlignment = Alignment.TopCenter) {
            val compact = maxHeight < 460.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
            val previewHeight = ((maxWidth - 32.dp) / 1.9f).coerceIn(80.dp, if (compact) 160.dp else 264.dp)
            Column(Modifier.widthIn(max = 760.dp).fillMaxSize().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconAction("같은 파일 목록으로 돌아가기", Icons.AutoMirrored.Outlined.ArrowBack, onClick = onDismiss)
                    Text("같은 파일", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth().semantics { contentDescription = "같은 파일의 저장 위치" },
                    state = listState, contentPadding = PaddingValues(vertical = 8.dp)) {
                    item("preview") {
                        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("어디에 남길까요?", style = MaterialTheme.typography.headlineMedium)
                            Text("내용이 같은 $kind ${copies.size}$unit · 각 ${bytesLabel(keeper.sizeBytes)}",
                                style = MaterialTheme.typography.bodyLarge, color = Muted)
                            MediaThumbnail(keeper, Modifier.fillMaxWidth().height(previewHeight)
                                .clip(RoundedCornerShape(GalliUiMetrics.cardCorner))
                                .semantics { contentDescription = "${keeper.displayName} 상세 비교" }
                                .plainClick { detailUri = keeper.uri }, contentDescription = null)
                        }
                    }
                    item("directions") {
                        if (choosing || missingKeeper) {
                            Text(if (missingKeeper) "남길 파일이 바뀌었어요. 현재 목록에서 남길 위치를 다시 정해 주세요."
                                else "남길 위치를 바꾸면 이 묶음의 후보 선택을 해제해요. 이전 위치도 자동으로 담지 않아요.",
                                Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
                        } else if (atLimit) {
                            Text("선택 한도 ${SelectionPolicy.MAX_SELECTION_SIZE}개에 도달했어요. 먼저 후보를 빼 주세요.",
                                Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    items(copies, key = { it.uri }) { file ->
                        DuplicateLocationRow(
                            file = file, roles = staged, choosing = choosing || missingKeeper,
                            selected = file.uri in draft && file.uri in staged.candidateUris,
                            enabled = actionsEnabled, atLimit = atLimit, missingKeeper = missingKeeper,
                            onDetails = { detailUri = file.uri },
                            onChoose = { chooseKeeper(file.uri) },
                            onToggle = { toggle(file.uri) },
                        )
                    }
                    item("finish") {
                        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!missingKeeper) TextAction(if (choosing) "위치 변경 취소" else "남길 위치 변경",
                                { choosing = !choosing }, Modifier.fillMaxWidth())
                            if (rejected) Text("파일이나 선택 한도가 바뀌었어요. 목록에서 다시 확인해 주세요.",
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                style = MaterialTheme.typography.bodyMedium)
                            if (!choosing && !missingKeeper && selected.isNotEmpty()) {
                                ActionButton("후보 ${selected.size}$unit 담기", { confirm(selected.mapTo(hashSetOf()) { it.uri }) },
                                    Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics {
                                        liveRegion = LiveRegionMode.Polite
                                        stateDescription = "후보 ${selected.size}$unit, ${bytesLabel(duplicateBytes(selected))}"
                                    }, filled = true, enabled = actionsEnabled)
                            }
                            if (!missingKeeper && !choosing) {
                                TextAction("모두 남기기", { confirm(emptySet()) }, Modifier.fillMaxWidth())
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DuplicateLocationRow(
    file: MediaItem,
    roles: DuplicateRoles,
    choosing: Boolean,
    selected: Boolean,
    enabled: Boolean,
    atLimit: Boolean,
    missingKeeper: Boolean,
    onDetails: () -> Unit,
    onChoose: () -> Unit,
    onToggle: () -> Unit,
) {
    val path = file.relativePath.trim('/').ifBlank { "기본 폴더" }
    val location = "$path · ${file.displayName}"
    val keeper = file.uri == roles.keeper.uri && !missingKeeper
    val canSelect = file.uri in roles.candidateUris
    val safe = GalliTone.Safe.colors
    val status = when {
        keeper -> "남김"
        !canSelect && !missingKeeper -> if (file.isFavorite) "즐겨찾기" else "보호"
        selected -> "후보"
        else -> "미선택"
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).heightIn(min = 48.dp)
            .semantics { contentDescription = "$location 상세 비교"; stateDescription = status }
            .plainClick(action = onDetails).padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                GalliIcon(Icons.Outlined.Folder, null, Modifier.size(20.dp))
                Text(path, style = MaterialTheme.typography.titleMedium)
            }
            Text("${storageVolumeLabel(file.volume)} · ${file.displayName}", style = MaterialTheme.typography.bodySmall, color = Muted)
            if (!canSelect && !missingKeeper) {
                Text(roles.reason(file), style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
        when {
            choosing && !keeper -> ActionButton("여기 남김", onChoose,
                Modifier.semantics { contentDescription = "$location 이 위치에 남기기" }, enabled = enabled)
            !canSelect -> Column(
                Modifier.background(safe.container, RoundedCornerShape(GalliUiMetrics.buttonCorner)).padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                GalliIcon(if (keeper) Icons.Outlined.VerifiedUser else Icons.Outlined.Lock, null, Modifier.size(20.dp),
                    tint = safe.onContainer)
                Text(status, style = MaterialTheme.typography.labelLarge, color = safe.onContainer)
            }
            else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                SelectBox(selected, enabled = enabled && (selected || !atLimit), description = "$location 후보로 선택",
                    onClick = onToggle)
                Text(status, style = MaterialTheme.typography.labelMedium, color = if (selected) Ink else Muted)
            }
        }
    }
    HorizontalDivider(color = Line)
}
