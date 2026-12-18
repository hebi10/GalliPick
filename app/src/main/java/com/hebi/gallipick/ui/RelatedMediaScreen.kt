package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.data.editedPhotos
import com.hebi.gallipick.data.similarVideos
import com.hebi.gallipick.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

@Composable
internal fun RelatedMediaScreen(
    state: AppUiState, vm: AppViewModel, back: () -> Unit, openMedia: (MediaItem) -> Unit, cart: () -> Unit,
    overview: StorageOverview,
) {
    val context = LocalContext.current.applicationContext
    RelatedMediaContent(state, overview, vm.galleryCart, { vm.ui.value }, back, openMedia, cart,
        vm::startPhotoAnalysis, vm::pausePhotoAnalysis, vm::resumePhotoAnalysis,
        comparePhotos = { editedPhotos(it, vm.repository.photoHashes.first()) },
        compareVideos = { batch, progress -> similarVideos(context, batch, progress) })
}

@Composable
internal fun RelatedMediaContent(
    state: AppUiState, overview: StorageOverview, galleryCart: GalleryCart, latest: () -> AppUiState,
    back: () -> Unit, openMedia: (MediaItem) -> Unit, cart: () -> Unit,
    start: () -> Unit, pause: () -> Unit, resume: () -> Unit,
    comparePhotos: suspend (List<MediaItem>) -> List<Pair<MediaItem, MediaItem>>,
    compareVideos: suspend (List<MediaItem>, suspend (Int) -> Unit) -> List<Pair<MediaItem, MediaItem>>,
) {
    if (state.catalogAvailability != MediaCatalogAvailability.READY) return
    val eligible = remember(overview) { overview.eligible.toHashSet() }
    val videos = remember(state.items) {
        state.items.filter { !it.isTrashed && it.kind == MediaKind.VIDEO && it.durationMs > 0 }.sortedBy { it.durationMs }
    }
    var photos by remember { mutableStateOf(false) }
    var offset by remember(videos) { mutableIntStateOf(0) }
    var run by remember(state.access, state.items, offset, photos) { mutableStateOf(false) }
    val phase = state.photoAnalysis.phase
    val revision = if (photos) phase else null
    var attempt by remember { mutableIntStateOf(0) }
    val request = remember(state.access, state.items, photos, run, revision, offset, attempt) { Any() }
    var pairs by remember(request) { mutableStateOf<List<Pair<MediaItem, MediaItem>>?>(null) }
    var failed by remember(request) { mutableStateOf(false) }
    var progress by remember(request) { mutableIntStateOf(0) }
    val end = minOf(videos.size, offset + 60)
    LaunchedEffect(request) {
        try {
            pairs = when {
                photos && phase == PhotoAnalysisPhase.COMPLETE ->
                    withContext(Dispatchers.Default) { comparePhotos(state.items) }
                !photos && run -> withContext(Dispatchers.IO) {
                    compareVideos(videos.subList(offset, end)) { n ->
                        withContext(Dispatchers.Main) { progress = n }
                    }
                }
                else -> return@LaunchedEffect
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
    }
    val added = remember(galleryCart.files) { galleryCart.files.mapTo(hashSetOf()) { it.uri } }
    var preview by remember(request) { mutableStateOf<MediaItem?>(null) }
    var expanded by remember(request) { mutableIntStateOf(-1) }
    val openCurrent: (MediaItem) -> Unit = { if (state.hasCurrentCatalog(latest())) openMedia(it) }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ToolHeader("유사 영상·편집 사진", back)
        Row {
            ActionButton("유사 영상", { photos = false }, Modifier.weight(1f), filled = !photos)
            ActionButton("편집 전후 사진", { photos = true }, Modifier.weight(1f), filled = photos)
        }
        TextAction("장바구니 ${added.size}개 보기", cart)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                if (photos) {
                    Text("편집 표시가 있는 파일명과 사진 특징을 비교합니다. 왼쪽은 원본 추정, 오른쪽은 편집본 추정입니다. 최대 300쌍을 표시합니다.")
                    when (phase) {
                        PhotoAnalysisPhase.RUNNING, PhotoAnalysisPhase.QUEUED ->
                            TextAction("사진 분석 일시정지 · ${state.photoAnalysis.completed} / ${state.photoAnalysis.total}", pause)
                        PhotoAnalysisPhase.PAUSED -> TextAction("분석 이어서 하기", resume)
                        PhotoAnalysisPhase.FAILED -> {
                            Text("사진 분석을 마치지 못했습니다.")
                            TextAction("사진 분석 다시 시도", start)
                        }
                        PhotoAnalysisPhase.IDLE -> TextAction("사진 분석 시작", start)
                        PhotoAnalysisPhase.COMPLETE -> if (pairs != null) TextAction("사진 다시 분석", start)
                    }
                } else if (videos.size < 2) Text("비교하려면 재생 길이를 읽을 수 있는 영상이 두 개 이상 필요합니다.")
                else {
                    Text("재생 길이순 ${offset + 1}~${end}번째 / ${videos.size}개 · 이 구간에서만 여러 장면을 비교해 최대 150쌍을 표시합니다.")
                    Row {
                        if (offset > 0) TextAction("이전 구간", { offset = (offset - 55).coerceAtLeast(0) })
                        if (!failed) TextAction(if (!run) "영상 분석 시작" else if (pairs == null) "중지" else "결과 닫기", { run = !run })
                        if (end < videos.size) TextAction("다음 구간", { offset += 55 })
                    }
                }
                when {
                    failed -> {
                        Text(if (photos) "편집 전후 사진을 비교하지 못했습니다." else "이 구간의 영상을 비교하지 못했습니다.")
                        ActionButton(if (photos) "사진 비교 다시 시도" else "영상 비교 다시 시도", {
                            if (failed) {
                                failed = false
                                attempt++
                            }
                        }, Modifier.fillMaxWidth(), filled = true)
                    }
                    pairs != null -> Text("비교 후보 ${pairs?.size}쌍")
                    photos && phase == PhotoAnalysisPhase.COMPLETE -> Text("편집 흔적과 사진 유사도를 확인하고 있습니다.")
                    run -> Text(if (progress == 0) "영상 비교 준비 중" else "영상 확인 중 · $progress / ${end - offset}")
                }
                Text("서로 다른 파일일 수 있습니다. 내용을 확인한 후 직접 선택해 주세요.", color = Muted)
            }
            val results = pairs.orEmpty()
            items(results.size) { i ->
                val (first, second) = results[i]
                fun canSelect(file: MediaItem): Boolean = file in eligible &&
                    (file.uri in added || (added.size < SelectionPolicy.MAX_SELECTION_SIZE && results.none { (a, b) ->
                        (a.uri == file.uri && b.uri in added) || (b.uri == file.uri && a.uri in added)
                    }))
                fun toggle(file: MediaItem) {
                    if (!state.hasCurrentCatalog(latest())) return
                    if (file.uri in added) galleryCart.remove(file)
                    else if (canSelect(file)) galleryCart.add(listOf(file))
                }
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (file in listOf(first, second)) {
                            Column(Modifier.weight(1f)) {
                                MediaThumbnail(file, Modifier.fillMaxWidth().height(125.dp).plainClick {
                                    if (state.hasCurrentCatalog(latest())) preview = file
                                })
                                Text(file.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(bytesLabel(file.sizeBytes))
                                val saved = file.uri in added
                                ActionButton(if (saved) "빼기" else if (file !in eligible) "검토 제외" else "담기",
                                    { toggle(file) }, enabled = saved || canSelect(file))
                            }
                        }
                    }
                    if (photos) {
                        TextAction(if (expanded == i) "비교 닫기" else "확대 비교", { expanded = if (expanded == i) -1 else i })
                        if (expanded == i) key(first, second) {
                            ABPhotoComparison(first, second, added, ::canSelect, ::toggle, openCurrent,
                                Modifier.fillMaxWidth(), previewMaxHeight = 300.dp)
                        }
                    }
                }
            }
        }
    }
    preview?.let { MediaPreviewDialog(it, { preview = null }, openCurrent) }
}
