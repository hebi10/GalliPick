package com.hebi.gallipick.ui

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CenterFocusStrong
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.hebi.gallipick.domain.MediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class ABPhotoTransform(val zoom: Float = 1f, val x: Float = 0f, val y: Float = 0f) {
    fun zoomBy(factor: Float): ABPhotoTransform = copy(zoom = (zoom * factor).coerceIn(1f, 6f)).let {
        if (it.zoom == 1f) it.copy(x = 0f, y = 0f) else it
    }

    fun panBy(pan: Offset, viewport: IntSize, bitmap: Bitmap, factor: Float): ABPhotoTransform {
        val nextZoom = (zoom * factor).coerceIn(1f, 6f)
        if (viewport.width == 0 || viewport.height == 0) return copy(zoom = nextZoom)
        val fit = min(viewport.width.toFloat() / bitmap.width, viewport.height.toFloat() / bitmap.height)
        val limitX = max(0f, (bitmap.width * fit * nextZoom - viewport.width) / 2f) / viewport.width
        val limitY = max(0f, (bitmap.height * fit * nextZoom - viewport.height) / 2f) / viewport.height
        return ABPhotoTransform(nextZoom,
            (x + pan.x / viewport.width).coerceIn(-limitX, limitX),
            (y + pan.y / viewport.height).coerceIn(-limitY, limitY))
    }
}

private val transformSaver = listSaver<ABPhotoTransform, Float>(
    save = { listOf(it.zoom, it.x, it.y) },
    restore = { ABPhotoTransform(it[0], it[1], it[2]) },
)

private sealed interface ABPhotoState {
    data object Loading : ABPhotoState
    data class Ready(val bitmap: Bitmap) : ABPhotoState
    data object Failed : ABPhotoState
}

/** Only two explicitly compared photos are decoded with the existing 2048px bounded decoder. */
@Composable
private fun ABPhotoCanvas(
    item: MediaItem,
    slot: String,
    transform: ABPhotoTransform,
    onTransform: (ABPhotoTransform) -> Unit,
    gesturesEnabled: Boolean,
    modifier: Modifier,
    withinScrollableCompare: Boolean = false,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var attempt by remember(item.uri) { mutableIntStateOf(0) }
    var state by remember(item.uri, item.fingerprint, item.volumeVersion) {
        mutableStateOf<ABPhotoState>(ABPhotoState.Loading)
    }
    LaunchedEffect(context, lifecycle, item.uri, item.fingerprint, item.volumeVersion, attempt) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            state = ABPhotoState.Loading
            try {
                state = ABPhotoState.Ready(decodePreviewBitmap(context, Uri.parse(item.uri)))
                awaitCancellation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                state = ABPhotoState.Failed
                awaitCancellation()
            } catch (_: Exception) {
                state = ABPhotoState.Failed
                awaitCancellation()
            } finally {
                state = ABPhotoState.Loading
            }
        }
    }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    val currentTransform by rememberUpdatedState(transform)
    val sendTransform by rememberUpdatedState(onTransform)
    val gestures = when {
        !gesturesEnabled -> Modifier
        withinScrollableCompare -> Modifier.scrollFriendlyPhotoTransform(
            canPan = { pan ->
                val bitmap = (state as? ABPhotoState.Ready)?.bitmap
                bitmap != null && currentTransform.draggable(pan, viewport, bitmap)
            },
            onTransform = { zoom, pan ->
                val bitmap = (state as? ABPhotoState.Ready)?.bitmap
                if (bitmap == null) Offset.Zero
                else {
                    val current = currentTransform.panBy(Offset.Zero, viewport, bitmap, 1f)
                    val next = current.panBy(pan, viewport, bitmap, zoom)
                    if (next != current) sendTransform(next)
                    Offset((next.x - current.x) * viewport.width, (next.y - current.y) * viewport.height)
                }
            },
        )
        else -> Modifier.pointerInput(item.uri) {
            detectTransformGestures { _, pan, zoom, _ ->
                val bitmap = (state as? ABPhotoState.Ready)?.bitmap ?: return@detectTransformGestures
                sendTransform(currentTransform.panBy(pan, viewport, bitmap, zoom))
            }
        }
    }
    Box(
        modifier.clipToBounds().background(Panel).onSizeChanged { viewport = it }
            .then(gestures).semantics {
                contentDescription = "$slot 사진 미리보기"
                stateDescription = "${(transform.zoom * 100).roundToInt()}% 확대"
            }.testTag("AB-$slot-preview"),
        contentAlignment = Alignment.Center,
    ) {
        when (val display = state) {
            ABPhotoState.Loading ->
                CircularProgressIndicator(Modifier.semantics { contentDescription = "$slot 사진 로딩 중" })
            ABPhotoState.Failed -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text("사진을 불러오지 못했습니다.", style = MaterialTheme.typography.bodySmall, color = Muted)
                TextButton(onClick = { attempt++ }) { Text("$slot 다시 시도") }
            }
            is ABPhotoState.Ready -> {
                val bitmap = display.bitmap
                val fit = if (viewport.width > 0 && viewport.height > 0)
                    min(viewport.width.toFloat() / bitmap.width, viewport.height.toFloat() / bitmap.height)
                    else 0f
                val boundX = if (viewport.width > 0)
                    max(0f, (bitmap.width * fit * transform.zoom - viewport.width) / 2f) else 0f
                val boundY = if (viewport.height > 0)
                    max(0f, (bitmap.height * fit * transform.zoom - viewport.height) / 2f) else 0f
                Image(bitmap.asImageBitmap(), "$slot 사진: ${item.displayName}",
                    Modifier.fillMaxSize().graphicsLayer {
                        scaleX = transform.zoom
                        scaleY = transform.zoom
                        translationX = (transform.x * viewport.width).coerceIn(-boundX, boundX)
                        translationY = (transform.y * viewport.height).coerceIn(-boundY, boundY)
                    }, contentScale = ContentScale.Fit)
            }
        }
    }
}

