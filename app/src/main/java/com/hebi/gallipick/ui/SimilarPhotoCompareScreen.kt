package com.hebi.gallipick.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.domain.*
import com.hebi.gallipick.domain.PhotoReviewDecision.*
import java.util.UUID

// Keep unsaved changes through a configuration change only within this app process.
private val reviewProcess = UUID.randomUUID().toString()

private fun draftSaver(group: SimilarPhotoGroup) = listSaver<PhotoReviewDraft, String>(
    save = { draft ->
        buildList {
            add(reviewProcess)
            add(group.id)
            group.photos.forEach { photo ->
                val item = photo.item
                val decision = draft.decisions[item.uri] ?: return@forEach
                add(item.uri)
                add(item.fingerprint)
                add(item.volumeVersion)
                add(decision.name)
            }
        }
    },
    restore = { state ->
        if (state.getOrNull(0) != reviewProcess || state.getOrNull(1) != group.id) null else {
            val byUri = group.photos.associateBy { it.item.uri }
            val saved = state.drop(2).chunked(4)
            val choices = saved.mapNotNull { values ->
                if (values.size != 4) return@mapNotNull null
                val (uri, fingerprint, volume, name) = values
                val item = byUri[uri]?.item ?: return@mapNotNull null
                if (item.fingerprint != fingerprint || item.volumeVersion != volume) return@mapNotNull null
                val choice = PhotoReviewDecision.entries.firstOrNull { it.name == name } ?: return@mapNotNull null
                uri to choice
            }
            if (saved.size == choices.size) PhotoReviewDraft(choices.toMap()) else null
        }
    },
)

private enum class ReviewApplyMode { NEXT, BACK, DEFER_ALL }

