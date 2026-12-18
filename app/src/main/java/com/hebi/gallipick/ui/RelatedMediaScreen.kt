package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

import com.hebi.gallipick.data.editedPhotos
import com.hebi.gallipick.data.similarVideos
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

@Composable
internal fun RelatedMediaScreen(state: AppUiState, vm: AppViewModel, back: () -> Unit,
                                openMedia: (MediaItem) -> Unit, cart: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val snapshot = rememberStorageOverview(state)
    val eligible = remember(snapshot) { snapshot?.eligible?.mapTo(hashSetOf()) { it.uri }.orEmpty() }
    val videos = remember(state.items) {
        state.items.filter { !it.isTrashed && it.kind == MediaKind.VIDEO && it.durationMs > 0 }.sortedBy { it.durationMs }
    }
    var photos by remember { mutableStateOf(false) }
    var offset by remember(videos) { mutableIntStateOf(0) }
    var run by remember(videos, offset, photos) { mutableStateOf(false) }
    val phase = state.photoAnalysis.phase
    val revision = if (photos) phase else null
    var pairs by remember(state.items, photos, run, revision, offset) { mutableStateOf<List<Pair<MediaItem, MediaItem>>?>(null) }
    var status by remember(state.items, photos, run, revision, offset) { mutableStateOf("") }
    val end = minOf(videos.size, offset + 60)
    LaunchedEffect(state.items, photos, run, revision, offset) {
        try {
            if (photos && phase == PhotoAnalysisPhase.COMPLETE) {
                status = "편집 흔적과 사진 유사도를 확인하고 있습니다."
                pairs = withContext(Dispatchers.Default) { editedPhotos(state.items, vm.repository.photoHashes.first()) }
            } else if (!photos && run) {
                status = "영상 비교 준비 중"
                pairs = withContext(Dispatchers.IO) {
                    similarVideos(context, videos.subList(offset, end)) { n ->
                        withContext(Dispatchers.Main) { status = "영상 확인 중 · $n / ${end - offset}" }
                    }
                }
            } else return@LaunchedEffect
            status = "비교 후보 ${pairs?.size ?: 0}쌍"
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { status = "분석하지 못했습니다. 파일 접근 권한을 확인해 주세요." }
    }
    val added = remember(vm.galleryCart.files) { vm.galleryCart.files.mapTo(hashSetOf()) { it.uri } }
    var preview by remember { mutableStateOf<MediaItem?>(null) }
    var expanded by remember(pairs) { mutableIntStateOf(-1) }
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
                            TextAction("사진 분석 일시정지 · ${state.photoAnalysis.completed} / ${state.photoAnalysis.total}", vm::pausePhotoAnalysis)
                        PhotoAnalysisPhase.PAUSED -> TextAction("분석 이어서 하기", vm::resumePhotoAnalysis)
                        else -> TextAction(if (phase == PhotoAnalysisPhase.COMPLETE) "사진 다시 분석" else "사진 분석 시작", vm::startPhotoAnalysis)
                    }
                } else if (videos.size < 2) Text("비교하려면 재생 길이를 읽을 수 있는 영상이 두 개 이상 필요합니다.")
                else {
                    Text("재생 길이순 ${offset + 1}~${end}번째 / ${videos.size}개 · 이 구간에서만 여러 장면을 비교해 최대 150쌍을 표시합니다.")
                    Row {
                        if (offset > 0) TextAction("이전 구간", { offset = (offset - 55).coerceAtLeast(0) })
                        TextAction(if (!run) "영상 분석 시작" else if (pairs == null) "중지" else "결과 닫기", { run = !run })
                        if (end < videos.size) TextAction("다음 구간", { offset += 55 })
                    }
                }
                Text(status)
                Text("서로 다른 파일일 수 있습니다. 내용을 확인한 후 직접 선택해 주세요.", color = Muted)
            }
            val results = pairs.orEmpty()
            items(results.size) { i ->
                val (first, second) = results[i]
                fun canSelect(file: MediaItem): Boolean = file.uri in eligible &&
                    (file.uri in added || (added.size < SelectionPolicy.MAX_SELECTION_SIZE && results.none { (a, b) ->
                        (a.uri == file.uri && b.uri in added) || (b.uri == file.uri && a.uri in added)
                    }))
                fun toggle(file: MediaItem) {
                    if (file.uri in added) vm.galleryCart.remove(file)
                    else if (canSelect(file)) vm.galleryCart.add(listOf(file))
                }
                Column {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (file in listOf(first, second)) {
                            Column(Modifier.weight(1f)) {
                                MediaThumbnail(file, Modifier.fillMaxWidth().height(125.dp).plainClick { preview = file })
                                Text(file.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(bytesLabel(file.sizeBytes))
                                val saved = file.uri in added
                                ActionButton(if (saved) "빼기" else if (file.uri !in eligible) "검토 제외" else "담기",
                                    { toggle(file) }, enabled = saved || canSelect(file))
                            }
                        }
                    }
                    if (photos) {
                        TextAction(if (expanded == i) "비교 닫기" else "확대 비교", { expanded = if (expanded == i) -1 else i })
                        if (expanded == i) key(first.uri, second.uri) {
                            ABPhotoComparison(first, second, added, ::canSelect, ::toggle, openMedia,
                                Modifier.fillMaxWidth(), previewMaxHeight = 300.dp)
                        }
                    }
                }
            }
        }
    }
    preview?.let { MediaPreviewDialog(it, { preview = null }, openMedia) }
}
