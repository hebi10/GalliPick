package com.hebi.gallipick.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.domain.*
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun SmartClassificationScreen(
    state: AppUiState, vm: AppViewModel, back: () -> Unit, openMedia: (MediaItem) -> Unit, cart: () -> Unit,
    overview: StorageOverview,
    onFindAll: ((SmartCategory, MediaFilter) -> Unit)? = null,
) {
    if (state.catalogAvailability != MediaCatalogAvailability.READY) return
    val source = vm.repository.ocrSource
    // Worker scope is the accessible catalog, independent of the visible period and type.
    var summaryAttempt by remember { mutableIntStateOf(0) }
    val ocr = key(summaryAttempt) {
        rememberPhotoOcrSearch(source, state.items, MediaFilter(), state.ocrScan.phase, "")
    }
    SmartClassificationResults(
        state, overview, source, vm.galleryCart, { vm.ui.value }, openMedia, vm::showMessage,
        onFindAll = onFindAll, back = back, cart = cart,
    ) {
        if (ocr.failed) {
            Text("글자 분석 내역을 불러오지 못했습니다.", color = Muted)
            TextAction("분석 내역 다시 불러오기", { summaryAttempt++ })
        } else if (ocr.pending) {
            Text("글자 분석 내역을 확인하고 있어요.", color = Muted)
        } else {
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
    onFindAll: ((SmartCategory, MediaFilter) -> Unit)? = null,
    back: (() -> Unit)? = null,
    cart: (() -> Unit)? = null,
    ocrPanel: @Composable () -> Unit,
) {
    if (state.catalogAvailability != MediaCatalogAvailability.READY) return
    var category by rememberSaveable {
        mutableStateOf<SmartCategory?>(if (onFindAll == null) SmartCategory.MESSENGER else null)
    }
    var period by rememberSaveable { mutableStateOf(SmartPeriod.ALL) }
    var type by rememberSaveable { mutableStateOf(SmartType.ALL) }
    val list = rememberLazyListState()
    val today = LocalDate.now()
    val zone = ZoneId.systemDefault()
    val filter = remember(today, zone, period, type) { smartScopeFilter(period, type, today, zone) }
    val scanning = state.ocrScan.phase in setOf(OcrPhase.QUEUED, OcrPhase.RUNNING)
    val revision = if (scanning) -1 else state.ocrEntryCount
    var attempt by remember { mutableIntStateOf(0) }
    val request = remember(state.access, state.items, state.protectedFolders, overview, source, revision,
        state.ocrScan.phase, today, filter, attempt) { Any() }
    var groups by remember(request) { mutableStateOf<SmartScopeResult?>(null) }
    var failed by remember(request) { mutableStateOf(false) }
    LaunchedEffect(request) {
        try {
            groups = withContext(Dispatchers.Default) {
                classifySmartScope(
                    state.items, overview.eligible, filter, today, if (revision == 0) null else source.load,
                ) { file -> file.hasFolderProtection(state.protectedFolders) }
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { failed = true }
    }

    fun current(): Boolean {
        val now = latest()
        val valid = state.hasCurrentCatalog(now) && now.duplicateKeepers == state.duplicateKeepers &&
            now.reviewEntries == state.reviewEntries && now.similarGroups == state.similarGroups &&
            now.burstGroups == state.burstGroups && now.duplicates == state.duplicates &&
            now.ocrScan.phase == state.ocrScan.phase && (scanning || now.ocrEntryCount == state.ocrEntryCount)
        if (!valid) showMessage("파일이나 보호 설정이 바뀌었어요. 목록을 다시 확인해 주세요.")
        return valid
    }
    val selected = category
    val result = groups
    val detail = selected != null && onFindAll != null
    val close: () -> Unit = { if (detail) category = null else back?.invoke() }
    BackHandler(enabled = detail, onBack = close)
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        if (back != null) ToolHeader("생활 자료 분류", close,
            if (detail) "생활 자료 목록으로 돌아가기" else "정리로 돌아가기")
        if (result == null) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
        } else if (selected == null) {
            SmartScopeOverview(
                result = result, period = period, type = type, phase = state.ocrScan.phase, list = list,
                onPeriod = { period = it; list.requestScrollToItem(0) },
                onType = { type = it; list.requestScrollToItem(0) },
                onSelect = { category = it },
                onFind = { choice -> if (current()) onFindAll?.invoke(choice, choice.searchFilter(filter)) },
                cartCount = galleryCart.files.size, cart = cart, ocrPanel = ocrPanel,
            )
        } else {
            val matches = result.groups.getValue(selected)
            val files = remember(matches, galleryCart.files) {
                val saved = galleryCart.files.mapTo(hashSetOf()) { it.uri }
                matches.eligible.filterNot { it.uri in saved }
            }
            val emptyText = when {
                matches.eligible.isNotEmpty() -> "새로 담을 파일이 없습니다."
                matches.total > 0 -> "이 분류의 파일은 보호·보존 설정에 따라 정리에서 제외돼요."
                selected.requiresOcr && scanning -> "글자를 읽는 중이에요. 완료한 뒤 다시 확인해 주세요."
                selected.requiresOcr && result.summary.failures > 0 -> "읽지 못한 사진이 있어요. 다시 시도해 주세요."
                selected.requiresOcr && result.summary.pendingCount > 0 -> "아직 글자를 읽지 않은 사진이 있어요."
                selected.requiresOcr && result.summary.total == 0 -> "이 범위에 글자를 읽을 수 있는 사진이 없어요."
                onFindAll != null -> "이 범위에서 찾지 못했어요."
                else -> "새로 담을 파일이 없습니다."
            }
            key(selected, period, type) {
                ToolPicker(files, SelectionPolicy.MAX_SELECTION_SIZE - galleryCart.files.size, "담기",
                    { if (current()) openMedia(it) },
                    { chosen ->
                        if (current() && chosen.all { it in files }) {
                            showMessage("${galleryCart.add(chosen)}개를 이번 후보에 담았습니다.")
                        }
                    }, empty = emptyText) {
                    item {
                        FilterDropdown("분류", selected.label, SmartCategory.entries.map {
                            it to "${it.label} · ${result.groups.getValue(it).eligible.size}개"
                        }) { category = it }
                    }
                    if (onFindAll != null) item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("${period.label} · ${type.label}", color = Muted)
                            SmartCountSummary(selected, matches)
                            ActionButton("파일에서 모두 찾기", {
                                if (current()) onFindAll(selected, selected.searchFilter(filter))
                            }, Modifier.fillMaxWidth(), icon = Icons.Outlined.Search)
                            if (cart != null && galleryCart.files.isNotEmpty()) {
                                TextAction("이번에 담은 파일 ${galleryCart.files.size}개 보기", cart)
                            }
                        }
                    }
                    if (selected == SmartCategory.COUPON || selected == SmartCategory.EXPIRED ||
                        selected == SmartCategory.RESERVATION) item {
                        Text("날짜 확인 필요 · 추정 날짜와 실제 사용 가능 여부는 원본에서 확인해 주세요.",
                            style = MaterialTheme.typography.bodyMedium, color = Muted)
                    }
                    if (selected.requiresOcr && (result.summary.pendingCount > 0 ||
                        result.summary.failures > 0 || scanning || state.ocrScan.phase == OcrPhase.FAILED)) {
                        item { ocrPanel() }
                    }
                }
            }
        }
    }
}