@Composable
internal fun SimilarPhotoCompareScreen(
    group: SimilarPhotoGroup,
    groupIndex: Int,
    groupCount: Int,
    selectedUris: Set<String>,
    protectedFolders: Set<String>,
    onBack: () -> Unit,
    onToggleCandidate: (String) -> Unit,
    onOpenMedia: (MediaItem) -> Unit,
    onReview: () -> Unit,
    title: String = "사진 비교",
    groupTitle: String = "유사 사진 묶음",
    explanation: String = "여러 장을 남길 수 있습니다. 미리보기 선택과 정리 후보 선택은 별도 동작입니다.",
    entries: List<PhotoReviewEntry> = emptyList(),
    onApplyReview: ((Map<String, PhotoReviewDecision>, Set<String>, Boolean) -> Unit)? = null,
    nextLabel: String? = null,
    saving: Boolean = false,
) {
    val current = remember(group) { group.currentPhotos() }
    if (current.photos.size < 2) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(if (current.photos.isEmpty()) "지금 비교할 사진이 없어요." else "비교할 사진이 한 장만 남았어요.",
                style = MaterialTheme.typography.titleLarge)
            ActionButton("목록으로 돌아가기", onBack, Modifier.fillMaxWidth(), filled = true)
        }
        return
    }
    key(current.id) {
        val saved = remember(current, entries, protectedFolders) {
            PhotoReviewDraft.from(current, entries, protectedFolders)
        }
        val saver = remember(current) { draftSaver(current) }
        var draft by rememberSaveable(current, saved, stateSaver = saver) { mutableStateOf(saved) }
        var firstUri by rememberSaveable { mutableStateOf(current.photos[0].item.uri) }
        var secondUri by rememberSaveable { mutableStateOf(current.photos[1].item.uri) }
        var activeSlot by rememberSaveable { mutableStateOf("A") }
        var pair by rememberSaveable { mutableStateOf(true) }
        var editing by remember(current) { mutableStateOf<MediaItem?>(null) }
        var replacement by remember(current) { mutableStateOf<PhotoReviewDraft?>(null) }
        var applyMode by remember(current) { mutableStateOf<ReviewApplyMode?>(null) }
        var leaving by remember { mutableStateOf(false) }
        val first = current.photos.firstOrNull { it.item.uri == firstUri }?.item ?: current.photos.first().item
        val second = current.photos.firstOrNull { it.item.uri == secondUri && it.item.uri != first.uri }?.item
            ?: current.photos.first { it.item.uri != first.uri }.item
        val focused = if (activeSlot == "A") first else second
        val list = rememberLazyListState()
        val exit: () -> Unit = {
            if (!saving) {
                if (onApplyReview != null && draft != saved) leaving = true else onBack()
            }
        }
        BackHandler(onBack = exit)
        val shown = if (onApplyReview != null) draft else PhotoReviewDraft(
            draft.decisions.filterValues { it != CANDIDATE } +
                current.photos.filter { it.item.uri in selectedUris }.associate { it.item.uri to CANDIDATE },
        )
        fun change(item: MediaItem, choice: PhotoReviewDecision?) {
            if (saving) return
            val next = shown.choose(current, item.uri, choice, protectedFolders)
            if (onApplyReview == null) {
                if (next.candidates != shown.candidates) onToggleCandidate(item.uri)
                draft = next
                return
            }
            if (draft.decisions[item.uri] == KEEP && KEEP !in next.decisions.values) {
                replacement = next
            } else draft = next
        }
        fun select(item: MediaItem) {
            when {
                item.uri == first.uri -> activeSlot = "A"
                item.uri == second.uri -> activeSlot = "B"
                activeSlot == "A" -> firstUri = item.uri
                else -> secondUri = item.uri
            }
        }
        val canApply = draft.canApply(current, protectedFolders)
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            val font = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val wide = maxWidth >= 820.dp * font
            val short = maxHeight < 480.dp * font
            val previewHeight = if (wide) (maxHeight * .48f).coerceIn(320.dp, 400.dp)
                else (maxHeight * .32f).coerceIn(176.dp, 270.dp)
            val thumbnailWidth = ((maxWidth - 50.dp) / 4).coerceIn(64.dp, 128.dp)
            val controls = PhotoCompareControls(
                group = current, draft = shown, activeSlot = activeSlot, enabled = !saving,
                onFocus = { activeSlot = it },
                onKeep = { item -> change(item, if (draft.decisions[item.uri] == KEEP) null else KEEP) },
                onEdit = { editing = it },
                thumbnails = {
                    LazyRow(Modifier.fillMaxWidth().testTag("similar-compare-choices")
                        .semantics { contentDescription = "유사 사진 가로 비교 목록" },
                        state = list,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        items(current.photos, key = { it.item.uri }) { photo ->
                            val item = photo.item
                            val choice = shown.decisions[item.uri]
                            val active = item.uri == focused.uri
                            val shape = RoundedCornerShape(6.dp)
                            val edge = if (active) Modifier.border(3.dp, Primary, shape) else Modifier
                            Box(Modifier.size(thumbnailWidth).clip(shape).then(edge)
                                .semantics {
                                    contentDescription = "${item.displayName} 미리보기 선택"
                                    stateDescription = choice.choiceLabel
                                    selected = active
                                }
                                .plainClick(!saving) { select(item) }) {
                                MediaThumbnail(item, Modifier.fillMaxSize(), contentDescription = null)
                                if (choice != null) {
                                    GalliIcon(
                                        when (choice) {
                                            KEEP -> Icons.Outlined.Check
                                            DEFER -> Icons.Outlined.Schedule
                                            CANDIDATE -> Icons.Outlined.Inbox
                                        },
                                        null, Modifier.align(Alignment.BottomEnd).padding(4.dp)
                                            .background(AppSurface, RoundedCornerShape(4.dp)).padding(2.dp).size(18.dp),
                                        if (choice == KEEP) Primary else Muted,
                                    )
                                }
                            }
                        }
                    }
                },
            )
            val actions: @Composable () -> Unit = {
                if (onApplyReview != null) {
                    ActionButton(if (saving) "저장 중" else "검토함에 반영",
                        { applyMode = ReviewApplyMode.NEXT },
                        Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("review-apply"),
                        filled = true, enabled = !saving && canApply)
                    TextButton(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        onClick = { applyMode = ReviewApplyMode.DEFER_ALL }, enabled = !saving) {
                        Text("이 묶음 보류")
                    }
                } else if (shown.candidates.isNotEmpty()) {
                    ActionButton("선택한 사진 정리 (${selectedUris.size}장)", onReview,
                        Modifier.fillMaxWidth().heightIn(min = 52.dp), filled = true)
                }
            }
            Column(Modifier.widthIn(max = 1220.dp).fillMaxSize().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconAction("유사 사진 목록으로 돌아가기", Icons.Outlined.ArrowBack, onClick = exit)
                    Text(if (title == "사진 비교" && onApplyReview != null) "비슷한 사진" else title,
                        Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                    Text("$groupIndex / $groupCount", style = MaterialTheme.typography.bodyLarge, color = Muted)
                }
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.fillMaxWidth().testTag("similar-compare-summary")) {
                        Text("남길 사진을 골라요", style = MaterialTheme.typography.titleLarge)
                        Text("여러 장을 남겨도 돼요", style = MaterialTheme.typography.bodyLarge, color = Muted)
                    }
                    if (pair) {
                        ABPhotoComparison(
                            a = first, b = second, selectedUris = shown.candidates,
                            canSelect = { item -> SimilarPhotoReviewPolicy.maySelect(
                                current, shown.candidates, item.uri, protectedFolders) },
                            onToggleCandidate = { item -> change(item, CANDIDATE) },
                            onOpenMedia = onOpenMedia,
                            modifier = Modifier.fillMaxWidth().testTag("similar-compare-preview"),
                            previewMaxHeight = previewHeight,
                            review = controls,
                        )
                    } else {
                        Column(Modifier.fillMaxWidth().testTag("similar-compare-preview")) {
                            MediaThumbnail(focused, Modifier.fillMaxWidth().height(previewHeight), ContentScale.Fit)
                            ReviewPhotoDecision(focused, activeSlot, controls, Modifier.fillMaxWidth())
                            controls.thumbnails()
                        }
                    }
                    TextButton(onClick = { pair = !pair }, modifier = Modifier.fillMaxWidth()
                        .heightIn(min = 48.dp).semantics { contentDescription = "A/B 사진 비교 전환" }) {
                        Text(if (pair) "한 장 보기" else "두 장 비교")
                    }
                    if (!canApply) {
                        Text("보호된 사진을 후보에서 빼고 한 장 이상 남겨 주세요.",
                            style = MaterialTheme.typography.bodyMedium, color = Muted)
                    }
                    if (short) actions()
                    Text("$groupTitle $groupIndex / $groupCount", style = MaterialTheme.typography.titleSmall)
                    Text(explanation, style = MaterialTheme.typography.bodySmall, color = Muted)
                    Text("비교 미리보기는 긴 변 최대 2,048px이에요. 자세한 부분은 원본에서 확인해 주세요.",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                    ComparisonDetails(
                        current, focused, shown, protectedFolders, onOpenMedia,
                        onToggle = if (onApplyReview == null) { { onToggleCandidate(focused.uri) } } else null,
                        onEdit = { if (!saving) editing = focused },
                    )
                    Spacer(Modifier.height(8.dp))
                }
                if (!short) actions()
            }
        }
        editing?.let { item ->
            ReviewChoiceSheet(
                item, shown.decisions[item.uri],
                canSelect = SimilarPhotoReviewPolicy.maySelect(current, shown.candidates, item.uri, protectedFolders),
                ineligible = !SimilarPhotoReviewPolicy.allowed(item, protectedFolders),
                onDismiss = { editing = null },
                onDecision = { choice ->
                    editing = null
                    change(item, choice)
                },
            )
        }
        replacement?.let { next ->
            AlertDialog(
                onDismissRequest = { replacement = null },
                title = { Text("마지막 남김 표시를 바꿀까요?") },
                text = { Text("남김 표시를 바꿔도 원본은 그대로예요. 묶음에서 최소 한 장은 남겨야 해요.") },
                confirmButton = { TextButton(onClick = { draft = next; replacement = null }) { Text("표시 바꾸기") } },
                dismissButton = { TextButton(onClick = { replacement = null }) { Text("취소") } },
            )
        }
        if (leaving) {
            AlertDialog(
                onDismissRequest = { leaving = false },
                title = { Text("이번 선택을 검토함에 남길까요?") },
                text = { Text("저장하지 않으면 이번 묶음에서 바꾼 선택은 사라져요.") },
                confirmButton = {
                    TextButton(enabled = canApply, onClick = { leaving = false; applyMode = ReviewApplyMode.BACK }) {
                        Text("검토함에 반영")
                    }
                },
                dismissButton = {
                    Column {
                        TextButton(onClick = { leaving = false; onBack() }) { Text("저장하지 않고 나가기") }
                        TextButton(onClick = { leaving = false }) { Text("계속 고르기") }
                    }
                },
            )
        }
        applyMode?.let { mode ->
            val proposal = if (mode == ReviewApplyMode.DEFER_ALL) draft.deferAll(current) else draft
            ReviewApplyDialog(
                current, proposal,
                deferAll = mode == ReviewApplyMode.DEFER_ALL,
                label = if (mode == ReviewApplyMode.BACK) "저장하고 나가기" else nextLabel ?: "검토함에 반영",
                onDismiss = { applyMode = null },
                onSave = { requested ->
                    if (!saving && proposal.canApply(current, protectedFolders)) {
                        applyMode = null
                        onApplyReview?.invoke(proposal.decisions, proposal.requestedCandidates(requested),
                            mode != ReviewApplyMode.BACK)
                    }
                },
            )
        }
    }
}

