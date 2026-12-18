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

import androidx.compose.ui.semantics.contentDescription
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.lazy.LazyListScope

@Composable
internal fun ToolPicker(
    files: List<MediaItem>, limit: Int, action: String, openMedia: (MediaItem) -> Unit,
    onSubmit: (List<MediaItem>) -> Unit, enabled: Boolean = true, empty: String = "해당 파일이 없습니다.",
    header: LazyListScope.() -> Unit = {},
) {
    var selected by remember(files) { mutableStateOf(emptyList<MediaItem>()) }
    var preview by remember(files) { mutableStateOf<MediaItem?>(null) }
    val ids = remember(selected) { selected.mapTo(hashSetOf()) { it.uri } }
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            header()
            item { Text(if (files.isEmpty()) empty else "파일을 눌러 미리보기 · 최대 ${limit}개 선택", color = Muted) }
            items(files, key = { it.uri }) { file ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).plainClick { preview = file }, verticalAlignment = Alignment.CenterVertically) {
                        MediaThumbnail(file, Modifier.size(64.dp))
                        Column(Modifier.padding(8.dp)) {
                            Text(file.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(bytesLabel(file.sizeBytes), color = Muted)
                        }
                    }
                    val checked = file.uri in ids
                    Checkbox(checked, { selected = if (it) selected + file else selected - file },
                        Modifier.semantics { contentDescription = "${file.displayName} 선택" },
                        enabled = enabled && (checked || selected.size < limit))
                }
            }
        }
        ActionButton("${selected.size}개 · ${bytesLabel(FolderStoragePolicy.sumSizes(selected))} $action",
            { onSubmit(selected); selected = emptyList() },
            Modifier.fillMaxWidth().padding(vertical = 8.dp), filled = true,
            enabled = enabled && selected.isNotEmpty() && selected.size <= limit)
    }
    preview?.let { MediaPreviewDialog(it, { preview = null }, openMedia) }
}
