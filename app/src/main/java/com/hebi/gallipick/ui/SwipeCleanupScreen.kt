package com.hebi.gallipick.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.East
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.North
import androidx.compose.material.icons.outlined.West
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.PhotoReviewDecision
import com.hebi.gallipick.domain.ReviewUpdate
import com.hebi.gallipick.domain.SelectionPolicy
import com.hebi.gallipick.domain.asSingleReview
import java.util.UUID
import kotlin.math.abs

internal enum class SwipeChoice(val label: String) { CART("후보"), DEFER("보류"), KEEP("남김") }

internal fun swipeChoice(dx: Float, dy: Float, threshold: Float): SwipeChoice? = when {
    abs(dx) >= threshold && abs(dx) > abs(dy) * 1.25f -> if (dx < 0) SwipeChoice.CART else SwipeChoice.KEEP
    dy <= -threshold && -dy > abs(dx) * 1.25f -> SwipeChoice.DEFER
    else -> null
}

internal fun previousSwipeFile(files: List<MediaItem>, next: Int, version: String?): MediaItem? =
    files.getOrNull(next - 1)?.takeIf { !it.isTrashed && it.canTrash() && videoReviewKey(it) == version }

// Keep potentially large queues out of saved instance state. Store URI and version
// only in memory for this visit, even when the activity is recreated.
internal class SwipeDeferredState : ViewModel() {
    private var active: SwipeReviewSession? = null
    fun session(id: String): SwipeReviewSession =
        active?.takeIf { it.id == id } ?: SwipeReviewSession(id).also { active = it }
}

internal class SwipeReviewSession(val id: String) {
    var next by mutableIntStateOf(0)
    var previousVersion by mutableStateOf<String?>(null)
    var lastChoice by mutableStateOf<SwipeChoice?>(null)
    var round by mutableStateOf<Map<String, String>?>(null)
        private set
    private val later = mutableStateMapOf<String, String>()
    private val decisions = mutableStateMapOf<String, SwipeChoice>()
    private var last: Pair<String, SwipeChoice?>? = null

    fun hasDecision(file: MediaItem) = videoReviewKey(file) in decisions

    fun record(file: MediaItem, choice: SwipeChoice) {
        val version = videoReviewKey(file)
        last = version to decisions[version]
        decisions[version] = choice
        if (choice == SwipeChoice.DEFER) later[file.uri] = version else later.remove(file.uri)
    }

    fun undo(file: MediaItem) {
        val version = videoReviewKey(file)
        val previous = last?.takeIf { it.first == version } ?: return
        val old = previous.second
        if (old == null) decisions.remove(version) else decisions[version] = old
        if (old == SwipeChoice.DEFER) later[file.uri] = version else later.remove(file.uri)
        last = null
    }

    fun changes(files: List<MediaItem>): List<ReviewUpdate> = files.mapNotNull { file ->
        val choice = when (decisions[videoReviewKey(file)]) {
            SwipeChoice.KEEP -> PhotoReviewDecision.KEEP
            SwipeChoice.CART -> PhotoReviewDecision.CANDIDATE
            SwipeChoice.DEFER -> PhotoReviewDecision.DEFER
            null -> return@mapNotNull null
        }
        ReviewUpdate(file.asSingleReview(), mapOf(file.uri to choice),
            if (choice == PhotoReviewDecision.CANDIDATE) setOf(file.uri) else emptySet())
    }
    val count: Int get() = later.size

    fun defer(file: MediaItem) { later[file.uri] = videoReviewKey(file) }
    fun undoDefer(file: MediaItem) { later.remove(file.uri) }

    fun repeatDeferred() {
        // Reopening starts a new cursor, not a new set of decisions.
        round = later.toMap()
        last = null
    }
}