private fun ABPhotoTransform.draggable(pan: Offset, viewport: IntSize, bitmap: Bitmap): Boolean {
    val current = panBy(Offset.Zero, viewport, bitmap, 1f)
    val next = current.panBy(pan, viewport, bitmap, 1f)
    return photoPanUsesDrag(
        pan, Offset((next.x - current.x) * viewport.width, (next.y - current.y) * viewport.height),
    )
}

/** Explicit candidate selection delegates to the existing screen's file-protection policy. */
@Composable
internal fun ABPhotoComparison(
    a: MediaItem,
    b: MediaItem,
    selectedUris: Set<String>,
    canSelect: (MediaItem) -> Boolean,
    onToggleCandidate: (MediaItem) -> Unit,
    onOpenMedia: (MediaItem) -> Unit,
    modifier: Modifier = Modifier,
    allowEditing: Boolean = true,
    keeperUri: String? = null,
    onChooseKeeper: ((MediaItem) -> Unit)? = null,
    onProtect: ((MediaItem) -> Unit)? = null,
    canProtect: (MediaItem) -> Boolean = { true },
    statusLabel: ((MediaItem) -> String)? = null,
    previewMaxHeight: Dp? = null,
    duplicateControls: Boolean = false,
    selectionAtLimit: Boolean = false,
    review: PhotoCompareControls? = null,
) {
    var mode by rememberSaveable { mutableStateOf("side") }
    var fullscreen by rememberSaveable(a.uri, b.uri) { mutableStateOf(false) }
    var synchronized by rememberSaveable { mutableStateOf(true) }
    var activeSlot by rememberSaveable { mutableStateOf("A") }
    var divider by rememberSaveable { mutableFloatStateOf(.5f) }
    var shared by rememberSaveable(a.uri, b.uri, stateSaver = transformSaver) { mutableStateOf(ABPhotoTransform()) }
    var first by rememberSaveable(a.uri, stateSaver = transformSaver) { mutableStateOf(ABPhotoTransform()) }
    var second by rememberSaveable(b.uri, stateSaver = transformSaver) { mutableStateOf(ABPhotoTransform()) }
    if (review != null) {
        LaunchedEffect(review.activeSlot) { activeSlot = review.activeSlot }
    }
    fun zoomFor(slot: String): ABPhotoTransform = if (synchronized) shared else if (slot == "A") first else second
    fun change(slot: String, next: ABPhotoTransform) {
        if (synchronized) shared = next
        else if (slot == "A") first = next else second = next
    }
    fun setZoomLink(enabled: Boolean) {
        if (enabled) shared = zoomFor(activeSlot)
        else { first = shared; second = shared }
        synchronized = enabled
    }
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val availableWidth = maxWidth
        val tablet = availableWidth >= 700.dp * fontScale
        val defaultPreviewHeight = when {
            review != null && tablet -> 400.dp
            tablet -> 340.dp
            else -> 270.dp
        }
        val previewHeight = minOf(defaultPreviewHeight, previewMaxHeight ?: defaultPreviewHeight)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (duplicateControls) {
                DuplicateCompareModes(mode, onModeChange = { mode = it })
            } else if (review == null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { mode = "side" },
                    modifier = Modifier.semantics { contentDescription = "나란히 비교 모드" }) {
                    Text("나란히", color = if (mode == "side") Primary else Muted)
                }
                TextButton(onClick = { mode = "slider" },
                    modifier = Modifier.semantics { contentDescription = "슬라이더 비교 모드" }) {
                    Text("슬라이더", color = if (mode == "slider") Primary else Muted)
                }
                Spacer(Modifier.weight(1f))
                Text("동기화", style = MaterialTheme.typography.labelSmall, color = Muted)
                Switch(checked = synchronized, onCheckedChange = ::setZoomLink,
                    modifier = Modifier.semantics { contentDescription = "A/B 확대 동기화" })
            }
            if (!duplicateControls && review == null && !synchronized) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("A", "B").forEach { slot ->
                        TextButton(
                            onClick = { activeSlot = slot },
                            modifier = Modifier.semantics { contentDescription = "$slot 확대 대상" },
                        ) {
                            Text("$slot 개별 조절", color = if (activeSlot == slot) Primary else Muted)
                        }
                    }
                }
            }
            if (mode != "slider" && review != null) {
                val pair: @Composable (Modifier) -> Unit = { tile ->
                    listOf("A" to a, "B" to b).forEach { (slot, item) ->
                        ReviewPhotoTile(item, slot, mode == "vertical", review, tile, previewHeight) { image ->
                            ABPhotoCanvas(item, slot, zoomFor(slot), { next ->
                                activeSlot = slot
                                change(slot, next)
                            }, true, image, withinScrollableCompare = true)
                        }
                    }
                }
                if (mode == "vertical") {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair(Modifier.fillMaxWidth())
                    }
                } else {
                    Row(Modifier.fillMaxWidth().testTag("비교 사진 미리보기"),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) { pair(Modifier.weight(1f)) }
                }
            } else if (mode == "side") {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("A" to a, "B" to b).forEach { (slot, item) ->
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("$slot · ${item.displayName}", maxLines = 1,
                                overflow = if (duplicateControls) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium)
                            ABPhotoCanvas(item, slot, zoomFor(slot), { next ->
                                activeSlot = slot; change(slot, next)
                            }, true, Modifier.fillMaxWidth().height(previewHeight),
                                withinScrollableCompare = duplicateControls)
                        }
                    }
                }
            } else {
                BoxWithConstraints(Modifier.fillMaxWidth().height(previewHeight)
                    .pointerInput(a.uri, b.uri) {
                        detectHorizontalDragGestures { event, drag ->
                            if (size.width > 0) {
                                divider = (divider + drag / size.width).coerceIn(0f, 1f)
                                event.consume()
                            }
                        }
                    }.testTag("AB-slider-preview")) {
                    ABPhotoCanvas(a, "A", zoomFor("A"), { next -> change("A", next) },
                        false, Modifier.fillMaxSize())
                    ABPhotoCanvas(b, "B", zoomFor("B"), { next -> change("B", next) },
                        false, Modifier.fillMaxSize().drawWithContent {
                            clipRect(left = size.width * divider) { this@drawWithContent.drawContent() }
                        })
                    Box(Modifier.align(Alignment.CenterStart)
                        .offset(x = maxWidth * divider - 1.dp)
                        .width(2.dp).fillMaxHeight().background(Primary))
                    if (duplicateControls) DuplicateSliderHandle(divider, maxWidth)
                    Text("A", Modifier.align(Alignment.TopStart).padding(8.dp),
                        color = Ink, style = MaterialTheme.typography.titleSmall)
                    Text("B", Modifier.align(Alignment.TopEnd).padding(8.dp),
                        color = Ink, style = MaterialTheme.typography.titleSmall)
                }
                Slider(value = divider, onValueChange = { divider = it },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "A/B 슬라이더 위치" })
            }
            if (review != null) {
                if (mode == "slider") {
                    Row(Modifier.fillMaxWidth()) {
                        listOf("A" to a, "B" to b).forEach { (slot, item) ->
                            ReviewPhotoDecision(item, slot, review, Modifier.weight(1f))
                        }
                    }
                }
                ReviewZoomToolbar(
                    linked = synchronized, onLinked = ::setZoomLink,
                    activeSlot = activeSlot, onSlot = { activeSlot = it; review.onFocus(it) },
                    mode = mode, onMode = { mode = it },
                    percent = (zoomFor(activeSlot).zoom * 100).roundToInt(),
                    zoomOut = { change(activeSlot, zoomFor(activeSlot).zoomBy(1f / 1.5f)) },
                    zoomIn = { change(activeSlot, zoomFor(activeSlot).zoomBy(1.5f)) },
                    reset = { change(activeSlot, ABPhotoTransform()) },
                    fullscreen = { fullscreen = true },
                    photos = review.thumbnails,
                )
            } else if (duplicateControls) {
                DuplicateCompareZoomControls(
                    percent = (zoomFor(activeSlot).zoom * 100).roundToInt(),
                    linked = synchronized,
                    activeSlot = activeSlot,
                    onLinkChange = ::setZoomLink,
                    onSlotChange = { activeSlot = it },
                    zoomOut = { change(activeSlot, zoomFor(activeSlot).zoomBy(1f / 1.5f)) },
                    zoomIn = { change(activeSlot, zoomFor(activeSlot).zoomBy(1.5f)) },
                    reset = { change(activeSlot, ABPhotoTransform()) },
                    openFullscreen = { fullscreen = true },
                )
            } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(
                if (availableWidth < 400.dp * fontScale) 2.dp else 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconAction("A/B 축소", Icons.Outlined.ZoomOut) {
                    change(activeSlot, zoomFor(activeSlot).zoomBy(1f / 1.5f))
                }
                if (availableWidth >= 300.dp * fontScale) {
                    Text("${(zoomFor(activeSlot).zoom * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelLarge)
                }
                IconAction("A/B 확대", Icons.Outlined.ZoomIn) {
                    change(activeSlot, zoomFor(activeSlot).zoomBy(1.5f))
                }
                IconAction("A/B 화면 맞춤", Icons.Outlined.CenterFocusStrong) {
                    change(activeSlot, ABPhotoTransform())
                }
                IconAction("A/B 전체 화면", Icons.Outlined.Fullscreen) { fullscreen = true }
                Spacer(Modifier.weight(1f))
                if (previewMaxHeight == null && availableWidth >= 400.dp * fontScale) {
                    Text(if (synchronized) "양쪽 동기화" else "$activeSlot 조절",
                        style = MaterialTheme.typography.labelSmall, color = Muted)
                }
            }
            if (review == null) {
                val comparisonInfo = "비교 정보 · 미리보기는 긴 변 최대 2,048px"
                if (!duplicateControls && previewMaxHeight != null && availableWidth >= 360.dp * fontScale) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(comparisonInfo, Modifier.weight(1f), color = Muted,
                            style = MaterialTheme.typography.bodySmall)
                        Text(if (synchronized) "양쪽 동기화" else "$activeSlot 조절",
                            color = Muted, style = MaterialTheme.typography.labelSmall)
                    }
                } else if (!duplicateControls) {
                    Text(comparisonInfo, color = Muted, style = MaterialTheme.typography.bodySmall)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("A" to a, "B" to b).forEach { (slot, item) ->
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            val selected = item.uri in selectedUris
                            Text("$slot · ${item.displayName}", maxLines = if (duplicateControls) 1 else 2,
                                overflow = if (duplicateControls) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleSmall)
                            if (duplicateControls) {
                                Text(item.relativePath.trimEnd('/').ifBlank { "기본 폴더" },
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall, color = Muted)
                                statusLabel?.invoke(item)?.let { status ->
                                    val statusColor = when {
                                        selected -> GalliTone.Destructive.colors.accent
                                        !canSelect(item) -> GalliTone.Safe.colors.accent
                                        else -> Muted
                                    }
                                    Text(status, style = MaterialTheme.typography.labelMedium, color = statusColor)
                                }
                            }
                            Text("${item.width} × ${item.height}", style = MaterialTheme.typography.bodySmall)
                            Text(bytesLabel(item.sizeBytes), style = MaterialTheme.typography.bodySmall)
                            Text("${if (item.dateTakenMs > 0) "촬영일" else "저장일"} ${dateLabel(item.capturedAt)}",
                                style = MaterialTheme.typography.bodySmall, color = Muted)
                            HorizontalDivider(color = Line)
                            if (!duplicateControls) {
                                Text(statusLabel?.invoke(item) ?: if (selected) "정리 후보 · 선택됨" else "남길 사진 · 유지",
                                    style = MaterialTheme.typography.labelMedium, color = Ink)
                            }
                            val candidate = selected || canSelect(item)
                            if (candidate || !duplicateControls) {
                                val label = if (duplicateControls) {
                                    if (selected) "선택 해제" else "휴지통 대상에 추가"
                                } else {
                                    if (selected) "$slot 후보 해제·남기기" else "$slot 정리 후보 선택"
                                }
                                val button = Modifier.fillMaxWidth()
                                ActionButton(label, { onToggleCandidate(item) },
                                    if (duplicateControls) button.semantics { contentDescription = "$slot $label" } else button,
                                    filled = !selected, enabled = allowEditing && candidate && (selected || !selectionAtLimit))
                            }
                            if (!duplicateControls && !candidate) {
                                Text("보존 규칙에 따라 정리 후보로 선택할 수 없습니다.",
                                    style = MaterialTheme.typography.bodySmall, color = Muted)
                            }
                            if (onChooseKeeper != null && keeperUri != null && item.uri != keeperUri) {
                                val button = Modifier.fillMaxWidth()
                                if (duplicateControls) {
                                    ActionButton(
                                        "이 파일 남기기",
                                        { onChooseKeeper(item) },
                                        button.semantics { contentDescription = "$slot 이 파일 남기기" },
                                        enabled = allowEditing, icon = Icons.Outlined.PushPin, tone = GalliTone.Safe,
                                    )
                                } else {
                                    TextButton(onClick = { onChooseKeeper(item) }, enabled = allowEditing, modifier = button) {
                                        Text("$slot 남길 기준 파일로 지정")
                                    }
                                }
                            }
                            if (duplicateControls && onProtect != null) {
                                DuplicateFileActions(
                                    item = item, folderProtected = !canProtect(item),
                                    actionsEnabled = allowEditing, onExclude = { onProtect(item) },
                                    onOpen = { onOpenMedia(item) }, actionContext = slot,
                                )
                            } else {
                                if (onProtect != null) {
                                    TextButton(onClick = { onProtect(item) }, enabled = allowEditing && canProtect(item),
                                        modifier = Modifier.fillMaxWidth()) {
                                        Text(if (item.isProtected) "$slot 보호 해제" else "$slot 파일 보호")
                                    }
                                }
                                TextButton(onClick = { onOpenMedia(item) }, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (duplicateControls) "다른 앱에서 열기" else "$slot 원본 열기")
                                }
                            }
                        }
                    }
                }
                Text(if (duplicateControls) "휴지통 이동은 결과 화면에서 한 번 더 확인합니다."
                    else "사진을 보는 것만으로 정리 후보가 선택되지 않습니다. 실제 이동은 Android 확인창에서 승인합니다.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
        }
    }

    if (fullscreen) {
        Dialog(
            onDismissRequest = { fullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
        ) {
            Surface(Modifier.fillMaxSize().testTag("AB-fullscreen"), color = MaterialTheme.colorScheme.surface) {
                Column(
                    Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (review != null && !duplicateControls) {
                        BoxWithConstraints(Modifier.fillMaxWidth()) {
                            val inlineModes = maxWidth >= 144.dp + 238.dp * fontScale
                            Column(Modifier.fillMaxWidth()) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    if (inlineModes) {
                                        ReviewComparisonModes(mode, { mode = it }, Modifier.weight(1f), fullscreen = true)
                                    } else {
                                        Text("전체 화면 비교", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                    }
                                    GalliIcon(Icons.Outlined.Link, null, Modifier.size(24.dp))
                                    Switch(checked = synchronized, onCheckedChange = ::setZoomLink,
                                        modifier = Modifier.semantics { contentDescription = "전체 화면 A/B 확대 동기화" })
                                    IconAction("A/B 전체 화면 닫기", Icons.Outlined.Close) { fullscreen = false }
                                }
                                if (!inlineModes) ReviewComparisonModes(mode, onMode = { mode = it }, fullscreen = true)
                            }
                        }
                    } else {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text("전체 화면 비교", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            IconAction("A/B 전체 화면 닫기", Icons.Outlined.Close) { fullscreen = false }
                        }
                    }
                    if (duplicateControls) {
                        DuplicateCompareModes(mode, onModeChange = { mode = it }, fullscreen = true)
                    } else if (review == null) BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val controlsWidth = maxWidth
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { mode = "side" },
                                modifier = Modifier.weight(1f).semantics { contentDescription = "전체 화면 나란히 비교 모드" }) {
                                Text("나란히", color = if (mode == "side") Primary else Muted)
                            }
                            TextButton(onClick = { mode = "slider" },
                                modifier = Modifier.weight(1f).semantics { contentDescription = "전체 화면 슬라이더 비교 모드" }) {
                                Text("슬라이더", color = if (mode == "slider") Primary else Muted)
                            }
                            if (controlsWidth >= 430.dp * fontScale) {
                                Text("동기화", style = MaterialTheme.typography.labelSmall, color = Muted)
                            }
                            Switch(checked = synchronized, onCheckedChange = ::setZoomLink,
                                modifier = Modifier.semantics { contentDescription = "전체 화면 A/B 확대 동기화" })
                        }
                    }
                    if (!duplicateControls && !synchronized) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("A", "B").forEach { slot ->
                                TextButton(onClick = { activeSlot = slot; review?.onFocus?.invoke(slot) },
                                    modifier = Modifier.weight(1f).semantics { contentDescription = "전체 화면 $slot 확대 대상" }) {
                                    Text("$slot 개별 조절", color = if (activeSlot == slot) Primary else Muted)
                                }
                            }
                        }
                    }
                    if (mode == "vertical" && review != null) {
                        Column(Modifier.fillMaxWidth().weight(1f),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("A" to a, "B" to b).forEach { (slot, item) ->
                                ABPhotoCanvas(item, slot, zoomFor(slot), { next ->
                                    activeSlot = slot; change(slot, next)
                                }, true, Modifier.fillMaxWidth().weight(1f))
                            }
                        }
                    } else if (mode == "side") {
                        Row(Modifier.fillMaxWidth().weight(1f),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("A" to a, "B" to b).forEach { (slot, item) ->
                                Column(Modifier.weight(1f).fillMaxHeight(),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("$slot · ${item.displayName}", maxLines = 1,
                                        overflow = if (duplicateControls) TextOverflow.MiddleEllipsis else TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelMedium)
                                    ABPhotoCanvas(item, slot, zoomFor(slot), { next ->
                                        activeSlot = slot; change(slot, next)
                                    }, true, Modifier.fillMaxWidth().weight(1f))
                                }
                            }
                        }
                    } else {
                        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)
                            .pointerInput(a.uri, b.uri) {
                                detectHorizontalDragGestures { event, drag ->
                                    if (size.width > 0) {
                                        divider = (divider + drag / size.width).coerceIn(0f, 1f)
                                        event.consume()
                                    }
                                }
                            }.testTag("AB-fullscreen-slider")) {
                            ABPhotoCanvas(a, "A", zoomFor("A"), { next -> change("A", next) },
                                false, Modifier.fillMaxSize())
                            ABPhotoCanvas(b, "B", zoomFor("B"), { next -> change("B", next) },
                                false, Modifier.fillMaxSize().drawWithContent {
                                    clipRect(left = size.width * divider) { this@drawWithContent.drawContent() }
                                })
                            Box(Modifier.align(Alignment.CenterStart)
                                .offset(x = maxWidth * divider - 1.dp)
                                .width(2.dp).fillMaxHeight().background(Primary))
                            if (duplicateControls) DuplicateSliderHandle(divider, maxWidth)
                            Text("A", Modifier.align(Alignment.TopStart).padding(8.dp),
                                color = Ink, style = MaterialTheme.typography.titleSmall)
                            Text("B", Modifier.align(Alignment.TopEnd).padding(8.dp),
                                color = Ink, style = MaterialTheme.typography.titleSmall)
                        }
                        Slider(value = divider, onValueChange = { divider = it },
                            modifier = Modifier.fillMaxWidth().semantics {
                                contentDescription = "A/B 슬라이더 위치"
                            })
                    }
                    if (duplicateControls) {
                        DuplicateCompareZoomControls(
                            percent = (zoomFor(activeSlot).zoom * 100).roundToInt(),
                            linked = synchronized,
                            activeSlot = activeSlot,
                            onLinkChange = ::setZoomLink,
                            onSlotChange = { activeSlot = it },
                            zoomOut = { change(activeSlot, zoomFor(activeSlot).zoomBy(1f / 1.5f)) },
                            zoomIn = { change(activeSlot, zoomFor(activeSlot).zoomBy(1.5f)) },
                            reset = { change(activeSlot, ABPhotoTransform()) },
                        )
                    } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center) {
                        IconAction("전체 화면 A/B 축소", Icons.Outlined.ZoomOut) {
                            change(activeSlot, zoomFor(activeSlot).zoomBy(1f / 1.5f))
                        }
                        Text("${(zoomFor(activeSlot).zoom * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelLarge)
                        IconAction("전체 화면 A/B 확대", Icons.Outlined.ZoomIn) {
                            change(activeSlot, zoomFor(activeSlot).zoomBy(1.5f))
                        }
                        IconAction("전체 화면 A/B 화면 맞춤", Icons.Outlined.CenterFocusStrong) {
                            change(activeSlot, ABPhotoTransform())
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DuplicateCompareModes(mode: String, onModeChange: (String) -> Unit, fullscreen: Boolean = false) {
    val context = if (fullscreen) "전체 화면 " else ""
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        listOf("side" to "나란히", "slider" to "겹쳐 보기").forEachIndexed { index, (value, label) ->
            SegmentedButton(
                selected = mode == value,
                onClick = { onModeChange(value) },
                shape = SegmentedButtonDefaults.itemShape(index = index, count = 2),
                icon = {},
                modifier = Modifier.semantics { contentDescription = "$context$label 비교 모드" },
            ) {
                Text(label)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DuplicateCompareZoomControls(
    percent: Int,
    linked: Boolean,
    activeSlot: String,
    onLinkChange: (Boolean) -> Unit,
    onSlotChange: (String) -> Unit,
    zoomOut: () -> Unit,
    zoomIn: () -> Unit,
    reset: () -> Unit,
    openFullscreen: (() -> Unit)? = null,
) {
    val context = if (openFullscreen == null) "전체 화면 " else ""
    val zoomControls: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction("${context}A/B 축소", Icons.Outlined.ZoomOut, onClick = zoomOut)
            Text("$percent%", style = MaterialTheme.typography.labelLarge)
            IconAction("${context}A/B 확대", Icons.Outlined.ZoomIn, onClick = zoomIn)
            IconAction("${context}A/B 화면 맞춤", Icons.Outlined.CenterFocusStrong, onClick = reset)
            if (openFullscreen != null) {
                IconAction("A/B 전체 화면", Icons.Outlined.Fullscreen, onClick = openFullscreen)
            }
        }
    }
    val linkControl: @Composable (Modifier) -> Unit = { modifier ->
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            Text("함께 확대·이동", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            Switch(checked = linked, onCheckedChange = onLinkChange, modifier = Modifier.semantics {
                contentDescription = "${context}함께 확대·이동"
            })
        }
    }
    val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val controlsFitOnOneLine = maxWidth >= 465.dp * fontScale
        Column(Modifier.fillMaxWidth()) {
            if (controlsFitOnOneLine) {
                Row(verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    zoomControls()
                    linkControl(Modifier.weight(1f))
                }
            } else {
                zoomControls()
                linkControl(Modifier.fillMaxWidth())
            }
            if (!linked) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("A", "B").forEach { slot ->
                        FilterChip(
                            selected = activeSlot == slot,
                            onClick = { onSlotChange(slot) },
                            label = { Text("$slot 조절") },
                            modifier = Modifier.semantics { contentDescription = "$context$slot 확대 대상" },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.DuplicateSliderHandle(divider: Float, width: Dp) {
    val size = 36.dp
    val handleX = (width * divider - size / 2).coerceIn(0.dp, (width - size).coerceAtLeast(0.dp))
    Surface(
        modifier = Modifier.align(Alignment.CenterStart).offset(x = handleX).size(size),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.inverseSurface,
    ) {
        Box(contentAlignment = Alignment.Center) {
            GalliIcon(Icons.Outlined.SwapHoriz, null, Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.inverseOnSurface)
        }
    }
}
