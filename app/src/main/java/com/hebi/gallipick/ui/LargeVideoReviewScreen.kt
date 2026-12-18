package com.hebi.gallipick.ui

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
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
) {
    val context = LocalContext.current.applicationContext
    val availability = state.catalogAvailability
    val loadingMessage = "큰 동영상을 확인하고 있습니다."

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction("정리로 돌아가기", Icons.AutoMirrored.Outlined.ArrowBack, onClick = onBack)
            Text("큰 동영상 빠른 검토", style = MaterialTheme.typography.titleLarge)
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
                            VideoReviewLoad.Ready(largestReviewVideos(state).associateBy(::videoReviewKey))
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
        val decisions = notes.orEmpty()
        val candidates = list.filterKeys { decisions[it] == PhotoReviewDecision.CANDIDATE }.values.toList()
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(vertical = 8.dp)) {
            item {
                val scope = if (state.access == MediaAccess.PARTIAL) "허용한 항목 중 " else ""
                val total = FolderStoragePolicy.sumSizes(list.values.toList())
                Text("${scope}용량 상위 ${list.size}개 · ${bytesLabel(total)}", style = MaterialTheme.typography.titleMedium)
                Text("보호 파일·즐겨찾기·남길 사본은 제외했습니다. 검토 기록은 기기에 저장되며 같은 선택을 다시 누르면 해제됩니다.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            items(list.keys.toList(), key = { it }) { id ->
                VideoReviewCard(list.getValue(id), decisions[id], { previewKey = id }) { choice ->
                    notes = updateVideoReviewNote(context, notes.orEmpty(), id, choice)
                }
            }
        }
        val label = if (candidates.isEmpty()) "이동 후보를 지정해 주세요"
            else "이동 후보 ${candidates.size}개 확인 · ${bytesLabel(FolderStoragePolicy.sumSizes(candidates))}"
        ActionButton(label, { onReview(candidates) }, Modifier.fillMaxWidth().padding(vertical = 6.dp),
            filled = true, enabled = candidates.isNotEmpty())
        previewKey?.let { list[it] }?.let { MediaPreviewDialog(it, onDismiss = { previewKey = null }, onOpen = onOpenMedia) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VideoReviewCard(
    file: MediaItem, decision: PhotoReviewDecision?, play: () -> Unit, mark: (PhotoReviewDecision) -> Unit,
) {
    GalliCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(file.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val resolution = if (file.width > 0 && file.height > 0) "${file.width}×${file.height}" else "해상도 미확인"
                val duration = if (file.durationMs > 0) durationLabel(file.durationMs) else "길이 미확인"
                Text("${bytesLabel(file.sizeBytes)} · $duration · $resolution", style = MaterialTheme.typography.bodyMedium)
                Text("${storageVolumeLabel(file.volume)} · ${file.relativePath.ifBlank { "폴더 미확인" }}",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            TextAction("재생", play, Modifier.semantics { contentDescription = "${file.displayName} 재생" })
        }
        VideoFrameStrip(file, play)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((choice, label) in videoChoices) {
                FilterChip(selected = decision == choice, onClick = { mark(choice) },
                    modifier = Modifier.semantics { contentDescription = "${file.displayName} $label" },
                    label = { Text(label) })
            }
        }
    }
}

private val videoChoices = listOf(
    PhotoReviewDecision.KEEP to "남김", PhotoReviewDecision.DEFER to "보류", PhotoReviewDecision.CANDIDATE to "이동 후보",
)
private val frameLabels = listOf("시작", "중간", "끝")
private val frameReader = Semaphore(1)

@Composable
private fun VideoFrameStrip(file: MediaItem, play: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val active = rememberPreviewStarted()
    var frames by remember(file) { mutableStateOf<List<Bitmap?>?>(null) }
    LaunchedEffect(file, active) {
        if (!active || frames != null) return@LaunchedEffect
        delay(120) // Skip cards that scroll right past the viewport.
        frames = withContext(Dispatchers.IO) { frameReader.withPermit { readVideoFrames(context, file) } }
    }
    val loaded = frames
    if (loaded != null && loaded.none { it != null }) {
        TextAction("구간 미리보기 없음 · 원본 재생", play, Modifier.fillMaxWidth())
    } else {
        Row(Modifier.fillMaxWidth().plainClick(action = play), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            frameLabels.forEachIndexed { index, label ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.fillMaxWidth().height(78.dp).background(Panel), contentAlignment = Alignment.Center) {
                        val frame = loaded?.getOrNull(index)
                        if (frame != null) Image(frame.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        else Text(if (loaded == null) "확인 중" else "없음", style = MaterialTheme.typography.labelSmall)
                    }
                    Text(label, style = MaterialTheme.typography.labelSmall, color = Muted)
                }
            }
        }
    }
}

private suspend fun readVideoFrames(context: Context, file: MediaItem): List<Bitmap?> {
    val times = videoPreviewTimesUs(file.durationMs)
    val uri = Uri.parse(file.uri)
    if (times.isEmpty() || uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY) return emptyList()
    return try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { input ->
            MediaMetadataRetriever().use { reader ->
                reader.setDataSource(input.fileDescriptor)
                times.map { position ->
                    currentCoroutineContext().ensureActive()
                    reader.getScaledFrameAtTime(position, MediaMetadataRetriever.OPTION_CLOSEST, 256, 144)
                }
            }
        }.orEmpty()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: OutOfMemoryError) {
        emptyList()
    } catch (_: Exception) {
        emptyList()
    }
}