@Composable
internal fun SwipeCleanupScreen(
    files: List<MediaItem>,
    onBack: () -> Unit,
    onAdd: (MediaItem) -> Unit,
    onUndoAdd: (MediaItem) -> Unit,
    onCart: () -> Unit,
    onOpenMedia: (MediaItem) -> Unit,
    cartRemaining: Int = SelectionPolicy.MAX_SELECTION_SIZE,
    onApply: ((List<ReviewUpdate>, Boolean) -> Unit)? = null,
    saving: Boolean = false,
    previousDecision: PhotoReviewDecision? = null,
    visitId: String? = null,
    protectedFolders: Set<String> = emptySet(),
) {
    val holder = viewModel<SwipeDeferredState>()
    val visit = visitId ?: rememberSaveable { UUID.randomUUID().toString() }
    val deferred = remember(holder, visit) { holder.session(visit) }
    // Decisions and cursor share the same lifetime. Process death must reset both.
    var next by deferred::next
    var previousVersion by deferred::previousVersion
    var lastChoice by deferred::lastChoice
    var preview by remember { mutableStateOf<String?>(null) }
    val versions = deferred.round
    var confirmExit by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val changes = deferred.changes(files)
    val pending = changes.sumOf { it.include.size }
    // The visible file version may change between rounds. Use the exact save payload for counts.
    val held = changes.count { it.choices.values.single() == PhotoReviewDecision.DEFER }
    val kept = changes.count { it.choices.values.single() == PhotoReviewDecision.KEEP }
    val totals = "남김 ${kept}장 · 후보 ${pending}장 · 보류 ${held}장"
    val leave: () -> Unit = {
        if (!saving) {
            if (onApply != null && deferred.changes(files).isNotEmpty()) confirmExit = true else onBack()
        }
    }
    BackHandler(onBack = leave)
    val deck = remember(files, versions) {
        if (versions == null) files else files.filter { it.uri in versions && versions[it.uri] == videoReviewKey(it) }
    }
    val previous = (if (onApply == null) previousSwipeFile(deck, next, previousVersion)
        else deck.getOrNull(next - 1)?.takeIf { !it.isTrashed && videoReviewKey(it) == previousVersion })?.takeIf {
        onApply == null || deck.take(next).all(deferred::hasDecision)
    }
    val position = if (previous == null) 0 else next
    val current = deck.getOrNull(position)
    val isProtected = current != null && !com.hebi.gallipick.domain.SimilarPhotoReviewPolicy.allowed(current, protectedFolders)
    val canAdd = !isProtected && cartRemaining > (if (onApply != null) pending else 0)
    val canUndo = previous != null && lastChoice != null

    fun decide(choice: SwipeChoice) {
        if (saving || current == null || current.isTrashed || (choice == SwipeChoice.CART && !canAdd)) return
        // Two taps before the next composition must not enqueue the same card twice.
        val key = videoReviewKey(current)
        if (previousVersion == key && next == position + 1) return
        deferred.record(current, choice)
        previousVersion = key
        lastChoice = choice
        next = position + 1
        if (choice == SwipeChoice.CART && onApply == null) onAdd(current)
    }

    fun undo() {
        if (saving || previous == null || lastChoice == null) return
        deferred.undo(previous)
        val undoCart = lastChoice == SwipeChoice.CART
        lastChoice = null
        next = position - 1
        previousVersion = deck.getOrNull(next - 1)?.let(::videoReviewKey)
        if (undoCart && onApply == null) onUndoAdd(previous)
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconAction("정리로 돌아가기", Icons.AutoMirrored.Outlined.ArrowBack, onClick = leave)
            Text("한 장씩 넘기기", Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleMedium)
            if (onApply == null) TextAction("담은 파일", onCart)
            else if (deck.isNotEmpty()) Text("${minOf(position + 1, deck.size)} / ${deck.size}",
                style = MaterialTheme.typography.titleSmall)
        }
        LinearProgressIndicator(
            progress = { position.toFloat() / deck.size.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth(), color = Primary, trackColor = Line,
        )
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val horizontal = maxWidth >= 500.dp && maxWidth > maxHeight
            val compact = maxHeight < 340.dp
            val captionHeight = maxHeight * .30f
            val footer: @Composable () -> Unit = {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = { undo() }, enabled = canUndo && !saving,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        contentPadding = PaddingValues(horizontal = 2.dp),
                    ) {
                        if (LocalDensity.current.fontScale <= 1.3f) {
                            GalliIcon(Icons.AutoMirrored.Outlined.Undo, null, Modifier.size(20.dp),
                                if (canUndo && !saving) Ink else Muted)
                            Spacer(Modifier.width(4.dp))
                        }
                        Text("되돌리기", color = if (canUndo && !saving) Ink else Muted)
                    }
                    if (onApply != null && changes.isNotEmpty()) {
                        ActionButton(if (saving) "저장 중" else "검토함에 반영", { confirmExit = false },
                            Modifier.weight(1.6f).heightIn(min = 52.dp), filled = current == null, enabled = !saving)
                    }
                }
            }
            if (current == null) {
                Column(Modifier.fillMaxSize()) {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                        Text(if (deck.isEmpty()) "검토할 파일이 없습니다" else "검토를 마쳤습니다",
                            style = MaterialTheme.typography.titleLarge)
                        if (changes.isNotEmpty()) {
                            Text(if (onApply == null) "${position}장 결정 · 보류 ${held}장" else totals,
                                style = MaterialTheme.typography.bodyLarge)
                        }
                        Text("원본은 그대로 있어요. 후보는 이동 전에 다시 확인해요.",
                            style = MaterialTheme.typography.bodyMedium, color = Muted)
                        if (held > 0) ActionButton("보류한 파일 다시 보기", {
                            deferred.repeatDeferred()
                            next = 0
                            previousVersion = null
                            lastChoice = null
                        }, Modifier.fillMaxWidth(), enabled = !saving)
                    }
                    footer()
                }
            } else {
                val open = { preview = videoReviewKey(current) }
                // A lambda lets each gesture read the current photo and cursor.
                val onDecision: (SwipeChoice) -> Unit = { choice -> decide(choice) }
                val controls: @Composable (Modifier) -> Unit = { modifier ->
                    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        // Keep only the caption scrollable on very short windows.
                        val caption = if (horizontal) Modifier.weight(1f)
                            else Modifier.heightIn(max = captionHeight)
                        Column(caption.fillMaxWidth().verticalScroll(rememberScrollState())) {
                            SwipeFileInfo(current)
                            if (versions != null) {
                                Text("재검토 ${deck.size}장 · 현재 보류 ${held}장",
                                    style = MaterialTheme.typography.bodyMedium, color = Primary)
                            } else if (changes.isNotEmpty() || onApply == null) {
                                Text("${position}장 결정 · 보류 ${held}장",
                                    style = MaterialTheme.typography.bodyMedium, color = Muted)
                            }
                            if (previousDecision != null) Text("저장한 검토 · ${previousDecision.choiceLabel}",
                                style = MaterialTheme.typography.bodyMedium, color = Muted)
                            if (!canAdd) Text(if (isProtected) "보호된 사진은 남김과 보류만 선택할 수 있어요."
                                else "담을 수 있는 개수에 도달했어요. 후보를 줄여 주세요.",
                                style = MaterialTheme.typography.bodyMedium, color = Muted)
                        }
                        SwipeDecisions(canAdd, saving, compact, onDecision)
                        footer()
                    }
                }
                if (horizontal) {
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SwipePreview(current, canAdd, Modifier.weight(1.1f).fillMaxHeight(), open, onDecision)
                        controls(Modifier.weight(1f).fillMaxHeight())
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        SwipePreview(current, canAdd, Modifier.weight(1f).fillMaxWidth(), open, onDecision)
                        controls(Modifier.fillMaxWidth())
                    }
                }
                if (preview == videoReviewKey(current)) {
                    MediaPreviewDialog(current, onDismiss = { preview = null }, onOpen = onOpenMedia)
                }
            }
        }
    }
    if (confirmExit != null && onApply != null) {
        val leaving = confirmExit == true
        AlertDialog(
            onDismissRequest = { confirmExit = null },
            title = { Text("이번 선택을 검토함에 남길까요?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(totals, style = MaterialTheme.typography.titleSmall)
                    Text("반영하면 선택한 후보를 이번 목록에 담아요. 저장하지 않으면 이번 선택은 사라져요.")
                    TextButton(onClick = { confirmExit = null; onBack() }) { Text("저장하지 않고 나가기") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmExit = null
                    onApply(changes, !leaving)
                }, enabled = changes.isNotEmpty() && !saving) {
                    Text(if (leaving) "검토함에 반영" else "저장하고 마치기")
                }
            },
            dismissButton = { TextButton(onClick = { confirmExit = null }) { Text("계속 고르기") } },
        )
    }
}

