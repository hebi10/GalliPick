package com.hebi.gallipick.ui

import androidx.compose.foundation.background
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.domain.*

/** Hoisted above the compare route so returning keeps the same filter and list position. */
@Stable
internal class ReviewInboxNavigation(
    filterState: MutableState<ReviewFilter>,
    selection: MutableState<String?>,
    internal val list: LazyListState,
    internal val detail: LazyListState,
) {
    var filter by filterState
    var selectedId by selection
    internal var returnFocusId by mutableStateOf<String?>(null)

    fun reset(filter: ReviewFilter = ReviewFilter.ALL) {
        this.filter = filter
        selectedId = null
        returnFocusId = null
        list.requestScrollToItem(0)
        detail.requestScrollToItem(0)
    }

    internal fun open(id: String?) {
        if (id == null) returnFocusId = selectedId
        selectedId = id
        detail.requestScrollToItem(0)
    }
}

@Composable
internal fun rememberReviewInboxNavigation(): ReviewInboxNavigation {
    val filter = rememberSaveable { mutableStateOf(ReviewFilter.ALL) }
    val selected = rememberSaveable { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    val detail = rememberLazyListState()
    return remember { ReviewInboxNavigation(filter, selected, list, detail) }
}

@Composable
internal fun PhotoReviewInboxScreen(
    groups: List<SimilarPhotoGroup>,
    entries: List<PhotoReviewEntry>,
    protectedFolders: Set<String>,
    onBack: () -> Unit,
    onAnalyze: () -> Unit,
    onMark: (String, String, PhotoReviewDecision) -> Unit,
    onCompare: (String, Boolean) -> Unit,
    onConfirmCandidates: (Set<String>) -> Unit,
    onClear: () -> Unit,
    navigation: ReviewInboxNavigation = rememberReviewInboxNavigation(),
    onResume: ((String, List<String>) -> Unit)? = null,
    basketCount: Int = 0,
) {
    val progress = remember(groups, entries, protectedFolders) {
        reviewInboxProgress(groups, entries, protectedFolders)
    }
    val valid = remember(progress, entries, protectedFolders) {
        PhotoReviewInboxPolicy.valid(progress.map { it.group }, entries, protectedFolders)
    }
    val filter = navigation.filter
    val visible = remember(progress, filter) { progress.filter(filter::matches) }
    val ids = remember(visible) { visible.map { it.group.id } }
    val selected = visible.firstOrNull { it.group.id == navigation.selectedId }
    val candidateUris = remember(ids, valid, entries) {
        visibleReviewCandidates(ids, valid, entries)
    }
    val candidates = candidateUris.size
    var confirmClear by remember { mutableStateOf(false) }
    LaunchedEffect(ids, navigation.selectedId) {
        if (selected == null && navigation.selectedId != null) navigation.selectedId = null
        navigation.returnFocusId?.let { if (it !in ids) navigation.returnFocusId = null }
    }
    fun resume(id: String) {
        val queue = reviewQueueFrom(ids, id)
        if (queue.isEmpty()) return
        navigation.returnFocusId = id
        if (onResume != null) onResume(id, queue)
        else if (visible.first { it.group.id == id }.group.photos.size == 1) navigation.open(id)
        else onCompare(id, id.startsWith("burst:"))
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val compactHeader = maxWidth < 360.dp * fontScale
        val wide = maxWidth >= 820.dp * fontScale
        val short = maxHeight < 480.dp * fontScale
        val showList = wide || selected == null
        val close: () -> Unit = {
            if (!wide && selected != null) navigation.open(null) else onBack()
        }
        BackHandler(enabled = !wide && selected != null, onBack = close)
        Column(
            Modifier.widthIn(max = 1220.dp).fillMaxSize().align(Alignment.TopCenter)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(
                    if (showList) "정리로 돌아가기" else "검토함 목록으로 돌아가기",
                    Icons.Outlined.ArrowBack, onClick = close,
                )
                Text("사진 검토함", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleMedium)
                if (compactHeader) {
                    IconButton(onClick = { confirmClear = true }, enabled = entries.isNotEmpty()) {
                        GalliIcon(Icons.Outlined.RestartAlt, "기록 초기화")
                    }
                } else {
                    TextButton(onClick = { confirmClear = true }, enabled = entries.isNotEmpty()) {
                        Text("기록 초기화")
                    }
                }
            }

            val start: @Composable () -> Unit = {
                if (ids.isNotEmpty()) {
                    ActionButton("첫 묶음 이어보기", { resume(ids.first()) },
                        Modifier.fillMaxWidth().heightIn(min = 52.dp), filled = selected == null)
                }
            }
            val confirm: @Composable () -> Unit = {
                if (candidates > 0) {
                    val scope = if (selected != null && !wide && ids.size > 1) "${filter.title} 목록의 " else ""
                    ActionButton("${scope}정리 후보 ${candidates}장 확인", { onConfirmCandidates(candidateUris) },
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics {
                            stateDescription = "${filter.title} 목록의 후보"
                        })
                }
            }
            val listContent: @Composable (Modifier) -> Unit = { modifier ->
                ReviewGroupList(
                    visible, navigation, progress.isEmpty(), onAnalyze,
                    onSelect = { id -> navigation.open(id) },
                    footer = {
                        if (visible.isNotEmpty()) {
                            Text("저장한 결정은 다시 바꿀 수 있어요.",
                                style = MaterialTheme.typography.bodyMedium, color = Muted)
                            if (candidates > 0 || basketCount > 0) {
                                Text("${filter.title} 목록의 후보 ${candidates}장 · 이번에 담은 파일 ${basketCount}개",
                                    style = MaterialTheme.typography.bodyMedium, color = Muted)
                                Text("저장한 후보는 이번 목록에 자동으로 담기지 않아요.",
                                    style = MaterialTheme.typography.bodyMedium, color = Muted)
                            }
                        }
                        confirm()
                        if (filter != ReviewFilter.PENDING && progress.any { !it.completed }) {
                            TextAction("미완료만 보기", { navigation.reset(ReviewFilter.PENDING) },
                                Modifier.fillMaxWidth())
                        }
                        if (short && (!wide || selected == null)) start()
                    },
                    modifier = modifier,
                )
            }
            val detailContent: @Composable (Modifier) -> Unit = { modifier ->
                if (selected != null) {
                    val id = selected.group.id
                    val next = reviewQueueFrom(ids, id).getOrNull(1)
                    ReviewGroupDetail(
                        selected, valid, protectedFolders, onMark,
                        onCompare = { resume(id) }, nextAvailable = next != null,
                        onNext = { navigation.open(next) },
                        navigation = navigation, footer = if (short && !wide) confirm else null,
                        modifier = modifier,
                    )
                } else if (visible.isNotEmpty()) {
                    ReviewInboxPreview(visible.first(), modifier)
                }
            }
            if (wide) {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    listContent(Modifier.weight(1f))
                    detailContent(Modifier.weight(1.1f))
                }
            } else if (showList) listContent(Modifier.weight(1f))
            else detailContent(Modifier.weight(1f))
            if (!short) {
                if (selected == null) start() else if (!wide) confirm()
            }
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("검토 기록 초기화") },
            text = {
                Text("이 기기에 저장한 모든 사진의 남김·정리 후보·보류 기록을 지웁니다. " +
                    "원본 사진과 실제 휴지통 기록은 변경하지 않습니다.")
            },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; navigation.reset(); onClear() }) {
                    Text("기록 초기화")
                }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("취소") } },
        )
    }
}

