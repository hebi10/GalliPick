package com.hebi.gallipick.ui

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.ZoomIn
import androidx.compose.material.icons.outlined.ZoomOut
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.hebi.gallipick.data.PHOTO_PREVIEW_MAX_EDGE
import com.hebi.gallipick.data.decodePhotoBitmap
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal const val PREVIEW_MAX_EDGE = PHOTO_PREVIEW_MAX_EDGE

internal suspend fun decodePreviewBitmap(context: Context, uri: Uri): Bitmap =
    decodePhotoBitmap(context, uri, PREVIEW_MAX_EDGE)

@Composable
internal fun MediaPreviewDialog(item: MediaItem, onDismiss: () -> Unit, onOpen: (MediaItem) -> Unit) {
    MediaPreviewDialog(item, onDismiss, onOpen, initialPositionMs = 0L)
}

@Composable
internal fun MediaPreviewDialog(
    item: MediaItem, onDismiss: () -> Unit, onOpen: (MediaItem) -> Unit, initialPositionMs: Long,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(item.displayName, maxLines = 1, style = MaterialTheme.typography.titleMedium)
                        Text("${if (item.kind == MediaKind.VIDEO) "동영상" else "사진"} · ${bytesLabel(item.sizeBytes)}", maxLines = 1, style = MaterialTheme.typography.bodySmall, color = Muted)
                    }
                    IconAction("미리보기 닫기", Icons.Outlined.Close, onClick = onDismiss)
                }
                key(item.uri, item.fingerprint, item.volumeVersion) {
                    if (item.kind == MediaKind.PHOTO) PhotoPreview(item, Modifier.weight(1f))
                    else VideoPreview(item, Modifier.weight(1f), initialPositionMs = initialPositionMs)
                }
                TextButton(onClick = { onDismiss(); onOpen(item) }, modifier = Modifier.align(Alignment.CenterHorizontally).heightIn(min = 48.dp)) {
                    GalliIcon(Icons.Outlined.OpenInNew, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("외부 앱에서 원본 열기")
                }
            }
        }
    }
}

@Composable
internal fun rememberPreviewStarted(): Boolean {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var started by remember(lifecycle) { mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ -> started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    return started
}

private sealed interface PhotoState {
    data object Loading : PhotoState
    data class Ready(val bitmap: Bitmap) : PhotoState
    data class Failed(val message: String) : PhotoState
}

@Composable
internal fun PhotoPreview(
    item: MediaItem,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    pagingGestures: Boolean = false,
    scrollingGestures: Boolean = false,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val started = rememberPreviewStarted()
    var attempt by remember { mutableIntStateOf(0) }
    var state by remember(item.uri, item.fingerprint, item.volumeVersion) { mutableStateOf<PhotoState>(PhotoState.Loading) }
    LaunchedEffect(context, lifecycle, item.uri, item.fingerprint, item.volumeVersion, attempt) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            state = PhotoState.Loading
            try {
                state = PhotoState.Ready(decodePreviewBitmap(context, Uri.parse(item.uri)))
                awaitCancellation()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                state = PhotoState.Failed("미리보기 메모리가 부족합니다. 다른 앱을 닫고 다시 시도해 주세요.")
                awaitCancellation()
            } catch (_: Exception) {
                state = PhotoState.Failed("사진을 불러올 수 없습니다. 파일과 접근 권한을 확인해 주세요.")
                awaitCancellation()
            } finally {
                // Drop displayed ownership. Recycling a bitmap still referenced by a render frame is unsafe.
                state = PhotoState.Loading
            }
        }
    }
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        if (!started) Text("앱으로 돌아오면 미리보기를 다시 불러옵니다.", Modifier.padding(24.dp), color = Muted)
        else when (val current = state) {
            PhotoState.Loading -> CircularProgressIndicator(Modifier.semantics { contentDescription = "사진을 불러오는 중" })
            is PhotoState.Failed -> PreviewError(current.message) { attempt++ }
            is PhotoState.Ready -> ZoomablePhoto(current.bitmap, item.displayName, compact, pagingGestures, scrollingGestures)
        }
    }
}

