package com.hebi.gallipick.ui

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.FolderStoragePolicy
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.PhotoReviewDecision
import com.hebi.gallipick.domain.storageVolumeLabel
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private sealed interface VideoReviewLoad {
    data object Loading : VideoReviewLoad
    data object Failed : VideoReviewLoad
    data class Ready(val videos: Map<String, MediaItem>) : VideoReviewLoad
}

@Composable
internal fun LargeVideoReviewScreen(
    state: AppUiState,
    onBack: () -> Unit,
    onReview: (List<MediaItem>) -> Unit,
    onOpenMedia: (MediaItem) -> Unit,
    recovery: CatalogRecovery = CatalogRecovery(),
    onAddCandidate: (MediaItem) -> Unit = {},
    onRemoveCandidate: (MediaItem) -> Unit = {},
    onDecision: () -> Unit = {},
    startWithUnreviewed: Boolean = false,
    cart: GalleryCart? = null,
    onCartFull: () -> Unit = {},
) {
    val context = LocalContext.current.applicationContext
    val availability = state.catalogAvailability
    val loadingMessage = "큰 동영상을 확인하고 있습니다."

    var currentKey by rememberSaveable { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction("정리로 돌아가기", Icons.AutoMirrored.Outlined.ArrowBack, onClick = onBack)
            Text("큰 영상 보기", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        }
        if (availability != MediaCatalogAvailability.READY) {
            CatalogNotice(availability, recovery, permissionMessage = "동영상 접근 권한이 필요합니다.",
                errorMessage = "동영상 목록을 불러오지 못했습니다.", loadingMessage = loadingMessage)
            return@Column
        }
        var notes by remember { mutableStateOf<Map<String, PhotoReviewDecision>?>(null) }
        val load = remember(state.access, state.items, state.duplicates, state.duplicateKeepers,
            state.protectedFolders, state.reviewEntries, state.similarGroups, state.burstGroups) {
            mutableStateOf<VideoReviewLoad>(VideoReviewLoad.Loading)
        }
        val list = when (val result = load.value) {
            VideoReviewLoad.Loading -> {
                LaunchedEffect(load) {
                    load.value = try {
                        if (notes == null) notes = withContext(Dispatchers.IO) { loadVideoReviewNotes(context) }
                        withContext(Dispatchers.Default) {
                            val videos = if (startWithUnreviewed) {
                                storageOverview(state, notes.orEmpty()).eligible
                                    .filter { it.kind == com.hebi.gallipick.domain.MediaKind.VIDEO }
                                    .sortedWith(compareByDescending<MediaItem> { it.sizeBytes }.thenBy { it.uri }).take(10)
                            } else largestReviewVideos(state)
                            VideoReviewLoad.Ready(videos.associateBy(::videoReviewKey))
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        VideoReviewLoad.Failed
                    }
                }
                CatalogNotice(MediaCatalogAvailability.LOADING, recovery, loadingMessage = loadingMessage)
                return@Column
            }
            VideoReviewLoad.Failed -> {
                CatalogNotice(MediaCatalogAvailability.ERROR,
                    CatalogRecovery(retry = { load.value = VideoReviewLoad.Loading }),
                    errorMessage = "용량이 큰 동영상을 추리지 못했습니다.")
                return@Column
            }
            is VideoReviewLoad.Ready -> result.videos
        }
        if (list.isEmpty()) {
            Text("접근 가능한 동영상 중 검토할 파일이 없습니다.", style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        var previewKey by rememberSaveable { mutableStateOf<String?>(null) }
        var previewPosition by rememberSaveable { mutableLongStateOf(0L) }
        val decisions = notes.orEmpty()
        val ids = list.keys.toList()
        val index = ids.indexOfFirst { it == currentKey }.coerceAtLeast(0)
        val id = ids[index]
        val file = list.getValue(id)
        val candidates = if (cart == null) list.values.filter { it.uri in state.selected }
            else remember(list, cart.files, decisions) { videoCandidates(list.values.toList(), cart.files, decisions) }
        val selected = file in candidates
        // A saved note (including a legacy candidate) can never initialize a move selection.
        val decision = if (selected) PhotoReviewDecision.CANDIDATE
            else decisions[id]?.takeUnless { it == PhotoReviewDecision.CANDIDATE }
        val scope = if (state.access == MediaAccess.PARTIAL) "허용한 항목 중 " else ""
        val total = FolderStoragePolicy.sumSizes(list.values.toList())

        fun mark(choice: PhotoReviewDecision) {
            if (choice == PhotoReviewDecision.CANDIDATE && selected) {
                if (cart == null) onRemoveCandidate(file) else cart.remove(file)
                return
            }
            if (cart != null) {
                if (choice == PhotoReviewDecision.CANDIDATE) {
                    if (cart.add(listOf(file)) == 0 && retainedCart(cart.files, listOf(file)).isEmpty()) {
                        onCartFull()
                        return
                    }
                } else cart.remove(file)
            } else if (choice == PhotoReviewDecision.CANDIDATE) onAddCandidate(file)
            else if (selected) onRemoveCandidate(file)
            onDecision()
            val updated = updateVideoReviewNote(context, decisions, id, choice)
            notes = updated
            if (choice != decision) {
                val next = (ids.drop(index + 1) + ids.take(index)).firstOrNull { other ->
                    list.getValue(other) !in candidates &&
                        updated[other] != PhotoReviewDecision.KEEP && updated[other] != PhotoReviewDecision.DEFER
                }
                if (next != null) currentKey = next
            }
        }

        if (ids.size > 1) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                IconAction("이전 영상", Icons.AutoMirrored.Outlined.ArrowBack) {
                    currentKey = ids[(index + ids.size - 1) % ids.size]
                }
                Text("${index + 1} / ${ids.size}개", Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleMedium)
                IconAction("다음 영상", Icons.AutoMirrored.Outlined.ArrowForward) {
                    currentKey = ids[(index + 1) % ids.size]
                }
            }
        }

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val wide = maxWidth >= 720.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
            val play: (Long) -> Unit = { at ->
                previewPosition = at
                previewKey = id
            }
            val poster: @Composable () -> Unit = { VideoPreviewPanel(file, play) }
            val details: @Composable () -> Unit = {
                VideoReviewDetails(file, decision, candidates.isEmpty()) { mark(it) }
                Text("${scope}용량 상위 ${list.size}개 · ${bytesLabel(total)}",
                    style = MaterialTheme.typography.bodyMedium, color = Muted)
                Text("보호 파일·즐겨찾기·남길 사본은 제외했어요. 남김과 보류는 이 기기에 기록돼요.",
                    style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
            val scroll = key(id) { rememberScrollState() }
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (wide) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        Column(Modifier.weight(1f)) { poster() }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) { details() }
                    }
                } else {
                    poster()
                    details()
                }
            }
        }
        val footer = Modifier.fillMaxWidth().padding(vertical = 6.dp).heightIn(min = 52.dp)
        if (candidates.isNotEmpty()) {
            val label = "이동 후보 ${candidates.size}개 확인 · ${bytesLabel(FolderStoragePolicy.sumSizes(candidates))}"
            ActionButton(label, { onReview(candidates) }, footer, filled = true)
        } else if (decision != null) {
            val remaining = ids.firstOrNull { decisions[it] != PhotoReviewDecision.KEEP && decisions[it] != PhotoReviewDecision.DEFER }
            if (remaining == null) ActionButton("오늘은 여기까지", onBack, footer, filled = true)
            else ActionButton("다음 영상 보기", { currentKey = remaining }, footer, filled = true)
        }
        previewKey?.let { list[it] }?.let {
            MediaPreviewDialog(it, onDismiss = { previewKey = null }, onOpen = onOpenMedia, initialPositionMs = previewPosition)
        }
    }
}

