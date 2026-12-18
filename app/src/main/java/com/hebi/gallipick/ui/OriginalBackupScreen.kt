package com.hebi.gallipick.ui

import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.AppViewModel
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.data.*
import com.hebi.gallipick.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

private const val BACKUP_LIMIT = 20

internal class BackupReview(val files: List<MediaItem>, private val access: MediaAccess) {
    fun canStart(state: AppUiState): Boolean =
        state.catalogAvailability == MediaCatalogAvailability.READY && canContinue(state)

    fun canContinue(state: AppUiState): Boolean {
        if (access == MediaAccess.NONE || (access == MediaAccess.FULL && state.access != access)) return false
        if (files.size !in 1..BACKUP_LIMIT) return false
        val remaining = files.associateByTo(mutableMapOf<String, MediaItem>()) { it.uri }
        if (remaining.size != files.size) return false
        when (state.catalogAvailability) {
            // Returning from another activity briefly clears the catalog. copyOriginal still
            // checks the provider before and after every write, including during this refresh.
            MediaCatalogAvailability.LOADING -> return true
            MediaCatalogAvailability.READY -> Unit
            else -> return false
        }
        for (item in state.items) {
            val old = remaining.remove(item.uri) ?: continue
            if (!supportsBackup(old) || !supportsBackup(item) || !MediaCachePolicy.sameVersion(old, item)) return false
            if (remaining.isEmpty()) return true
        }
        return false
    }
}

