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

import android.net.Uri
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.Surface
import com.hebi.gallipick.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun CompressionScreen(state: AppUiState, vm: AppViewModel, back: () -> Unit, openMedia: (MediaItem) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val files = remember(state.items) { state.items.filter { !it.isTrashed && it.sizeBytes > 0 }.sortedByDescending { it.sizeBytes } }
    var job by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf("") }
    var compact by remember { mutableStateOf(false) }
    val copies = remember { mutableStateListOf<CompressedCopy>() }
    var preview by remember { mutableStateOf<MediaItem?>(null) }
    fun discard() {
        copies.forEach { it.file.delete() }
        copies.clear()
    }
    DisposableEffect(Unit) { onDispose { discard() } }

    fun prepare(selected: List<MediaItem>) {
        job = scope.launch {
            try {
                for ((index, file) in selected.withIndex()) {
                    ensureActive()
                    message = "압축 중 · ${index + 1} / ${selected.size}"
                    var pending: CompressedCopy? = null
                    try {
                        val result = withContext(Dispatchers.IO) {
                            prepareCompressedCopy(context, vm.repository, file, compact).also { pending = it }
                        }
                        copies.add(result)
                        pending = null
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { /* Count rejected results below. */ }
                    finally { pending?.file?.delete() }
                }
                val skipped = selected.size - copies.size
                message = "비교 가능 ${copies.size}개 · 제외 ${skipped}개" +
                    if (skipped > 0) "\n형식, 여유 공간, 원본 변경 또는 용량 감소 여부를 확인하세요." else ""
            } catch (cancel: CancellationException) {
                message = "중지했습니다. 비교 가능한 사본 ${copies.size}개"
                throw cancel
            } finally { job = null }
        }
    }

    fun save() {
        val requested = copies.toList()
        job = scope.launch {
            var saved = 0
            try {
                for ((index, copy) in requested.withIndex()) {
                    ensureActive()
                    message = "사본 저장 및 검증 중 · ${index + 1} / ${requested.size}"
                    try {
                        withContext(Dispatchers.IO) { publishCompressedCopy(context, vm.repository, copy) }
                        saved++
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { /* Report only fully published copies. */ }
                }
                message = "사본 ${saved}개 저장 · 실패 ${requested.size - saved}개 · 원본 유지"
                vm.showMessage(message)
                if (saved > 0) vm.refresh()
            } catch (cancel: CancellationException) {
                message = "저장을 중지했습니다. 이미 저장된 사본은 갤러리에 남습니다."
                throw cancel
            } finally { discard(); job = null }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ToolHeader("사진·동영상 압축", back)
        if (message.isNotEmpty()) Text(message)
        if (job != null) {
            Text("화면을 나가면 중지됩니다. 저장을 마친 사본은 유지됩니다.", color = Muted)
            ActionButton("중지", { job?.cancel() })
        } else if (copies.isEmpty()) {
            ToolPicker(files, 10, "압축 후 비교", openMedia, ::prepare) {
                item {
                    FilterDropdown("압축 방식", if (compact) "용량 우선" else "화질 우선",
                        listOf(false to "화질 우선 · 사진 2560px / 영상 1080p", true to "용량 우선 · 사진 1600px / 영상 720p")) {
                        compact = it
                    }
                    Text("일반 사진은 JPEG, 영상은 MP4로 변환합니다. 투명·움직이는 사진 등은 제외될 수 있습니다. 촬영 정보나 색상이 달라질 수 있습니다. 원본은 유지합니다.",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
        } else {
            Text("저장하면 사본 크기만큼 공간이 추가로 필요합니다. 저장하지 않을 항목은 빼 주세요.")
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(copies, key = { it.source.uri }) { result ->
                    val source = result.source
                    Text(source.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${bytesLabel(source.sizeBytes)} → ${bytesLabel(result.bytes)} · ${bytesLabel(source.sizeBytes - result.bytes)} 작아짐")
                    Row {
                        TextAction("원본 보기", { preview = source })
                        TextAction("압축본 보기", {
                            preview = source.copy(uri = Uri.fromFile(result.file).toString(), sizeBytes = result.bytes)
                        })
                        TextAction("빼기", { copies.remove(result); result.file.delete(); message = "" })
                    }
                }
            }
            TextAction("다시 선택", { discard(); message = "" })
            ActionButton("사본 ${copies.size}개 · ${bytesLabel(copies.sumOf { it.bytes })} 저장", ::save,
                Modifier.fillMaxWidth().padding(vertical = 8.dp), filled = true)
        }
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
