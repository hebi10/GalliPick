package com.hebi.gallipick.ui

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.data.*
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val COMPRESSION_LIMIT = 10
private const val ACCESS_INTERRUPTED = "파일 접근이 바뀌어 중지했습니다. 원본과 저장을 마친 사본은 남습니다."

internal fun compressionBytes(copies: List<CompressedCopy>): Long =
    copies.fold(0L) { total, copy ->
        if (copy.bytes > Long.MAX_VALUE - total) Long.MAX_VALUE else total + copy.bytes
    }

internal fun compressionSaveLabel(copies: List<CompressedCopy>) =
    "사본 ${copies.size}개 저장 · 추가 ${bytesLabel(compressionBytes(copies))}"

internal fun compressionAccessLost(startedWith: MediaAccess?, batch: List<MediaItem>, state: AppUiState): Boolean =
    state.access == MediaAccess.NONE ||
        (startedWith == MediaAccess.FULL && state.access == MediaAccess.PARTIAL) ||
        (state.access == MediaAccess.PARTIAL && state.catalogAvailability == MediaCatalogAvailability.READY &&
            batch.any { old -> state.items.none { !it.isTrashed && MediaCachePolicy.sameVersion(old, it) } })

private fun compressionProblem(error: Exception): String = when ((error as? CompressionException)?.failure) {
    CompressionFailure.SOURCE_UNAVAILABLE -> "원본이 바뀌었거나 접근할 수 없습니다."
    CompressionFailure.CACHE_FULL -> "압축에 필요한 임시 공간이 부족합니다."
    CompressionFailure.DESTINATION_FULL -> "저장 공간이 부족합니다. 사본 수를 줄여 주세요."
    CompressionFailure.DESTINATION_UNAVAILABLE -> "저장소 연결을 확인해 주세요."
    CompressionFailure.NOT_SMALLER -> "원본보다 작아지지 않은 사본은 제외했습니다."
    CompressionFailure.INVALID_COPY -> "사본 검증에 실패했습니다."
    null -> if (error is IllegalArgumentException) "파일 형식이나 크기를 확인해 주세요."
        else "파일을 처리하지 못했습니다. 파일과 저장소를 확인해 주세요."
}

