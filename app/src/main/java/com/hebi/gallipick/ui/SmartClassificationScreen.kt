package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.domain.*
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun SmartClassificationScreen(
    state: AppUiState, vm: AppViewModel, back: () -> Unit, openMedia: (MediaItem) -> Unit, cart: () -> Unit,
    overview: StorageOverview,
) {
    if (state.catalogAvailability != MediaCatalogAvailability.READY) return
    val source = vm.repository.ocrSource
    // Keep the OCR summary separate so retrying classification never restarts an index scan.
    var summaryAttempt by remember { mutableIntStateOf(0) }
    val ocr = key(summaryAttempt) {
        rememberPhotoOcrSearch(source, state.items, MediaFilter(), state.ocrScan.phase, "")
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ToolHeader("스마트 분류", back)
        TextAction("장바구니 ${vm.galleryCart.files.size}개 보기", cart)
        SmartClassificationResults(state, overview, source, vm.galleryCart, { vm.ui.value }, openMedia, vm::showMessage) {
            if (ocr.failed) {
                Text("글자 분석 내역을 불러오지 못했습니다.", color = Muted)
                TextAction("분석 내역 다시 불러오기", { summaryAttempt++ })
            }
            PhotoOcrIndexPanel(state, ocr.summary, vm::startOcrIndex, vm::pauseOcrIndex, vm::resumeOcrIndex, {})
        }
    }
}

internal fun AppUiState.hasCurrentCatalog(latest: AppUiState): Boolean =
    latest.catalogAvailability == MediaCatalogAvailability.READY && latest.access == access &&
        latest.items == items && latest.protectedFolders == protectedFolders

@Composable
internal fun SmartClassificationResults(
    state: AppUiState, overview: StorageOverview, source: PhotoOcrSource, galleryCart: GalleryCart,
    latest: () -> AppUiState, openMedia: (MediaItem) -> Unit, showMessage: (String) -> Unit,
    ocrPanel: @Composable () -> Unit,
) {
    if (state.catalogAvailability != MediaCatalogAvailability.READY) return
    var category by remember { mutableStateOf(SmartCategory.MESSENGER) }
    val scanning = state.ocrScan.phase in setOf(OcrPhase.QUEUED, OcrPhase.RUNNING)
    val revision = if (scanning) -1 else state.ocrEntryCount
    val today = LocalDate.now()
    var attempt by remember { mutableIntStateOf(0) }
    val request = remember(state.access, state.items, overview, source, revision, state.ocrScan.phase, today, attempt) { Any() }
    var groups by remember(request) { mutableStateOf<Map<SmartCategory, List<MediaItem>>?>(null) }
    var failed by remember(request) { mutableStateOf(false) }
    LaunchedEffect(request) {
        try {
            groups = withContext(Dispatchers.Default) {
                val result = SmartCategory.entries.associateWith { mutableListOf<MediaItem>() }
                overview.eligible.chunked(100).forEach { batch ->
                    ensureActive()
                    val photos = batch.filter { it.kind == MediaKind.PHOTO }.map { it.uri }
                    val rows = if (photos.isEmpty() || revision == 0) emptyMap()
                        else source.load(photos).associateBy { it.uri }
                    for (file in batch) smartCategories(file, rows[file.uri], today).forEach {
                        result.getValue(it).add(file)
                    }
                }
                result
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
    }
    val result = groups
    if (result == null) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (failed) {
                Text("파일을 분류하지 못했습니다.")
                ActionButton("분류 다시 계산", {
                    if (failed) {
                        failed = false
                        attempt++
                    }
                }, Modifier.fillMaxWidth(), filled = true)
            } else Text("분류 확인 중", color = Muted)
            ocrPanel()
        }
        return
    }
    val files = remember(result, category, galleryCart.files) {
        val saved = galleryCart.files.mapTo(hashSetOf()) { it.uri }
        result.getValue(category).filterNot { it.uri in saved }
    }
    ToolPicker(files, SelectionPolicy.MAX_SELECTION_SIZE - galleryCart.files.size, "담기",
        { if (state.hasCurrentCatalog(latest())) openMedia(it) },
        { selected ->
            if (state.hasCurrentCatalog(latest())) {
                showMessage("${galleryCart.add(selected)}개를 장바구니에 담았습니다.")
            }
        }, empty = "새로 담을 파일이 없습니다.") {
        item {
            FilterDropdown("분류", category.label, SmartCategory.entries.map {
                it to "${it.label} · ${result.getValue(it).size}개"
            }) { category = it }
            Text("정리 가능한 파일만 표시합니다. 글자 분석은 기기에서 진행됩니다. 만료 추정은 원본에서 날짜를 확인하세요.",
                style = MaterialTheme.typography.bodySmall, color = Muted)
        }
        item { ocrPanel() }
    }
}