/** Preview only. A selection or an explicit resume is required before editing. */
@Composable
private fun ReviewInboxPreview(summary: PhotoReviewGroupProgress, modifier: Modifier) {
    val photos = summary.group.photos
    val first = photos.first().item
    Column(modifier.fillMaxHeight().testTag("review-inbox-preview").padding(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("첫 묶음 미리보기 · ${photos.size}장", style = MaterialTheme.typography.titleMedium)
        MediaThumbnail(first, Modifier.fillMaxWidth().weight(1f).clip(MaterialTheme.shapes.medium),
            contentScale = ContentScale.Fit, contentDescription = "첫 사진 · ${first.displayName}")
        Text("목록에서 묶음을 선택하면 저장한 결정을 확인하고 바꿀 수 있어요.",
            style = MaterialTheme.typography.bodyMedium, color = Muted)
    }
}

@Composable
private fun ReviewGroupList(
    groups: List<PhotoReviewGroupProgress>,
    navigation: ReviewInboxNavigation,
    emptyCatalog: Boolean,
    onAnalyze: () -> Unit,
    onSelect: (String) -> Unit,
    footer: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val filter = navigation.filter
    val deferredDone = filter == ReviewFilter.DEFERRED && groups.isEmpty()
    LazyColumn(
        modifier.fillMaxWidth().testTag("review-inbox-groups"), state = navigation.list,
        contentPadding = PaddingValues(bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item("review-heading") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val count = groups.size
                Text(when (filter) {
                    ReviewFilter.ALL -> "전체 묶음 ${count}개"
                    ReviewFilter.DEFERRED -> if (deferredDone) "보류한 사진을 모두 봤어요" else "보류한 묶음 ${count}개"
                    ReviewFilter.COMPLETE -> "검토를 마친 묶음 ${count}개"
                    ReviewFilter.PENDING -> "미완료 묶음 ${count}개"
                }, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                val shape = RoundedCornerShape(GalliUiMetrics.buttonCorner)
                Row(Modifier.fillMaxWidth().clip(shape).border(1.dp, Line, shape).selectableGroup()) {
                    listOf(ReviewFilter.ALL, ReviewFilter.DEFERRED, ReviewFilter.COMPLETE).forEach { choice ->
                        val active = filter == choice
                        Box(Modifier.weight(1f).heightIn(min = 48.dp)
                            .background(if (active) GalliTone.Safe.colors.container else AppSurface, shape)
                            .selectable(selected = active, role = Role.Tab, onClick = { navigation.reset(choice) })
                            .padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Text(choice.title, style = MaterialTheme.typography.bodyMedium,
                                color = if (active) GalliTone.Safe.colors.onContainer else Muted)
                        }
                    }
                }
            }
        }
        if (groups.isEmpty()) item("none") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (filter != ReviewFilter.ALL) {
                    if (!deferredDone) Text("해당 상태의 묶음이 없어요.", color = Muted)
                    ActionButton("전체 보기", { navigation.reset() }, Modifier.fillMaxWidth(), filled = true)
                } else if (emptyCatalog) {
                    Text("검토할 사진 묶음이 없어요.", style = MaterialTheme.typography.titleMedium)
                    Text("사진을 분석하면 비슷한 사진과 연속 촬영 결과를 검토할 수 있어요.", color = Muted)
                    ActionButton("사진 분석 열기", onAnalyze, Modifier.fillMaxWidth(), filled = true)
                }
            }
        }
        items(groups, key = { "group:" + it.group.id }) { summary ->
            val group = summary.group
            val single = group.photos.size == 1
            val label = when {
                single -> "한 장 검토"
                group.id.startsWith("burst:") -> "연속 촬영"
                else -> "유사 사진"
            }
            val state = when {
                summary.completed -> "검토 완료"
                summary.deferredCount > 0 -> "보류 ${summary.deferredCount}장"
                summary.started -> "이어서 검토"
                else -> "검토 전"
            }
            val focus = remember { FocusRequester() }
            if (navigation.returnFocusId == group.id && navigation.selectedId == null) {
                LaunchedEffect(group.id) {
                    focus.requestFocus()
                    navigation.returnFocusId = null
                }
            }
            Column(
                Modifier.fillMaxWidth().focusRequester(focus)
                    .background(if (navigation.selectedId == group.id) Panel else AppSurface,
                        RoundedCornerShape(GalliUiMetrics.cardCorner))
                    .semantics {
                        role = Role.Button
                        contentDescription = if (single) label else "$label ${group.photos.size}장 검토"
                        stateDescription = state
                    }
                    .plainClick(action = { onSelect(group.id) })
                    .padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val item = group.photos.first().item
                val date = if (item.dateTakenMs > 0) dateLabel(item.dateTakenMs).substringBefore(' ') else label
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("$date · ${group.photos.size}장", Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium)
                    GalliIcon(Icons.Outlined.ChevronRight, null, Modifier.size(24.dp))
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    group.photos.take(3).forEach { photo ->
                        MediaThumbnail(photo.item, Modifier.weight(1f).heightIn(max = 152.dp)
                            .aspectRatio(.9f).clip(RoundedCornerShape(4.dp)), contentDescription = null)
                    }
                    repeat((3 - group.photos.size).coerceAtLeast(0)) { Spacer(Modifier.weight(1f)) }
                }
                Text("$state · 결정 ${summary.decidedCount} / ${group.photos.size}장 · ${bytesLabel(group.totalBytes)}",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
        item("review-foot") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { footer() }
        }
    }
}