@Composable
internal fun CompressionScreen(
    state: AppUiState, vm: AppViewModel, back: () -> Unit, openMedia: (MediaItem) -> Unit,
    exit: ToolExitGuard, recovery: CatalogRecovery,
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val files = remember(state.items) {
        state.items.filter { !it.isTrashed && it.sizeBytes > 0 }.sortedByDescending { it.sizeBytes }
    }
    val ready = state.catalogAvailability == MediaCatalogAvailability.READY
    val copies = remember { mutableStateListOf<CompressedCopy>() }
    var job by remember { mutableStateOf<Job?>(null) }
    var saving by remember { mutableStateOf(false) }
    var stopping by remember { mutableStateOf(false) }
    var compact by remember { mutableStateOf(false) }
    // Persist only a notice. Never restore a URI, draft, destination or pending write.
    var interrupted by rememberSaveable { mutableStateOf(false) }
    var message by remember { mutableStateOf(if (interrupted)
        "이전 작업이 중단되었습니다. 원본과 저장된 사본을 확인한 뒤 다시 선택해 주세요." else "") }
    var startedWith by remember { mutableStateOf<MediaAccess?>(null) }
    var batch by remember { mutableStateOf(emptyList<MediaItem>()) }
    val lostAccess by rememberUpdatedState(remember(startedWith, batch, state.access, state.items, ready) {
        compressionAccessLost(startedWith, batch, state)
    })

    fun stop() {
        val running = job ?: return
        if (!stopping) {
            stopping = true
            running.cancel()
        }
    }

    fun discard() {
        copies.forEach { it.file.delete() }
        copies.clear()
        batch = emptyList()
        startedWith = null
        interrupted = false
    }

    BindToolExit(exit) {
        when {
            job != null -> ToolWork(if (saving) ToolWorkKind.SAVE else ToolWorkKind.PREPARE, job, ::discard)
            copies.isNotEmpty() -> ToolWork(ToolWorkKind.DRAFT, discard = ::discard)
            else -> null
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            // A writer still owns its input until its finally block runs.
            if (job != null) job?.cancel() else discard()
        }
    }
    LaunchedEffect(lostAccess) {
        if (lostAccess && startedWith != null) {
            if (job != null) stop() else discard()
            message = ACCESS_INTERRUPTED
        }
    }

    fun prepare(selected: List<MediaItem>) {
        if (!ready || lostAccess || job != null || copies.isNotEmpty() || selected.size !in 1..COMPRESSION_LIMIT) return
        val mode = compact
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            job = coroutineContext.job
            saving = false
            startedWith = state.access
            batch = selected
            interrupted = true
            val problems = linkedSetOf<String>()
            var reviewing = false
            try {
                for ((index, file) in selected.withIndex()) {
                    ensureActive()
                    if (compressionAccessLost(startedWith, batch, vm.ui.value)) throw SecurityException()
                    message = "압축 중 · ${index + 1} / ${selected.size}"
                    var pending: CompressedCopy? = null
                    try {
                        val result = withContext(Dispatchers.IO) {
                            prepareCompressedCopy(context, vm.repository, file, mode).also { pending = it }
                        }
                        copies.add(result)
                        pending = null
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (denied: SecurityException) {
                        throw denied
                    } catch (error: Exception) {
                        problems.add(compressionProblem(error))
                    } finally {
                        pending?.file?.delete()
                    }
                }
                ensureActive()
                batch = copies.map { it.source }
                reviewing = copies.isNotEmpty()
                message = when {
                    !reviewing -> "압축할 수 있는 사본이 없습니다."
                    problems.isNotEmpty() -> "${selected.size - copies.size}개 제외"
                    else -> ""
                } + problems.joinToString("") { "\n$it" }
            } catch (cancel: CancellationException) {
                message = if (lostAccess) ACCESS_INTERRUPTED else "압축을 중지했습니다. 원본은 그대로 남습니다."
                throw cancel
            } catch (_: SecurityException) {
                message = ACCESS_INTERRUPTED
            } finally {
                if (!reviewing) discard()
                stopping = false
                job = null
            }
        }
    }

    fun save() {
        if (!ready || lostAccess || job != null || copies.size !in 1..COMPRESSION_LIMIT) return
        val requested = copies.toList()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            job = coroutineContext.job
            saving = true
            var saved = 0
            var keepDrafts = false
            val problems = linkedSetOf<String>()
            try {
                if (compressionAccessLost(startedWith, batch, vm.ui.value)) throw SecurityException()
                message = "저장 공간 확인 중"
                withContext(Dispatchers.IO) { checkCompressionSpace(context, compressionBytes(requested)) }
                for ((index, copy) in requested.withIndex()) {
                    ensureActive()
                    if (compressionAccessLost(startedWith, batch, vm.ui.value)) throw SecurityException()
                    message = "사본 저장 및 검증 중 · ${index + 1} / ${requested.size}"
                    try {
                        withContext(Dispatchers.IO) {
                            publishCompressedCopy(context, vm.repository, copy)
                            // Count a committed row even if cancellation wins the dispatch back to Main.
                            saved++
                        }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (denied: SecurityException) {
                        throw denied
                    } catch (error: Exception) {
                        problems.add(compressionProblem(error))
                    }
                }
                ensureActive()
                message = "사본 ${saved}개 저장 · 원본 유지" +
                    (if (saved < requested.size) " · 실패 ${requested.size - saved}개" else "") +
                    problems.joinToString("") { "\n$it" }
                vm.showMessage(message)
            } catch (cancel: CancellationException) {
                message = if (lostAccess) ACCESS_INTERRUPTED
                    else "저장을 중지했습니다. 원본과 저장된 사본 ${saved}개는 남습니다."
                throw cancel
            } catch (_: SecurityException) {
                message = ACCESS_INTERRUPTED
            } catch (error: Exception) {
                // Before the first write the user can still remove items and retry.
                keepDrafts = saved == 0 && isActive && !lostAccess
                message = compressionProblem(error)
            } finally {
                if (!keepDrafts) discard()
                stopping = false
                job = null
                if (saved > 0 && vm.ui.value.access != MediaAccess.NONE) vm.refresh()
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ToolHeader("사진·동영상 압축", back)
        when {
            job != null -> Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                GalliIllustration(GalliScene.ORGANIZE, Modifier.size(88.dp))
                CompressionStatus(if (stopping) "작업을 중지하고 있습니다." else message)
                Text(if (saving) "중지해도 원본과 저장을 마친 사본은 남습니다."
                    else "중지하면 임시 사본만 지워지고 원본은 남습니다.", color = Muted)
                ActionButton("중지", ::stop, Modifier.fillMaxWidth(), enabled = !stopping)
            }
            !ready -> CatalogNotice(state.catalogAvailability, recovery)
            lostAccess -> CompressionStatus(ACCESS_INTERRUPTED)
            copies.isNotEmpty() -> CompressionReview(copies, { result ->
                if (job == null && copies.remove(result)) {
                    result.file.delete()
                    batch = copies.map { it.source }
                    if (copies.isEmpty()) discard()
                    message = ""
                }
            }, { if (job == null) { discard(); message = "" } }, ::save, message)
            else -> ToolPicker(files, COMPRESSION_LIMIT, "압축 후 비교", openMedia, ::prepare) {
                if (message.isNotEmpty()) item { CompressionStatus(message) }
                item {
                    FilterDropdown("압축 방식", if (compact) "용량 우선" else "화질 우선",
                        listOf(false to "화질 우선 · 사진 2560px / 영상 1080p", true to "용량 우선 · 사진 1600px / 영상 720p")) {
                        compact = it
                    }
                    Text("원본은 그대로 두고 사진은 JPEG, 영상은 MP4 사본을 만듭니다. 압축 중에는 임시 공간이 필요합니다.",
                        style = MaterialTheme.typography.bodyMedium)
                    Text("투명하거나 움직이는 사진 등은 제외될 수 있습니다. 촬영 정보나 색상이 달라질 수 있습니다.",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
        }
    }
}

@Composable
private fun CompressionStatus(message: String) {
    Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium)
}

@Composable
internal fun CompressionReview(
    copies: List<CompressedCopy>, remove: (CompressedCopy) -> Unit, reselect: () -> Unit, save: () -> Unit,
    message: String = "",
) {
    var preview by remember { mutableStateOf<MediaItem?>(null) }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                if (message.isNotEmpty()) CompressionStatus(message)
                Text("원본은 그대로 남고 저장한 사본만큼 공간을 더 사용합니다.",
                    style = MaterialTheme.typography.bodyMedium)
                Text("저장하지 않을 사본은 목록에서 빼 주세요.", style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            items(copies, key = { it.source.uri }) { result ->
                val source = result.source
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(source.displayName, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleSmall)
                    TextAction("빼기", { remove(result) },
                        Modifier.semantics { contentDescription = "${source.displayName} 빼기" })
                }
                Text("원본 ${bytesLabel(source.sizeBytes)} → 사본 ${bytesLabel(result.bytes)}",
                    style = MaterialTheme.typography.bodyMedium, color = Muted)
                Row(Modifier.fillMaxWidth()) {
                    TextAction("원본 보기", { preview = source }, Modifier.weight(1f))
                    TextAction("압축본 보기", {
                        preview = source.copy(uri = Uri.fromFile(result.file).toString(), sizeBytes = result.bytes)
                    }, Modifier.weight(1f))
                }
            }
            item { TextAction("다시 선택", reselect) }
        }
        ActionButton(compressionSaveLabel(copies), save, Modifier.fillMaxWidth().padding(vertical = 8.dp),
            filled = true, enabled = copies.size in 1..COMPRESSION_LIMIT)
    }
    preview?.let { file ->
        Dialog({ preview = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                Column(Modifier.safeDrawingPadding()) {
                    TextAction(if (file.uri.startsWith("file:")) "압축본 닫기" else "원본 닫기", { preview = null })
                    if (file.kind == MediaKind.PHOTO) PhotoPreview(file, Modifier.weight(1f))
                    else VideoPreview(file, Modifier.weight(1f))
                }
            }
        }
    }
}