internal val SmartCategory.shortTitle: String
    get() = when (this) {
        SmartCategory.PAYMENT -> "영수증"
        SmartCategory.COUPON -> "쿠폰"
        SmartCategory.DELIVERY -> "배송"
        SmartCategory.EXPIRED -> "쿠폰 날짜 확인 필요"
        else -> label
    }

@Composable
private fun SmartCountSummary(category: SmartCategory, matches: SmartMatches) {
    val unit = if (category == SmartCategory.MESSENGER) "개" else "장"
    Text("정리 가능 ${matches.eligible.size}$unit · 파일에서 ${matches.total}$unit",
        style = MaterialTheme.typography.titleMedium)
    if (matches.protectedCount > 0) {
        Text("보호한 파일 ${matches.protectedCount}$unit 포함 · 보호한 파일은 정리 후보에서 제외해요.",
            style = MaterialTheme.typography.bodyMedium, color = GalliTone.Safe.colors.accent)
    }
    val retained = matches.total - matches.protectedCount - matches.eligible.size
    if (retained > 0) {
        Text("즐겨찾기 등 정리에서 제외한 파일 ${retained}${unit}도 검색 결과에 포함돼요.",
            style = MaterialTheme.typography.bodySmall, color = Muted)
    }
}

@Composable
private fun SmartScopeOverview(
    result: SmartScopeResult,
    period: SmartPeriod,
    type: SmartType,
    phase: OcrPhase,
    list: LazyListState,
    onPeriod: (SmartPeriod) -> Unit,
    onType: (SmartType) -> Unit,
    onSelect: (SmartCategory) -> Unit,
    onFind: (SmartCategory) -> Unit,
    cartCount: Int,
    cart: (() -> Unit)?,
    ocrPanel: @Composable () -> Unit,
) {
    val summary = result.summary
    val choices = listOf(SmartCategory.PAYMENT, SmartCategory.RESERVATION, SmartCategory.COUPON,
        SmartCategory.DELIVERY, SmartCategory.EXPIRED, SmartCategory.SCREENSHOT, SmartCategory.MESSENGER)
    val searchable = choices.filter { result.groups.getValue(it).total > 0 }
    var choosing by remember(result) { mutableStateOf(false) }
    val showPanelFirst = (summary.indexed == 0 && summary.total > 0) || phase == OcrPhase.FAILED ||
        phase == OcrPhase.RUNNING || phase == OcrPhase.QUEUED || phase == OcrPhase.PAUSED
    LazyColumn(Modifier.fillMaxSize(), state = list, verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 12.dp)) {
        item("scope") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${period.label} ${type.label}", style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() })
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val controls: @Composable (Modifier) -> Unit = { modifier ->
                        Column(modifier) {
                            FilterDropdown("기간", period.label, SmartPeriod.entries.map { it to it.label }, onPeriod)
                        }
                        Column(modifier) {
                            FilterDropdown("유형", type.label, SmartType.entries.map { it to it.label }, onType)
                        }
                    }
                    if (maxWidth < 300.dp * LocalDensity.current.fontScale) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { controls(Modifier.fillMaxWidth()) }
                    } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        controls(Modifier.weight(1f))
                    }
                }
                val message = when {
                    summary.total == 0 -> "이 범위에 글자를 읽을 수 있는 사진이 없어요."
                    phase == OcrPhase.FAILED -> "글자 읽기를 마치지 못했어요. 읽은 사진만 분류했어요."
                    phase == OcrPhase.RUNNING || phase == OcrPhase.QUEUED -> "읽는 중에는 이전 분석 결과를 보여 드려요."
                    summary.failures > 0 -> "${summary.indexed}장 분석 · ${summary.failures}장의 글자를 읽지 못했어요."
                    summary.indexed == 0 -> "영수증과 예약 자료는 사진 속 글자를 읽은 뒤에 찾을 수 있어요."
                    summary.pendingCount > 0 -> "${summary.indexed}장 분석 · 미분석 ${summary.pendingCount}장"
                    else -> "기기에서 글자 분석 완료 · ${summary.indexed}장"
                }
                Text(message, style = MaterialTheme.typography.bodyMedium, color = Muted)
                if (cart != null && cartCount > 0) TextAction("이번에 담은 파일 ${cartCount}개 보기", cart)
            }
        }
        if (showPanelFirst) item("index") { ocrPanel() }
        items(choices, key = { it.name }) { category ->
            val matches = result.groups.getValue(category)
            val icon = when (category) {
                SmartCategory.PAYMENT -> Icons.Outlined.ReceiptLong
                SmartCategory.RESERVATION -> Icons.Outlined.ConfirmationNumber
                SmartCategory.COUPON -> Icons.Outlined.LocalOffer
                SmartCategory.DELIVERY -> Icons.Outlined.LocalShipping
                SmartCategory.EXPIRED -> Icons.Outlined.Event
                SmartCategory.SCREENSHOT -> Icons.Outlined.Screenshot
                SmartCategory.MESSENGER -> Icons.Outlined.Forum
            }
            val status = when {
                category.requiresOcr && summary.indexed == 0 && summary.failures > 0 -> "읽기 실패"
                category.requiresOcr && summary.indexed == 0 && summary.pendingCount > 0 -> "미분석"
                category.requiresOcr && summary.total == 0 -> "분석 대상 없음"
                matches.total != matches.eligible.size -> {
                    val unit = if (category == SmartCategory.MESSENGER) "개" else "장"
                    "정리 ${matches.eligible.size}$unit · 검색 ${matches.total}$unit"
                }
                category == SmartCategory.MESSENGER -> "${matches.eligible.size}개"
                else -> "${matches.eligible.size}장"
            }
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).semantics { role = Role.Button }
                .plainClick { onSelect(category) }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GalliIcon(icon, null, Modifier.size(24.dp), Primary)
                val explain = matches.total != matches.eligible.size
                Column(Modifier.weight(1f)) {
                    Text(category.shortTitle, style = MaterialTheme.typography.titleMedium)
                    if (explain) Text(status, color = Muted, style = MaterialTheme.typography.bodyMedium)
                }
                if (!explain) Text(status, color = Muted, style = MaterialTheme.typography.bodyMedium)
                GalliIcon(Icons.Outlined.ChevronRight, null, Modifier.size(20.dp))
            }
        }
        item("excluded") {
            Row(Modifier.fillMaxWidth().background(GalliTone.Safe.colors.container,
                RoundedCornerShape(GalliUiMetrics.cardCorner)).padding(12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GalliIcon(Icons.Outlined.Shield, null, Modifier.size(24.dp), GalliTone.Safe.colors.accent)
                Text("보호한 파일은 후보에서 제외해요.", color = GalliTone.Safe.colors.onContainer,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        item("find") {
            if (searchable.isNotEmpty()) {
                ActionButton("파일에서 모두 찾기", {
                    if (searchable.size == 1) onFind(searchable.single()) else choosing = true
                }, Modifier.fillMaxWidth(), icon = Icons.Outlined.Search)
            } else if (summary.indexed == summary.total) {
                Text("이 범위에서 찾지 못했어요.", style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (!showPanelFirst && (summary.pendingCount > 0 || summary.failures > 0 || summary.total == 0 ||
            period != SmartPeriod.ALL || type != SmartType.ALL)) {
            item("index") { ocrPanel() }
        }
    }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("파일에서 찾을 분류") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("${period.label} · ${type.label} · 보호한 파일 포함", color = Muted)
                    searchable.forEach { choice ->
                        val count = result.groups.getValue(choice).total
                        TextAction("${choice.shortTitle} · ${count}개", {
                            choosing = false
                            onFind(choice)
                        }, Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = { TextAction("닫기", { choosing = false }) },
        )
    }
}
