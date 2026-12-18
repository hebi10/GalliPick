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

import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

@Composable
internal fun SmartClassificationScreen(
    state: AppUiState, vm: AppViewModel, back: () -> Unit, openMedia: (MediaItem) -> Unit, cart: () -> Unit,
) {
    val overview = rememberStorageOverview(state)
    // The index covers all accessible photos, including those excluded from cleanup.
    val ocr = rememberPhotoOcrSearch(vm.repository.ocrSource, state.items, MediaFilter(), state.ocrScan.phase, "")
    var category by remember { mutableStateOf(SmartCategory.MESSENGER) }
    val scanning = state.ocrScan.phase in setOf(OcrPhase.QUEUED, OcrPhase.RUNNING)
    val revision = if (scanning) -1 else state.ocrEntryCount
    val today = LocalDate.now()
    var groups by remember(overview, revision, state.ocrScan.phase, today) {
        mutableStateOf<Map<SmartCategory, List<MediaItem>>?>(null)
    }
    var failed by remember(overview, revision, state.ocrScan.phase) { mutableStateOf(false) }
    LaunchedEffect(overview, revision, state.ocrScan.phase, today) {
        val eligible = overview?.eligible ?: return@LaunchedEffect
        try {
            groups = withContext(Dispatchers.Default) {
                val result = SmartCategory.entries.associateWith { mutableListOf<MediaItem>() }
                eligible.chunked(100).forEach { batch ->
                    ensureActive()
                    val photos = batch.filter { it.kind == MediaKind.PHOTO }.map { it.uri }
                    val rows = if (photos.isEmpty() || revision == 0) emptyMap()
                        else vm.repository.ocrSource.load(photos).associateBy { it.uri }
                    for (file in batch) smartCategories(file, rows[file.uri], today).forEach {
                        result.getValue(it).add(file)
                    }
                }
                result
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
    }
    val files = remember(groups, category, vm.galleryCart.files) {
        val saved = vm.galleryCart.files.mapTo(hashSetOf()) { it.uri }
        groups?.get(category).orEmpty().filterNot { it.uri in saved }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ToolHeader("스마트 분류", back)
        TextAction("장바구니 ${vm.galleryCart.files.size}개 보기", cart)
        ToolPicker(files, SelectionPolicy.MAX_SELECTION_SIZE - vm.galleryCart.files.size, "담기", openMedia,
            { vm.showMessage("${vm.galleryCart.add(it)}개를 장바구니에 담았습니다.") },
            empty = when {
                failed -> "분류를 읽지 못했습니다. 다시 열어 주세요."
                groups == null -> "분류 확인 중"
                else -> "새로 담을 파일이 없습니다."
            }) {
            item {
                FilterDropdown("분류", category.label, SmartCategory.entries.map {
                    it to "${it.label} · ${groups?.get(it)?.size ?: 0}개"
                }) { category = it }
                Text("정리 가능한 파일만 표시합니다. 글자 분석은 기기에서 진행됩니다. 만료 추정은 원본에서 날짜를 확인하세요.",
                    style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            item {
                if (ocr.failed) Text("글자 분석 내역을 불러오지 못했습니다.", color = Muted)
                PhotoOcrIndexPanel(state, ocr.summary, vm::startOcrIndex, vm::pauseOcrIndex, vm::resumeOcrIndex, {})
            }
        }
    }
}
