package com.hebi.gallipick.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.AppUiState
import com.hebi.gallipick.MediaAccess
import com.hebi.gallipick.domain.FolderStoragePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

private data class FolderSetting(val path: String, val count: Int, val bytes: Long) {
    val title get() = path.trimEnd('/').ifEmpty { "기본 폴더" }
}

@Composable
internal fun ProtectedFolderSettings(
    state: AppUiState,
    individualProtection: Flow<Set<String>>,
    onChange: (String, Boolean) -> Unit,
    close: () -> Unit,
) {
    BackHandler(onBack = close)
    val available = state.access != MediaAccess.NONE && !state.loading && state.catalogError == null &&
        state.catalogReady
    val paths = state.protectedFolders
    val snapshot = remember(state.access, available, state.items, paths) { Any() }
    var folders by remember(snapshot) { mutableStateOf<List<FolderSetting>?>(null) }
    var pendingPath by remember(snapshot) { mutableStateOf<String?>(null) }
    var query by remember(state.access) { mutableStateOf("") }
    LaunchedEffect(snapshot) {
        if (!available) return@LaunchedEffect
        folders = withContext(Dispatchers.Default) {
            val direct = state.items.filterNot { it.isTrashed }.groupBy { normalizeUiFolder(it.relativePath) }
            (paths + direct.keys).map { path ->
                val files = direct[path].orEmpty()
                FolderSetting(path, files.size, FolderStoragePolicy.sumSizes(files))
            }.sortedWith(compareByDescending<FolderSetting> { it.path in paths }.thenBy { it.path })
        }
    }
    val visible = remember(folders, query) {
        folders.orEmpty().filter { it.title.contains(query.trim(), ignoreCase = true) }
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 660.dp).fillMaxSize().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction("설정으로 돌아가기", Icons.AutoMirrored.Outlined.ArrowBack, onClick = close)
                Text("보호 폴더", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
                item {
                    Text("직접 보호한 폴더 ${paths.size}개", style = MaterialTheme.typography.titleSmall)
                    Text("목록의 수는 각 폴더에 바로 들어 있는 파일만 세요. 보호 범위는 적용 전에 다시 확인할 수 있어요.",
                        style = MaterialTheme.typography.bodyMedium, color = Muted)
                }
                if (available && !folders.isNullOrEmpty()) item {
                    OutlinedTextField(
                        query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
                        placeholder = { Text("폴더 이름 또는 경로 검색") },
                        leadingIcon = { GalliIcon(Icons.Outlined.Search, null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) IconAction("검색어 지우기", Icons.Outlined.Close) { query = "" }
                        },
                    )
                }
                if (visible.isEmpty()) item {
                    Text(when {
                        state.access == MediaAccess.NONE -> "설정에서 사진과 영상 접근을 허용해 주세요."
                        state.catalogError != null -> "파일 목록을 다시 불러온 뒤 확인해 주세요."
                        folders == null -> "폴더를 확인하고 있어요."
                        query.isNotBlank() -> "일치하는 폴더가 없어요."
                        else -> "현재 접근할 수 있는 폴더가 없어요."
                    }, color = Muted, style = MaterialTheme.typography.bodyMedium)
                }
                items(visible, key = { "folder/${it.path}" }) { entry ->
                    val path = entry.path
                    val direct = path in paths
                    val parent = paths.firstOrNull { it.isNotEmpty() && it != path && path.startsWith(it) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(entry.title, style = MaterialTheme.typography.bodyLarge)
                            Text("${entry.count}개 · ${bytesLabel(entry.bytes)}",
                                style = MaterialTheme.typography.bodyMedium, color = Muted)
                            if (parent != null) Text("상위 ${parent.trimEnd('/')} 폴더에서 보호 중",
                                style = MaterialTheme.typography.bodyMedium, color = Primary)
                        }
                        if (direct || parent == null) {
                            val label = if (direct) "보호 해제" else "보호"
                            TextAction(label, { pendingPath = path },
                                Modifier.semantics { contentDescription = "${entry.title} $label" })
                        }
                    }
                }
            }
        }
    }
    pendingPath?.let { path ->
        FolderProtectionDialog(path, paths, state.items, individualProtection, onChange, dismiss = { pendingPath = null })
    }
}