@Composable
private fun VideoReviewDetails(
    file: MediaItem, decision: PhotoReviewDecision?, emptySelection: Boolean, mark: (PhotoReviewDecision) -> Unit,
) {
    val duration = if (file.durationMs > 0) durationLabel(file.durationMs) else "길이 미확인"
    val resolution = if (file.width > 0 && file.height > 0) " · ${file.width}×${file.height}" else ""
    val keeping = decision == PhotoReviewDecision.KEEP
    val candidate = decision == PhotoReviewDecision.CANDIDATE
    val deferred = decision == PhotoReviewDecision.DEFER
    val status = when (decision) {
        PhotoReviewDecision.KEEP -> "남김"
        PhotoReviewDecision.DEFER -> "보류"
        PhotoReviewDecision.CANDIDATE -> "이번 후보"
        else -> "미선택"
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(file.displayName, Modifier.semantics { heading(); stateDescription = status },
            style = MaterialTheme.typography.titleLarge)
        Text("$duration · ${bytesLabel(file.sizeBytes)}$resolution", style = MaterialTheme.typography.bodyLarge)
        Text("${storageVolumeLabel(file.volume)} · ${file.relativePath.trim('/').ifBlank { "폴더 미확인" }}",
            style = MaterialTheme.typography.bodyMedium, color = Muted)
    }
    Text(when (decision) {
        PhotoReviewDecision.KEEP -> "이 영상은 남겨요. 정리 후보에서 제외했어요."
        PhotoReviewDecision.DEFER -> "이번 결정을 보류했어요."
        PhotoReviewDecision.CANDIDATE -> "이번 후보에 담았어요. 이동 전 다시 확인해요."
        else -> "후보에 담아도 바로 이동하지 않아요."
    }, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = Muted)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ActionButton(if (keeping) "남김 해제" else "이 영상 남기기", { mark(PhotoReviewDecision.KEEP) },
            Modifier.fillMaxWidth().heightIn(min = 52.dp), filled = emptySelection && decision == null,
            icon = Icons.Outlined.CheckCircleOutline)
        ActionButton(if (candidate) "이번 후보에서 빼기" else "정리 후보에 담기", { mark(PhotoReviewDecision.CANDIDATE) },
            Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics {
                contentDescription = "${file.displayName} 이동 후보"
                stateDescription = if (candidate) "담음, 이번 후보에서 빼기" else "미선택, 정리 후보에 담기"
            }, icon = Icons.Outlined.Inbox)
        ActionButton(if (deferred) "보류 해제" else "보류", { mark(PhotoReviewDecision.DEFER) },
            Modifier.fillMaxWidth(), icon = Icons.Outlined.Schedule)
    }
}