@Composable
private fun ComparisonDetails(
    group: SimilarPhotoGroup,
    focused: MediaItem,
    draft: PhotoReviewDraft,
    protectedFolders: Set<String>,
    onOpenMedia: (MediaItem) -> Unit,
    onToggle: (() -> Unit)?,
    onEdit: () -> Unit,
) {
    val chosen = focused.uri in draft.candidates
    val eligible = SimilarPhotoReviewPolicy.allowed(focused, protectedFolders)
    val maySelect = SimilarPhotoReviewPolicy.maySelect(group, draft.candidates, focused.uri, protectedFolders)
    SimilarSectionCard(Modifier.testTag("similar-compare-info")) {
        Text("선택한 사진 정보", style = MaterialTheme.typography.titleSmall)
        Text(focused.displayName, modifier = Modifier.testTag("similar-compare-focused-file"),
            style = MaterialTheme.typography.bodyMedium)
        Text("${bytesLabel(focused.sizeBytes)} · ${focused.width} × ${focused.height}",
            style = MaterialTheme.typography.bodyMedium)
        Text("${if (focused.dateTakenMs > 0) "촬영일" else "추가일"} ${dateLabel(focused.capturedAt)}",
            style = MaterialTheme.typography.bodySmall, color = Muted)
        Text(focused.relativePath.ifBlank { "폴더 정보 없음" },
            style = MaterialTheme.typography.bodySmall, color = Muted)
        TextButton(onClick = { onOpenMedia(focused) }, modifier = Modifier.fillMaxWidth()) {
            GalliIcon(Icons.Outlined.OpenInNew, null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text("원본 사진 외부 앱으로 열기")
        }
        Column(Modifier.fillMaxWidth().testTag("similar-compare-selection"),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("현재 상태 · ${draft.decisions[focused.uri].choiceLabel}",
                style = MaterialTheme.typography.bodyMedium)
            if (onToggle != null) {
                ActionButton(if (chosen) "선택 취소 · 남길 사진으로 지정" else "정리 후보 선택",
                    onToggle, Modifier.fillMaxWidth().testTag("similar-compare-candidate-action"),
                    enabled = chosen || maySelect)
            } else {
                ActionButton("이 사진의 결정 바꾸기", onEdit, Modifier.fillMaxWidth())
            }
            if (!eligible) {
                Text("보호 또는 즐겨찾기 사진은 정리 후보가 될 수 없습니다.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            } else if (!chosen && !maySelect) {
                Text("묶음에서 최소 한 장은 남겨야 합니다.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }
    var bestReasonsExpanded by rememberSaveable(group.id) { mutableStateOf(false) }
    val bestCut = remember(group) { BestCutRecommender.assess(group) }
    val suggested = group.photos.firstOrNull { it.item.uri == bestCut.recommendedUri }
    SimilarSectionCard(Modifier.testTag("similar-compare-recommendation")) {
        Text(if (suggested != null) "추천 사진" else "판단 보류",
            style = MaterialTheme.typography.titleSmall, color = Primary)
        if (suggested != null) {
            Text(suggested.item.displayName, style = MaterialTheme.typography.bodyMedium,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(bestCut.summary, style = MaterialTheme.typography.bodySmall, color = Muted)
            if (suggested.item.uri in draft.candidates) {
                Text("추천된 사진이 정리 후보에 포함되어 있습니다. 남길 사진을 다시 확인해 주세요.",
                    style = MaterialTheme.typography.bodySmall, color = Primary)
            }
            TextButton(onClick = { bestReasonsExpanded = !bestReasonsExpanded }) {
                Text(if (bestReasonsExpanded) "추천 이유 접기" else "추천 이유 보기")
            }
            if (bestReasonsExpanded) {
                bestCut.reasons.forEach { reason ->
                    Text(reason, style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
        } else {
            Text(bestCut.summary, style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        Text("선명도·노출은 표본 기반 추정이며 사진 의도에 따라 다를 수 있습니다. 추천만으로 정리 후보가 선택되지는 않습니다.",
            style = MaterialTheme.typography.bodySmall, color = Muted)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReviewChoiceSheet(
    item: MediaItem,
    decision: PhotoReviewDecision?,
    canSelect: Boolean,
    ineligible: Boolean,
    onDismiss: () -> Unit,
    onDecision: (PhotoReviewDecision?) -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(item.displayName, style = MaterialTheme.typography.titleMedium)
            Text("현재 상태 · ${decision.choiceLabel}", style = MaterialTheme.typography.bodyMedium, color = Muted)
            ActionButton("남김", { onDecision(KEEP) }, Modifier.fillMaxWidth(), icon = Icons.Outlined.Check)
            ActionButton("보류", { onDecision(DEFER) }, Modifier.fillMaxWidth(), icon = Icons.Outlined.Schedule)
            ActionButton("후보로 표시", { onDecision(CANDIDATE) }, Modifier.fillMaxWidth(),
                icon = Icons.Outlined.Inbox, enabled = canSelect)
            if (!canSelect) {
                Text(if (ineligible) "보호·즐겨찾기는 정리 후보에서 제외됩니다." else "묶음에서 최소 한 장은 남겨야 합니다.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            if (decision != null) {
                TextButton(onClick = { onDecision(null) }, modifier = Modifier.fillMaxWidth()) {
                    Text("미선택으로 되돌리기")
                }
            }
            TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text("취소") }
        }
    }
}

@Composable
private fun ReviewApplyDialog(
    group: SimilarPhotoGroup,
    draft: PhotoReviewDraft,
    deferAll: Boolean,
    label: String,
    onDismiss: () -> Unit,
    onSave: (Set<String>) -> Unit,
) {
    var requested by remember(draft) { mutableStateOf(emptySet<String>()) }
    val candidates = remember(group, draft) { group.photos.filter { it.item.uri in draft.candidates } }
    val kept = draft.decisions.values.count { it == KEEP }
    val deferred = draft.decisions.values.count { it == DEFER }
    val unmarked = group.photos.size - draft.decisions.size
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (deferAll) "이 묶음을 모두 보류할까요?" else "검토함에 반영할 선택") },
        text = {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item("summary") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("남김 ${kept}장 · 보류 ${deferred}장")
                        Text("후보 ${candidates.size}장 · 미선택 ${unmarked}장")
                        Text(if (deferAll) "이 묶음의 기존 표시를 모두 보류로 바꿔요."
                            else "미선택은 후보에 담기지 않아요. 반영해도 원본은 그대로예요.",
                            style = MaterialTheme.typography.bodySmall, color = Muted)
                        if (candidates.isNotEmpty()) {
                            Text("후보 표시는 검토함에 저장돼요. 이번에 담을 사진은 따로 골라 주세요.",
                                style = MaterialTheme.typography.bodySmall, color = Muted)
                            val all = requested.size == candidates.size
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(value = all, role = Role.Checkbox) {
                                    requested = if (it) draft.candidates else emptySet()
                                }, verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = all, onCheckedChange = null)
                                Spacer(Modifier.width(8.dp))
                                Text("이번 후보에 담기")
                            }
                        }
                    }
                }
                items(candidates, key = { "candidate:" + it.item.uri }) { photo ->
                    val item = photo.item
                    val selected = item.uri in requested
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .toggleable(value = selected, role = Role.Checkbox) {
                                requested = if (it) requested + item.uri else requested - item.uri
                            },
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = selected, onCheckedChange = null)
                        MediaThumbnail(item, Modifier.size(48.dp), contentDescription = null)
                        Text(item.displayName, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            ActionButton(if (requested.isEmpty()) label else "$label · ${requested.size}장 담기",
                { onSave(requested) }, Modifier.heightIn(min = 52.dp).testTag("review-save"), filled = true)
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
    )
}