@Composable
internal fun OriginalBackupScreen(
    state: AppUiState, vm: AppViewModel, back: () -> Unit, openMedia: (MediaItem) -> Unit,
    recovery: CatalogRecovery, backLabel: String, exit: ToolExitGuard,
) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var network by remember { mutableStateOf(false) }
    var tree by remember { mutableStateOf<Uri?>(null) }
    var picking by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { picked ->
        picking = false
        if (picked != null && vm.ui.value.access != MediaAccess.NONE) tree = picked
    }
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var review by remember { mutableStateOf<BackupReview?>(null) }
    val results = remember { mutableStateListOf<String>() }
    var job by remember { mutableStateOf<Job?>(null) }
    var stopping by remember { mutableStateOf(false) }
    // Only a flag survives recreation. Never restore a job, credentials, paths or a file list.
    var interrupted by rememberSaveable { mutableStateOf(false) }
    BindToolExit(exit) { job?.let { ToolWork(ToolWorkKind.BACKUP, it) } }

    val files = remember(state.items) { state.items.filter(::supportsBackup).sortedByDescending { it.sizeBytes } }
    val ready = state.catalogAvailability == MediaCatalogAvailability.READY
    val selected = review
    val current = remember(state.catalogAvailability, state.items, state.access, selected) {
        selected?.canContinue(state) != false
    }
    fun stop() {
        val active = job ?: return
        if (stopping) return
        stopping = true
        active.cancel()
    }
    LaunchedEffect(state.access, current) {
        if (!current || state.access == MediaAccess.NONE) {
            stop()
            if (review != null && message.isEmpty()) notice = "파일이나 접근 권한이 바뀌었습니다. 다시 선택해 주세요."
            review = null
            password = ""
            user = ""
            url = ""
            tree = null
            results.clear()
        }
    }
    val destination = if (network) url else tree?.let {
        runCatching { "${it.authority} · ${DocumentsContract.getTreeDocumentId(it)}" }.getOrNull()
    }.orEmpty()
    val valid = if (network) {
        validWebDavFolder(url) && user.isNotBlank() && ':' !in user &&
            user.none { it.isISOControl() } && password.isNotEmpty() && password.none { it.isISOControl() }
    } else tree != null && destination.isNotEmpty() && !picking

    fun start() {
        val request = review ?: return
        if (job != null || message.isNotEmpty() || !valid || !request.canStart(vm.ui.value)) return
        val batch = request.files
        val folder = if (network) null else checkNotNull(tree)
        val endpoint = url
        val login = user
        val secret = password
        password = ""
        results.clear()
        interrupted = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            job = coroutineContext.job
            var count = 0
            try {
                for ((index, file) in batch.withIndex()) {
                    ensureActive()
                    if (!request.canContinue(vm.ui.value)) throw CancellationException()
                    message = "원본 복사 및 재검증 중 · ${index + 1} / ${batch.size}"
                    var attempted = ""
                    try {
                        val name = copyOriginal(app, vm.repository, file) { name, source ->
                            attempted = name
                            if (folder != null) backupToTree(app, folder, name, file, source)
                            else backupToWebDav(endpoint, login, secret, name, file, source)
                        }
                        ensureActive()
                        results.add("확인 · ${file.displayName} → $name")
                        count++
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) {
                        ensureActive()
                        results.add("확인 실패 · ${file.displayName} $attempted")
                        // Avoid repeated writes when a drive is disconnected or a server rejects credentials.
                        break
                    }
                }
                message = "원본 유지 · 총 ${batch.size}개 중 ${count}개 복사 검증 완료" +
                    if (count < batch.size) "\n오류가 발생해 중지했습니다. 권한·연결·남은 공간을 확인하세요. 대상에 일부 파일이 남을 수 있습니다." else ""
            } catch (cancel: CancellationException) {
                val reason = if (review == null || !request.canContinue(vm.ui.value)) {
                    "파일이나 접근 권한을 확인할 수 없어 중지했습니다."
                } else "백업을 중지했습니다."
                message = "$reason 원본은 유지되며 대상에 일부 파일이 남을 수 있습니다."
                throw cancel
            } finally {
                interrupted = false
                stopping = false
                job = null
            }
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ToolHeader("외부 원본 백업", back, backLabel)
        when {
            job != null || message.isNotEmpty() || interrupted -> LazyColumn(
                Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
            ) {
                item {
                    Text(when {
                        stopping -> "백업을 중지하고 있습니다."
                        job == null && interrupted -> "이전 백업 결과를 확인할 수 없습니다. 자동으로 다시 복사하지 않습니다. " +
                            "원본은 유지되며 외부 폴더에 일부 파일이 남을 수 있습니다. 다시 시작하기 전에 대상 폴더를 확인해 주세요."
                        else -> message
                    }, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                }
                item {
                    when {
                        job != null -> ActionButton("중지", ::stop, enabled = !stopping)
                        interrupted -> ActionButton("원본 목록 다시 조회", {
                            if (interrupted) {
                                interrupted = false
                                recovery.retry()
                            }
                        })
                        else -> TextAction("새 백업", {
                            results.clear()
                            review = null
                            message = ""
                        })
                    }
                }
                if (ready && current) items(results) { Text(it) }
            }
            !ready -> CatalogNotice(state.catalogAvailability, recovery)
            current && selected != null -> LazyColumn(
                Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 12.dp),
            ) {
                item { Text("대상 · $destination", style = MaterialTheme.typography.titleMedium) }
                item {
                    Text("위치와 촬영 정보도 함께 복사됩니다. 신뢰하는 폴더인지 확인해 주세요. " +
                        "오류가 나면 즉시 멈추며 외부 폴더에 일부 파일이 남을 수 있습니다. 사본은 자동으로 삭제하지 않습니다.")
                }
                if (network) item {
                    Text("사본을 다시 내려받아 원본과 비교합니다. 데이터 요금이 발생할 수 있습니다.")
                }
                items(selected.files, key = { it.uri }) {
                    Text("${it.displayName} · ${bytesLabel(it.sizeBytes)}")
                }
                item {
                    ActionButton("${selected.files.size}개 · ${bytesLabel(FolderStoragePolicy.sumSizes(selected.files))} 복사 시작",
                        ::start, Modifier.fillMaxWidth(), filled = true, enabled = valid)
                    TextAction("취소", {
                        if (job == null) {
                            review = null
                            password = ""
                        }
                    }, Modifier.fillMaxWidth())
                }
            }
            else -> ToolPicker(files, BACKUP_LIMIT, "백업 검토", openMedia, {
                if (review == null && it.isNotEmpty()) {
                    notice = ""
                    review = BackupReview(it, state.access)
                }
            }, enabled = valid) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ActionButton("USB·폴더", { network = false; password = ""; user = ""; url = "" }, Modifier.weight(1f), filled = !network)
                        ActionButton("NAS·PC", { network = true; tree = null }, Modifier.weight(1f), filled = network)
                    }
                }
                if (notice.isNotBlank()) item { Text(notice) }
                if (network) {
                    item { Text("유효한 인증서가 있는 HTTPS WebDAV 폴더와 Basic 인증이 필요합니다. 앱 전용 암호를 권장합니다. 로그인 정보는 저장하지 않습니다.") }
                    item {
                        CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
                            OutlinedTextField(url, { url = it.trim() }, Modifier.fillMaxWidth(), label = { Text("HTTPS 폴더 주소") }, singleLine = true)
                            OutlinedTextField(user, { user = it }, Modifier.fillMaxWidth(), label = { Text("계정") }, singleLine = true)
                            VaultPasswordField(password, { password = it }, "암호", true)
                            if (url.isNotEmpty() && !validWebDavFolder(url)) Text("계정이나 쿼리 문자가 없는 HTTPS 폴더 주소를 입력하세요.")
                        }
                    }
                } else {
                    item { Text("USB 저장장치나 Android 파일 앱에서 읽기·쓰기와 파일 크기 확인이 가능한 폴더를 선택하세요.") }
                    item {
                        ActionButton("대상 폴더 선택", {
                            if (!picking) {
                                picking = true
                                notice = ""
                                try { picker.launch(null) }
                                catch (_: android.content.ActivityNotFoundException) {
                                    picking = false
                                    notice = "기기에서 폴더 선택을 지원하지 않습니다."
                                } catch (_: SecurityException) {
                                    picking = false
                                    notice = "파일 앱에 접근할 수 없습니다. 권한을 확인해 주세요."
                                }
                            }
                        }, enabled = !picking)
                        if (tree != null) Text(destination)
                    }
                }
                item {
                    Text("원본은 그대로 두고 새 이름으로 복사한 뒤 SHA-256으로 검증합니다. 백업할 수 있는 형식만 표시합니다.",
                        style = MaterialTheme.typography.bodySmall, color = Muted)
                }
            }
        }
    }
}