@Composable
private fun ReviewGroupDetail(
    summary: PhotoReviewGroupProgress,
    entries: List<PhotoReviewEntry>,
    protectedFolders: Set<String>,
    onMark: (String, String, PhotoReviewDecision) -> Unit,
    onCompare: () -> Unit,
    nextAvailable: Boolean,
    onNext: () -> Unit,
    navigation: ReviewInboxNavigation,
    footer: (@Composable () -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val group = summary.group
    val byUri = entries.filter { it.groupId == group.id }.associateBy { it.uri }
    LazyColumn(
        modifier.fillMaxWidth().testTag("review-inbox-detail"), state = navigation.detail,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 12.dp),
    ) {
        item("intro") {
            val focus = remember { FocusRequester() }
            if (navigation.returnFocusId == group.id) {
                LaunchedEffect(group.id) {
                    focus.requestFocus()
                    navigation.returnFocusId = null
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("현재 묶음 · 사진 ${group.photos.size}장",
                    style = MaterialTheme.typography.titleMedium)
                Text("이곳에서 바꾼 결정은 검토함에 저장돼요. 이번 후보에는 따로 담아 주세요.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
                ActionButton(if (group.photos.size == 1) "한 장 검토" else "사진 A/B 비교",
                    onCompare, Modifier.fillMaxWidth().focusRequester(focus).heightIn(min = 52.dp), filled = true)
            }
        }
        items(group.photos, key = { it.item.uri }) { photo ->
            ReviewPhotoRow(group, photo, byUri[photo.item.uri]?.decision,
                entries, protectedFolders, onMark)
        }
        item("next") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ActionButton(if (nextAvailable) "다음 묶음" else "목록으로 돌아가기",
                    onNext, Modifier.fillMaxWidth())
                footer?.invoke()
                Text("최종 이동은 Android 확인창에서 승인해야 해요.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }
}

@Composable
private fun ReviewPhotoRow(
    group: SimilarPhotoGroup,
    photo: SimilarPhoto,
    choice: PhotoReviewDecision?,
    entries: List<PhotoReviewEntry>,
    protectedFolders: Set<String>,
    onMark: (String, String, PhotoReviewDecision) -> Unit,
) {
    val item = photo.item
    val canCandidate = PhotoReviewInboxPolicy.maySet(
        group, entries, item.uri, PhotoReviewDecision.CANDIDATE, protectedFolders)
    Column(
        Modifier.fillMaxWidth()
            .background(AppSurface, RoundedCornerShape(GalliUiMetrics.cardCorner))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            MediaThumbnail(item, Modifier.size(70.dp))
            Column(Modifier.weight(1f)) {
                Text(item.displayName, style = MaterialTheme.typography.titleSmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("${bytesLabel(item.sizeBytes)} · ${item.width} × ${item.height}",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
                Text(when (choice) {
                    PhotoReviewDecision.KEEP -> "현재 상태 · 남김"
                    PhotoReviewDecision.CANDIDATE -> "현재 상태 · 정리 후보"
                    PhotoReviewDecision.DEFER -> "현재 상태 · 검토 보류"
                    null -> "현재 상태 · 미선택"
                }, style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val buttons: @Composable (Modifier) -> Unit = { actionModifier ->
                ReviewDecisionButton(item.displayName, "남김", choice == PhotoReviewDecision.KEEP, true,
                    actionModifier) { onMark(group.id, item.uri, PhotoReviewDecision.KEEP) }
                ReviewDecisionButton(item.displayName, "정리 후보", choice == PhotoReviewDecision.CANDIDATE,
                    canCandidate, actionModifier) {
                    onMark(group.id, item.uri, PhotoReviewDecision.CANDIDATE)
                }
                ReviewDecisionButton(item.displayName, "검토 보류", choice == PhotoReviewDecision.DEFER, true,
                    actionModifier) { onMark(group.id, item.uri, PhotoReviewDecision.DEFER) }
            }
            if (maxWidth < 276.dp * LocalDensity.current.fontScale) {
                Column(Modifier.fillMaxWidth()) { buttons(Modifier.fillMaxWidth()) }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    buttons(Modifier.weight(1f))
                }
            }
        }
        if (!canCandidate && choice != PhotoReviewDecision.CANDIDATE) {
            Text(
                if (!SimilarPhotoReviewPolicy.allowed(item, protectedFolders))
                    "보호·즐겨찾기는 정리 후보에서 제외됩니다."
                else "묶음에서 최소 한 장은 남겨야 합니다.",
                style = MaterialTheme.typography.bodySmall, color = Muted,
            )
        }
    }
}

@Composable
private fun ReviewDecisionButton(
    name: String, title: String, selected: Boolean, enabled: Boolean,
    modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    TextButton(
        onClick = onClick, enabled = enabled,
        modifier = modifier.heightIn(min = 48.dp)
            .semantics {
                contentDescription = "${title} 상태 선택"
                stateDescription = if (selected) "$name, 선택됨" else "$name, 선택 안 됨"
            },
        colors = ButtonDefaults.textButtonColors(
            contentColor = if (selected) Primary else Muted,
        ),
    ) {
        Text(title, style = MaterialTheme.typography.labelMedium)
    }
}
