package com.hebi.gallipick.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.SelectionPolicy
import java.util.UUID
import kotlin.math.abs

internal enum class SwipeChoice(val label: String) { CART("후보"), DEFER("보류"), KEEP("남김") }

internal fun swipeChoice(dx: Float, dy: Float, threshold: Float): SwipeChoice? = when {
    abs(dx) >= threshold && abs(dx) > abs(dy) * 1.25f -> if (dx < 0) SwipeChoice.CART else SwipeChoice.KEEP
    dy <= -threshold && -dy > abs(dx) * 1.25f -> SwipeChoice.DEFER
    else -> null
}

internal fun previousSwipeFile(files: List<MediaItem>, next: Int, version: String?): MediaItem? =
    files.getOrNull(next - 1)?.takeIf { it.canTrash() && !it.isTrashed && videoReviewKey(it) == version }

// Keep potentially large queues out of saved instance state. Store URI and version
// only in memory for this visit, even when the activity is recreated.
internal class SwipeDeferredState : ViewModel() {
    private var active: SwipeReviewSession? = null
    fun session(id: String): SwipeReviewSession =
        active?.takeIf { it.id == id } ?: SwipeReviewSession(id).also { active = it }
}

internal class SwipeReviewSession(val id: String) {
    var round by mutableStateOf<Map<String, String>?>(null)
        private set
    private val later = mutableStateMapOf<String, String>()
    val count: Int get() = later.size

    fun defer(file: MediaItem) { later[file.uri] = videoReviewKey(file) }
    fun undoDefer(file: MediaItem) { later.remove(file.uri) }

    fun repeatDeferred() {
        round = later.toMap()
        later.clear()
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
) {
    // Save only the cursor and version digests. Never put a whole media catalog in the activity bundle.
    var next by rememberSaveable { mutableIntStateOf(0) }
    var previousVersion by rememberSaveable { mutableStateOf<String?>(null) }
    var lastChoice by rememberSaveable { mutableStateOf<SwipeChoice?>(null) }
    var preview by rememberSaveable { mutableStateOf<String?>(null) }
    val holder = viewModel<SwipeDeferredState>()
    val visit = rememberSaveable { UUID.randomUUID().toString() }
    val deferred = remember(holder, visit) { holder.session(visit) }
    val versions = deferred.round
    val deck = remember(files, versions) {
        if (versions == null) files else files.filter { it.uri in versions && versions[it.uri] == videoReviewKey(it) }
    }
    val previous = previousSwipeFile(deck, next, previousVersion)
    val position = if (previous == null) 0 else next
    val current = deck.getOrNull(position)
    val canAdd = cartRemaining > 0
    val canUndo = previous != null && lastChoice != null

    fun decide(choice: SwipeChoice) {
        if (current == null || current.isTrashed || !current.canTrash() || (choice == SwipeChoice.CART && !canAdd)) return
        // Two taps before the next composition must not enqueue the same card twice.
        val key = videoReviewKey(current)
        if (previousVersion == key && next == position + 1) return
        if (choice == SwipeChoice.DEFER) deferred.defer(current)
        previousVersion = key
        lastChoice = choice
        next = position + 1
        if (choice == SwipeChoice.CART) onAdd(current)
    }

    fun undo() {
        if (previous == null || lastChoice == null) return
        val undoCart = lastChoice == SwipeChoice.CART
        if (lastChoice == SwipeChoice.DEFER) deferred.undoDefer(previous)
        lastChoice = null
        next = position - 1
        previousVersion = deck.getOrNull(next - 1)?.let(::videoReviewKey)
        if (undoCart) onUndoAdd(previous)
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconAction("정리로 돌아가기", Icons.AutoMirrored.Outlined.ArrowBack, onClick = onBack)
            Text("스와이프 정리", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            TextAction("장바구니", onCart)
        }
        LinearProgressIndicator(
            progress = { position.toFloat() / deck.size.coerceAtLeast(1) },
            modifier = Modifier.fillMaxWidth(), color = Primary, trackColor = Line,
        )
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val controls: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier.verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("검토 $position / ${deck.size}개 · 보류 ${deferred.count}개", style = MaterialTheme.typography.labelLarge, color = Muted)
                    if (current != null) {
                        Text(current.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                        val detail = if (current.kind == MediaKind.VIDEO) "동영상 · ${durationLabel(current.durationMs)}" else "사진"
                        Text("$detail · ${bytesLabel(current.sizeBytes)} · ${current.relativePath}",
                            style = MaterialTheme.typography.bodySmall, color = Muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(if (canAdd) "왼쪽은 장바구니 후보, 위는 보류, 오른쪽은 남김입니다."
                            else "장바구니가 가득 찼습니다. 후보를 비운 뒤 추가해 주세요.",
                            style = MaterialTheme.typography.bodySmall, color = Muted)
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (choice in SwipeChoice.entries) {
                                ActionButton(choice.label, { decide(choice) }, Modifier.weight(1f),
                                    enabled = choice != SwipeChoice.CART || canAdd,
                                    tone = GalliTone.Safe.takeIf { choice == SwipeChoice.KEEP })
                            }
                        }
                    } else {
                        Text(if (deck.isEmpty()) "검토할 파일이 없습니다" else "검토를 마쳤습니다",
                            style = MaterialTheme.typography.titleMedium)
                        Text("장바구니에서 후보를 확인한 뒤 직접 이동할 수 있습니다.",
                            style = MaterialTheme.typography.bodyMedium, color = Muted)
                        if (deferred.count > 0) ActionButton("보류한 파일 다시 보기", {
                            deferred.repeatDeferred()
                            next = 0
                            previousVersion = null
                            lastChoice = null
                        }, Modifier.fillMaxWidth())
                    }
                    ActionButton("직전 취소", { undo() }, Modifier.fillMaxWidth(), enabled = canUndo)
                }
            }
            if (current == null) {
                controls(Modifier.fillMaxWidth())
            } else {
                val open = { preview = videoReviewKey(current) }
                // Local callable references compare equal even when they capture a different
                // photo and cursor. A lambda lets the gesture read the current decision.
                val onDecision: (SwipeChoice) -> Unit = { choice -> decide(choice) }
                if (maxWidth >= 560.dp && maxWidth > maxHeight) {
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        SwipePreview(current, canAdd, Modifier.weight(1f).fillMaxHeight(), open, onDecision)
                        controls(Modifier.weight(1f))
                    }
                } else {
                    val reserve = 254.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                    val imageHeight = (maxHeight - reserve).coerceIn(maxHeight * 0.38f, maxHeight * 0.65f)
                    Column(Modifier.fillMaxSize()) {
                        SwipePreview(current, canAdd, Modifier.height(imageHeight).fillMaxWidth(), open, onDecision)
                        controls(Modifier.weight(1f).fillMaxWidth())
                    }
                }
                if (preview != null && preview == videoReviewKey(current)) {
                    MediaPreviewDialog(current, onDismiss = { preview = null }, onOpen = onOpenMedia)
                }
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
    Box(modifier.galliCardSurface(Panel).testTag("swipe-cleanup-preview")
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
            Text(if (choice == SwipeChoice.CART && !canAdd) "장바구니 가득 참" else choice.label,
                Modifier.background(AppSurface).padding(12.dp), style = MaterialTheme.typography.titleMedium)
        }
    }
}