@Composable
internal fun ZoomablePhoto(
    bitmap: Bitmap,
    name: String,
    compact: Boolean = false,
    pagingGestures: Boolean = false,
    scrollingGestures: Boolean = false,
) {
    var scale by remember(bitmap) { mutableFloatStateOf(1f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }

    fun boundedOffset(candidate: Offset, zoom: Float): Offset {
        if (viewport.width == 0 || viewport.height == 0) return Offset.Zero
        val fit = min(viewport.width.toFloat() / bitmap.width, viewport.height.toFloat() / bitmap.height)
        val limitX = max(0f, (bitmap.width * fit * zoom - viewport.width) / 2f)
        val limitY = max(0f, (bitmap.height * fit * zoom - viewport.height) / 2f)
        return Offset(candidate.x.coerceIn(-limitX, limitX), candidate.y.coerceIn(-limitY, limitY))
    }
    val gestures = if (scrollingGestures) {
        Modifier.scrollFriendlyPhotoTransform(
            canPan = { pan ->
                val applied = boundedOffset(offset + pan, scale) - offset
                photoPanUsesDrag(pan, applied)
            },
            onTransform = { zoom, pan ->
                val before = offset
                val nextScale = (scale * zoom).coerceIn(1f, 6f)
                offset = boundedOffset(offset * (nextScale / scale) + pan, nextScale)
                scale = nextScale
                offset - before
            },
        )
    } else if (pagingGestures) {
        val transform = rememberTransformableState { zoom, pan, _ ->
            val nextScale = (scale * zoom).coerceIn(1f, 6f)
            offset = boundedOffset(offset * (nextScale / scale) + pan, nextScale)
            scale = nextScale
        }
        // At fit scale, leave a one-finger swipe to the surrounding pager.
        Modifier.transformable(transform, canPan = { scale > 1f }, lockRotationOnZoomPan = true)
    } else {
        Modifier.pointerInput(bitmap, viewport) {
            detectTransformGestures { centroid, pan, zoom, _ ->
                val nextScale = (scale * zoom).coerceIn(1f, 6f)
                val focalPoint = centroid - Offset(viewport.width / 2f, viewport.height / 2f)
                offset = boundedOffset((offset - focalPoint) * (nextScale / scale) + focalPoint + pan, nextScale)
                scale = nextScale
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds().background(Color.Black)
            .onSizeChanged { viewport = it; offset = boundedOffset(offset, scale) }
            .then(gestures), contentAlignment = Alignment.Center) {
            Image(bitmap.asImageBitmap(), "사진 미리보기: $name", Modifier.fillMaxSize()
                .semantics { stateDescription = "${(scale * 100).roundToInt()}%" }
                .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y },
                contentScale = ContentScale.Fit)
        }
        if (!pagingGestures) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                IconAction("사진 축소", Icons.Outlined.ZoomOut) { scale = max(1f, scale / 1.5f); offset = boundedOffset(offset, scale) }
                Text("${(scale * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge)
                IconAction("사진 확대", Icons.Outlined.ZoomIn) { scale = min(6f, scale * 1.5f); offset = boundedOffset(offset, scale) }
                TextButton(onClick = { scale = 1f; offset = Offset.Zero }) { Text("맞춤") }
            }
        }
        if (!compact) {
            Text("두 손가락으로 확대하고 끌어서 이동", Modifier.align(Alignment.CenterHorizontally), style = MaterialTheme.typography.bodySmall, color = Muted)
            Text("미리보기 ${bitmap.width} × ${bitmap.height} · 긴 변 최대 2,048px", Modifier.padding(12.dp).align(Alignment.CenterHorizontally),
                style = MaterialTheme.typography.bodySmall, color = Muted)
        }
    }
}

internal fun photoPanUsesDrag(drag: Offset, applied: Offset): Boolean =
    if (kotlin.math.abs(drag.y) >= kotlin.math.abs(drag.x)) applied.y != 0f else applied.x != 0f

@Composable
internal fun Modifier.scrollFriendlyPhotoTransform(
    canPan: (Offset) -> Boolean,
    onTransform: (zoom: Float, pan: Offset) -> Offset,
): Modifier {
    val dispatcher = remember { NestedScrollDispatcher() }
    val connection = remember { object : NestedScrollConnection {} }
    val transform = rememberTransformableState { zoom, pan, _ ->
        val applied = onTransform(zoom, pan)
        // Continue the same drag in the parent when the photo reaches its vertical edge.
        if (zoom == 1f && pan.y != applied.y) {
            dispatcher.dispatchPostScroll(applied, Offset(0f, pan.y - applied.y), NestedScrollSource.UserInput)
        }
    }
    return nestedScroll(connection, dispatcher).transformable(transform, canPan = canPan, lockRotationOnZoomPan = true)
}

@Composable
internal fun PreviewError(message: String, onRetry: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp).heightIn(max = 300.dp)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(message, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onRetry) { Text("다시 시도") }
        }
    }
}
