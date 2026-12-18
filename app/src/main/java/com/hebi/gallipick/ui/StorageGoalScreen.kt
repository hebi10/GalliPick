package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class OverviewResult<T>(
    val value: T? = null,
    val failed: Boolean = false,
    val retry: () -> Unit = {},
)

internal typealias OverviewLoad = OverviewResult<StorageOverview>

@Composable
internal fun rememberOverviewLoad(state: AppUiState): OverviewLoad =
    rememberOverviewResult(state, active = true) { it }

@Composable
internal fun <T> rememberOverviewResult(
    state: AppUiState,
    active: Boolean,
    project: (StorageOverview) -> T,
): OverviewResult<T> {
    val context = LocalContext.current.applicationContext
    if (state.catalogAvailability != MediaCatalogAvailability.READY) return OverviewResult()
    var attempt by remember { mutableIntStateOf(0) }
    val storage = remember(state.items, state.duplicates, state.duplicateKeepers, state.protectedFolders,
        state.reviewEntries, state.similarGroups, state.burstGroups, state.scan.phase, state.access, attempt) {
        mutableStateOf(OverviewResult<T>())
    }
    // A changed catalog gets a new state object. A late response cannot publish into it.
    if (active && storage.value.value == null && !storage.value.failed) LaunchedEffect(storage) {
        storage.value = try {
            val notes = withContext(Dispatchers.IO) { loadVideoReviewNotes(context) }
            OverviewResult(withContext(Dispatchers.Default) { project(storageOverview(state, notes)) })
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            OverviewResult(failed = true, retry = { attempt++ })
        }
    }
    return storage.value
}

@Composable
internal fun OverviewNotice(load: OverviewLoad) {
    CatalogNotice(
        if (load.failed) MediaCatalogAvailability.ERROR else MediaCatalogAvailability.LOADING,
        CatalogRecovery(retry = load.retry),
        errorMessage = "정리 후보를 확인하지 못했어요",
        loadingMessage = "검토할 파일을 확인하고 있습니다.",
    )
}

@Composable
internal fun StorageGoalScreen(
    state: AppUiState,
    onBack: () -> Unit,
    onReview: (List<MediaItem>) -> Unit,
    onOpenMedia: (MediaItem) -> Unit,
    onDuplicates: () -> Unit,
    onFolders: () -> Unit,
    recovery: CatalogRecovery = CatalogRecovery(),
) {
    val load = rememberOverviewLoad(state)
    val overview = load.value
    Column(Modifier.widthIn(max = 760.dp).fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction("정리로 돌아가기", Icons.AutoMirrored.Outlined.ArrowBack, onClick = onBack)
            Text("목표 용량 정리", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        }
        if (overview == null) {
            if (state.catalogAvailability != MediaCatalogAvailability.READY) {
                CatalogNotice(state.catalogAvailability, recovery)
            } else OverviewNotice(load)
            return@Column
        }
        val volumes = remember(overview) {
            overview.usage.map { it.volume }.distinct().sortedBy { it != "external_primary" }
        }
        var preferred by rememberSaveable { mutableStateOf<String?>(null) }
        val volume = preferred?.takeIf { it in volumes } ?: volumes.firstOrNull()
        var input by rememberSaveable { mutableStateOf("1") }
        val target = parseGoalBytes(input)
        val candidates = remember(overview, volume) { overview.review.filter { it.volume == volume } }
        val plan = remember(candidates, target) { target?.let { goalReview(candidates, it) } }
        val copies = remember(overview) { overview.duplicateCopies.mapTo(hashSetOf()) { it.uri } }
        // Selections belong only to the current versions and goal. No persisted move intent.
        val selected = remember(overview, volume, target) { mutableStateMapOf<String, MediaItem>() }
        var preview by remember(overview, volume, target) { mutableStateOf<MediaItem?>(null) }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text("검토할 파일의 합계를 정하세요. 휴지통 이동 후에도 여유 공간은 바로 늘지 않을 수 있습니다.",
                    style = MaterialTheme.typography.bodyMedium)
                if (state.access == MediaAccess.PARTIAL) Text("허용한 항목 기준", color = Muted)
            }
            if (volume != null) item {
                if (volumes.size > 1) FilterDropdown("저장장치", storageVolumeLabel(volume),
                    volumes.map { it to storageVolumeLabel(it) }) { preferred = it }
                else Text(storageVolumeLabel(volume), color = Muted, style = MaterialTheme.typography.bodySmall)
            }
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (gb in listOf("1", "3", "5")) {
                        ActionButton("$gb GB", { input = gb }, Modifier.weight(1f), filled = input == gb)
                    }
                }
            }
            item {
                OutlinedTextField(
                    value = input, onValueChange = { if (it.length <= 10 && it.all { c -> c in '0'..'9' }) input = it },
                    modifier = Modifier.fillMaxWidth(), label = { Text("목표 직접 입력 (GB)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true, isError = target == null,
                )
                if (target == null) Text("1 이상의 정수를 입력해 주세요.", color = MaterialTheme.colorScheme.error)
            }
            if (plan != null) {
                item {
                    Text("검토 후보 ${plan.files.size}개 · ${bytesLabel(plan.bytes)}", style = MaterialTheme.typography.titleMedium)
                    Text(when {
                        plan.difference < 0 -> "목표까지 ${bytesLabel(-plan.difference)} 부족"
                        plan.difference > 0 -> "마지막 파일 포함 시 ${bytesLabel(plan.difference)} 초과"
                        else -> "검토 후보의 합계가 목표와 같습니다."
                    }, color = Muted)
                    Text("검사가 끝난 중복 사본을 먼저 보여 드립니다. 사진이나 영상을 눌러 확인하고 직접 선택하세요.",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                    if (plan.files.size > SelectionPolicy.MAX_SELECTION_SIZE) Text("한 번에 최대 500개까지 선택할 수 있습니다.")
                    if (state.scan.phase != ScanPhase.COMPLETE) TextAction("중복 검사 확인", onDuplicates)
                    if (plan.difference < 0) TextAction("폴더별 용량 보기", onFolders)
                }
                items(plan.files, key = { it.uri }) { file ->
                    val checked = selected.containsKey(file.uri)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).plainClick { preview = file },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            MediaThumbnail(file, Modifier.size(68.dp))
                            Column(Modifier.weight(1f)) {
                                Text(file.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val type = when {
                                    file.uri in copies -> "중복 사본"
                                    file.kind == MediaKind.VIDEO -> "동영상"
                                    else -> "사진"
                                }
                                Text("$type · ${bytesLabel(file.sizeBytes)}", style = MaterialTheme.typography.titleSmall)
                                Text(file.relativePath, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall, color = Muted)
                            }
                        }
                        SelectBox(checked, checked || selected.size < SelectionPolicy.MAX_SELECTION_SIZE,
                            "${file.displayName} 이동 후보 선택", {
                                if (checked) selected.remove(file.uri)
                                else if (selected.size < SelectionPolicy.MAX_SELECTION_SIZE) selected[file.uri] = file
                            })
                    }
                }
            }
        }
        if (selected.isNotEmpty()) {
            val current = selected.values.toList()
            ActionButton("선택 ${current.size}개 · ${bytesLabel(FolderStoragePolicy.sumSizes(current))} 이동 검토",
                { onReview(current) }, Modifier.fillMaxWidth().padding(vertical = 8.dp), filled = true)
        }
        preview?.let { MediaPreviewDialog(it, { preview = null }, onOpenMedia) }
    }
}