private data class VideoSceneFrame(val scene: VideoPreviewScene, val bitmap: Bitmap)
private data class VideoSceneResult(val frames: List<VideoSceneFrame>, val failed: Boolean)
private val frameReader = Semaphore(1)

@Composable
private fun VideoPreviewPanel(file: MediaItem, play: (Long) -> Unit) {
    val context = LocalContext.current.applicationContext
    val active = rememberPreviewStarted()
    var loaded by remember(file) { mutableStateOf<VideoSceneResult?>(null) }
    LaunchedEffect(file, active) {
        if (!active || loaded != null) return@LaunchedEffect
        delay(120)
        loaded = withContext(Dispatchers.IO) { frameReader.withPermit { readVideoFrames(context, file) } }
    }
    val result = loaded
    val shape = RoundedCornerShape(GalliUiMetrics.cardCorner)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(shape).background(Panel)
            .semantics { contentDescription = "${file.displayName} 영상 재생" }.plainClick { play(0L) },
            contentAlignment = Alignment.Center) {
            MediaThumbnail(file, Modifier.fillMaxSize(), contentScale = ContentScale.Fit, contentDescription = null)
            Box(Modifier.size(56.dp).background(Color.Black.copy(alpha = 0.65f), CircleShape),
                contentAlignment = Alignment.Center) {
                GalliIcon(Icons.Outlined.PlayArrow, null, Modifier.size(36.dp), tint = Color.White)
            }
        }
        if (result == null) {
            Box(Modifier.fillMaxWidth().height(88.dp).background(Panel, shape), contentAlignment = Alignment.Center) {
                Text("장면을 불러오는 중", style = MaterialTheme.typography.bodyMedium, color = Muted)
            }
        } else {
            if (result.frames.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    result.frames.forEach { frame ->
                        val scene = frame.scene
                        val time = durationLabel(scene.positionMs)
                        Column(Modifier.weight(1f).semantics {
                            contentDescription = "${file.displayName}, ${scene.label} $time 시점으로 이동"
                        }.plainClick { play(scene.positionMs) }, horizontalAlignment = Alignment.CenterHorizontally) {
                            Image(frame.bitmap.asImageBitmap(), null,
                                Modifier.fillMaxWidth().height(76.dp).clip(shape).background(Panel),
                                contentScale = ContentScale.Fit)
                            Text(scene.label, style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
            if (result.failed) {
                Text(if (result.frames.isEmpty()) "장면을 불러오지 못했어요." else "일부 장면을 불러오지 못했어요.",
                    style = MaterialTheme.typography.bodyMedium, color = Muted)
                TextAction("영상 재생", { play(0L) }, Modifier.fillMaxWidth())
            }
        }
    }
}

private suspend fun readVideoFrames(context: Context, file: MediaItem): VideoSceneResult {
    val scenes = videoPreviewScenes(file.durationMs)
    val uri = Uri.parse(file.uri)
    val failed = VideoSceneResult(emptyList(), failed = true)
    if (scenes.isEmpty() || uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) return failed
    val frames = mutableListOf<VideoSceneFrame>()
    var missing = false
    try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { input ->
            MediaMetadataRetriever().use { reader ->
                reader.setDataSource(input.fileDescriptor)
                for (scene in scenes) {
                    currentCoroutineContext().ensureActive()
                    val frame = try {
                        reader.getScaledFrameAtTime(scene.positionUs, MediaMetadataRetriever.OPTION_CLOSEST, 256, 144)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: RuntimeException) {
                        null
                    }
                    if (frame == null) missing = true
                    else if (frames.none { it.bitmap.sameAs(frame) }) frames += VideoSceneFrame(scene, frame)
                }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: OutOfMemoryError) {
        missing = true
    } catch (_: Exception) {
        missing = true
    }
    return VideoSceneResult(frames, missing || frames.isEmpty())
}