@Composable
private fun SwipeFileInfo(file: MediaItem) {
    var expanded by remember(file) { mutableStateOf(false) }
    val caption = remember(file) {
        val date = file.dateTakenMs.takeIf { it > 0 }?.let { dateLabel(it).substringBefore(' ') }
        val folder = file.relativePath.trimEnd('/').substringAfterLast('/').takeIf { it.isNotBlank() }
        listOfNotNull(date, folder).joinToString(" · ").ifEmpty { file.displayName }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .semantics { role = Role.Button }
        .plainClick { expanded = true }, verticalAlignment = Alignment.CenterVertically) {
        Text(caption, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium, color = Muted)
        GalliIcon(Icons.Outlined.Info, "파일 정보 보기", Modifier.size(22.dp), Muted)
    }
    if (expanded) {
        AlertDialog(
            onDismissRequest = { expanded = false },
            title = { Text("파일 정보") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(file.displayName, style = MaterialTheme.typography.titleSmall)
                    val kind = if (file.kind == MediaKind.VIDEO) "동영상 · ${durationLabel(file.durationMs)}" else "사진"
                    Text("$kind · ${bytesLabel(file.sizeBytes)}")
                    Text("촬영일 · ${dateLabel(file.dateTakenMs)}")
                    Text("위치 · ${file.relativePath}")
                }
            },
            confirmButton = { TextButton(onClick = { expanded = false }) { Text("닫기") } },
        )
    }
}

