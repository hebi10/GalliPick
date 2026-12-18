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
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.OutlinedTextField
import com.hebi.gallipick.data.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun OriginalBackupScreen(
    state: AppUiState, vm: AppViewModel, back: () -> Unit, openMedia: (MediaItem) -> Unit,
    recovery: CatalogRecovery, backLabel: String,
) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var network by remember { mutableStateOf(false) }
    var tree by remember { mutableStateOf<Uri?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree = it }
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var requested by remember { mutableStateOf(emptyList<MediaItem>()) }
    val results = remember { mutableStateListOf<String>() }
    var job by remember { mutableStateOf<Job?>(null) }
    val files = remember(state.items) { state.items.filter(::supportsBackup).sortedByDescending { it.sizeBytes } }
    val ready = state.catalogAvailability == MediaCatalogAvailability.READY
    val selectionCurrent = remember(ready, files, requested) {
        ready && (requested.isEmpty() || requested.all { old ->
            files.any { it.uri == old.uri && MediaCachePolicy.sameVersion(old, it) }
        })
    }
    LaunchedEffect(selectionCurrent, job) {
        if (!selectionCurrent && job == null) {
            requested = emptyList()
            password = ""
        }
    }
    LaunchedEffect(state.access) {
        if (state.access == MediaAccess.NONE) {
            job?.cancel()
            requested = emptyList()
            password = ""
            results.clear()
        }
    }
    val valid = if (network) validWebDavFolder(url) && user.isNotBlank() && ':' !in user && password.isNotEmpty() else tree != null
    val destination = if (network) url else tree?.let {
        runCatching { "${it.authority} · ${DocumentsContract.getTreeDocumentId(it)}" }.getOrNull()
    }.orEmpty()

    fun start() {
        val batch = requested
        if (!selectionCurrent || job != null || batch.size !in 1..20 || !valid) return
        val folder = if (network) null else checkNotNull(tree)
        val endpoint = url
        val login = user
        val secret = password
        password = ""
        results.clear()
        requested = emptyList()
        job = scope.launch {
            var count = 0
            try {
                for ((index, file) in batch.withIndex()) {
                    ensureActive()
                    message = "원본 복사 및 재검증 중 · ${index + 1} / ${batch.size}"
                    var attempted = ""
                    try {
                        val name = copyOriginal(app, vm.repository, file) { name, source ->
                            attempted = name
                            if (folder != null) backupToTree(app, folder, name, file, source)
                            else backupToWebDav(endpoint, login, secret, name, file, source)
                        }
                        results.add("확인 · ${file.displayName} → $name")
                        count++
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) {
                        results.add("확인 실패 · ${file.displayName} $attempted")
                        // Avoid repeated writes when a drive is disconnected or a server rejects credentials.
                        break
                    }
                }
                message = "원본 유지 · 총 ${batch.size}개 중 ${count}개 복사 검증 완료" +
                    if (count < batch.size) "\n오류가 발생해 중지했습니다. 권한·연결·남은 공간을 확인하세요. 대상에 일부 파일이 남을 수 있습니다." else ""
            } catch (cancel: CancellationException) {
                message = "중지했습니다. 원본은 유지되며 대상에 일부 파일이 남을 수 있습니다."
                throw cancel
            } finally { job = null }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ToolHeader("외부 원본 백업", back, backLabel)
        when {
            job != null || results.isNotEmpty() -> {
                Text(message)
                if (job != null) ActionButton("중지", { job?.cancel() })
                else TextAction("새 백업", { results.clear(); message = "" })
                LazyColumn { items(results) { Text(it, Modifier.padding(vertical = 6.dp)) } }
            }
            !ready -> CatalogNotice(state.catalogAvailability, recovery)
            selectionCurrent && requested.isNotEmpty() -> {
                Text("대상 · $destination", maxLines = 4, overflow = TextOverflow.Ellipsis)
                Text("파일에 포함된 위치·촬영 정보도 함께 복사됩니다. 신뢰하는 대상인지 확인하세요. 저장한 사본은 그대로 두며 자동으로 삭제하지 않습니다.")
                if (network) Text("재검증을 위해 업로드 후 다시 내려받아 비교합니다. 데이터 요금이 발생할 수 있습니다.")
                LazyColumn(Modifier.weight(1f)) {
                    items(requested, key = { it.uri }) {
                        Text("${it.displayName} · ${bytesLabel(it.sizeBytes)}", Modifier.padding(vertical = 6.dp))
                    }
                }
                TextAction("취소", { requested = emptyList(); password = "" })
                ActionButton("${requested.size}개 · ${bytesLabel(FolderStoragePolicy.sumSizes(requested))} 복사 시작", ::start,
                    Modifier.fillMaxWidth(), filled = true, enabled = valid)
            }
            else -> ToolPicker(files, 20, "백업 검토", openMedia, { requested = it }, enabled = valid) {
                item {
                    Row {
                        ActionButton("USB·폴더", { network = false; password = ""; user = ""; url = "" }, Modifier.weight(1f), filled = !network)
                        ActionButton("NAS·PC", { network = true; tree = null }, Modifier.weight(1f), filled = network)
                    }
                    if (network) {
                        Text("인증서가 유효한 HTTPS WebDAV 폴더와 Basic 인증이 필요합니다. 앱 전용 암호를 권장합니다. 로그인 정보는 저장하지 않습니다.")
                        OutlinedTextField(url, { url = it.trim() }, Modifier.fillMaxWidth(), label = { Text("HTTPS 폴더 주소") }, singleLine = true)
                        OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text("계정") }, singleLine = true)
                        VaultPasswordField(password, { password = it }, "암호", true)
                        if (url.isNotEmpty() && !validWebDavFolder(url)) Text("계정이나 쿼리 문자가 없는 HTTPS 폴더 주소를 입력하세요.")
                    } else {
                        Text("USB 저장장치 또는 Android 파일 앱의 전용 폴더를 선택하세요. 새 파일의 크기를 확인하고 읽기·쓰기가 가능한 폴더만 지원합니다.")
                        ActionButton("대상 폴더 선택", {
                            try { picker.launch(null) }
                            catch (_: android.content.ActivityNotFoundException) { message = "기기에서 폴더 선택을 지원하지 않습니다." }
                        })
                        if (tree != null) Text(destination)
                    }
                    Text("선택한 사진과 영상은 고유한 이름으로 복사하고 SHA-256을 대조합니다. 화면을 벗어나면 중지되며 대상에 부분 파일이 남을 수 있습니다. 지원되는 형식만 표시됩니다.",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                    if (message.isNotBlank()) Text(message)
                }
            }
        }
    }
}