@Composable
private fun SwipeDecisions(canAdd: Boolean, saving: Boolean, compact: Boolean, decide: (SwipeChoice) -> Unit) {
    val shape = MaterialTheme.shapes.small
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (choice in SwipeChoice.entries) {
            val enabled = !saving && (choice != SwipeChoice.CART || canAdd)
            val primary = enabled && choice == SwipeChoice.KEEP
            val tint = when {
                !enabled -> Muted
                primary -> OnPrimary
                else -> Ink
            }
            val arrow = when (choice) {
                SwipeChoice.CART -> Icons.Outlined.West
                SwipeChoice.DEFER -> Icons.Outlined.North
                SwipeChoice.KEEP -> Icons.Outlined.East
            }
            Column(Modifier.weight(1f).heightIn(min = if (compact) 52.dp else 72.dp)
                .clip(shape).background(if (primary) Primary else if (enabled) AppSurface else Panel)
                .border(1.dp, if (primary) Primary else Line, shape)
                .semantics { role = Role.Button }.plainClick(enabled) { decide(choice) }
                .padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)) {
                if (!compact) GalliIcon(arrow, null, Modifier.size(24.dp), tint)
                Text(choice.label, color = tint, style = MaterialTheme.typography.titleSmall)
            }
        }
    }
}

@Composable
private fun SwipePreview(
    file: MediaItem, canAdd: Boolean, modifier: Modifier, open: () -> Unit, decide: (SwipeChoice) -> Unit,
) {
    var offset by remember(file, canAdd) { mutableStateOf(Offset.Zero) }
    val threshold = with(LocalDensity.current) { 56.dp.toPx() }
    val choice = swipeChoice(offset.x, offset.y, threshold)
    val latestDecision by rememberUpdatedState(decide)
    Box(modifier.clip(MaterialTheme.shapes.small).background(Panel).testTag("swipe-cleanup-preview")
        .semantics { contentDescription = "${file.displayName} 미리보기" }
        .pointerInput(file, canAdd, threshold) {
            // A finished card must never contribute horizontal motion to the next swipe.
            var drag = Offset.Zero
            detectDragGestures(
                onDragStart = { drag = Offset.Zero },
                onDragCancel = { offset = Offset.Zero },
                onDragEnd = {
                    val action = swipeChoice(drag.x, drag.y, threshold)
                    offset = Offset.Zero
                    if (action != null) latestDecision(action)
                },
            ) { change, amount ->
                change.consume()
                drag += amount
                offset = drag
            }
        }.plainClick(action = open), contentAlignment = Alignment.Center) {
        MediaThumbnail(file, Modifier.fillMaxSize().graphicsLayer {
            translationX = offset.x.coerceIn(-threshold, threshold)
            translationY = offset.y.coerceIn(-threshold, threshold)
        }, contentScale = ContentScale.Fit, contentDescription = null)
        if (choice != null) {
            Text(if (choice == SwipeChoice.CART && !canAdd) "후보로 담을 수 없어요" else choice.label,
                Modifier.background(AppSurface).padding(12.dp), style = MaterialTheme.typography.titleMedium)
        }
    }
}
