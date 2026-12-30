package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hebi.gallipick.data.FolderProtectionScope
import com.hebi.gallipick.data.folderProtectionScope
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.storageVolumeLabel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

internal val FileFolderKeySaver = Saver<FileFolderKey?, List<String>>(
    save = { key -> key?.let { listOf(it.volume, it.path) } },
    restore = { FileFolderKey(it[0], it[1]) },
)

@Composable
internal fun rememberFileFolderIndex(
    current: List<MediaItem>, filtered: List<MediaItem>, protectedFolders: Set<String>,
): FileFolderIndex? {
    // A new snapshot gets a new result holder immediately, including on access reduction.
    val result = remember(current, filtered, protectedFolders) { mutableStateOf<FileFolderIndex?>(null) }
    LaunchedEffect(result) {
        result.value = withContext(Dispatchers.Default) {
            FileFolderIndex.build(current, filtered, protectedFolders)
        }
    }
    return result.value
}

@Composable
internal fun FolderLocation(
    current: FileFolderKey?, folderCount: Int?, onBack: () -> Unit, onExit: () -> Unit,
    protectedFolders: Set<String> = emptySet(), setProtection: ((String, Boolean) -> Unit)? = null,
    items: List<MediaItem> = emptyList(), individualProtection: Flow<Set<String>>? = null,
    defaultFolders: Boolean = false, setDefaultFolders: ((Boolean) -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = GalliUiMetrics.touchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (current == null) {
            GalliIcon(Icons.Outlined.Folder, null, Modifier.size(22.dp), tint = Primary)
            Text(
                folderCount?.let { "기기 폴더 ${it}개" } ?: "기기 폴더",
                Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleSmall, color = Ink,
            )
            TextAction("전체 파일 보기", onExit, Modifier.semantics { contentDescription = "전체 파일 보기" })
        } else {
            IconAction("폴더 목록으로", Icons.AutoMirrored.Outlined.ArrowBack, onClick = onBack)
            Column(Modifier.weight(1f)) {
                Text(current.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall,
                    color = Ink)
                Text(current.location, style = MaterialTheme.typography.bodySmall, color = Muted)
            }
            if (setProtection != null) {
                FolderProtectionAction(current, protectedFolders, items, individualProtection, setProtection)
            }
        }
    }
    if (current == null && setDefaultFolders != null) {
        TextAction(if (defaultFolders) "기본 폴더 보기 해제" else "항상 폴더로 열기",
            { setDefaultFolders(!defaultFolders) }, Modifier.heightIn(min = 48.dp))
    }
}

@Composable
private fun FolderProtectionAction(
    folder: FileFolderKey,
    protectedFolders: Set<String>,
    items: List<MediaItem>,
    individualProtection: Flow<Set<String>>?,
    setProtection: (String, Boolean) -> Unit,
) {
    val path = normalizeUiFolder(folder.path)
    val direct = path in protectedFolders
    val parent = protectedFolders.firstOrNull { it.isNotEmpty() && it != path && path.startsWith(it) }
    val label = when {
        direct -> "폴더 보호 해제"
        parent != null -> "상위 폴더 보호 중"
        else -> "폴더 보호"
    }
    var confirming by remember(folder, protectedFolders, items) { mutableStateOf(false) }
    TextAction(label, { confirming = true }, Modifier.heightIn(min = 48.dp))
    if (confirming) FolderProtectionDialog(
        path, protectedFolders, items, individualProtection,
        onChange = setProtection, dismiss = { confirming = false },
    )
}

@Composable
internal fun FolderProtectionDialog(
    path: String,
    protectedFolders: Set<String>,
    items: List<MediaItem>,
    individualProtection: Flow<Set<String>>?,
    onChange: (String, Boolean) -> Unit,
    dismiss: () -> Unit,
) {
    val direct = path in protectedFolders
    val parent = protectedFolders.firstOrNull { it.isNotEmpty() && it != path && path.startsWith(it) }
    val inheritedOnly = !direct && parent != null
    val scopeKey = remember(path, protectedFolders, items, individualProtection) { Any() }
    var scope by remember(scopeKey) { mutableStateOf<FolderProtectionScope?>(null) }
    var failed by remember(scopeKey) { mutableStateOf(false) }
    LaunchedEffect(scopeKey) {
        suspend fun calculate(individual: Set<String>) {
            scope = null
            scope = withContext(Dispatchers.Default) {
                folderProtectionScope(path, items, protectedFolders, individual)
            }
        }
        try {
            when {
                !direct -> calculate(emptySet())
                individualProtection != null -> individualProtection.collect { calculate(it) }
                else -> failed = true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            scope = null
            failed = true
        }
    }
    val impact = scope
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(when {
            direct -> "폴더 보호 해제"
            inheritedOnly -> "상위 폴더 보호 중"
            else -> "폴더 보호"
        }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(path.trimEnd('/').ifBlank { "기본 폴더" }, style = MaterialTheme.typography.titleMedium)
                Text(if (path.isEmpty()) "모든 기기 저장소에서 기본 폴더에 바로 들어 있는 파일에만 적용해요."
                    else "모든 기기 저장소에서 같은 경로와 하위 폴더에 적용해요.")
                when {
                    failed -> Text("보호 범위를 확인하지 못했어요. 닫고 다시 시도해 주세요.")
                    impact == null -> Text("보호 범위를 확인하고 있어요.")
                    else -> {
                        Text("현재 접근 가능한 파일 기준", style = MaterialTheme.typography.bodyMedium, color = Muted)
                        Text("저장소 ${impact.volumes.size}곳 · 하위 폴더 ${impact.subfolders}개 · 파일 ${impact.files}개")
                        if (impact.volumes.isNotEmpty()) {
                            Text(impact.volumes.joinToString(", ", transform = ::storageVolumeLabel),
                                style = MaterialTheme.typography.bodyMedium, color = Muted)
                        }
                        if (direct) {
                            Text("보호 해제 ${impact.released}개 · 다른 보호 유지 ${impact.files - impact.released}개",
                                style = MaterialTheme.typography.titleSmall)
                            if (impact.releasedFavorites > 0) Text("해제할 파일 중 즐겨찾기 ${impact.releasedFavorites}개는 계속 정리에서 제외돼요.")
                        }
                    }
                }
                Text(when {
                    parent != null -> "상위 폴더 ${parent.trimEnd('/')}의 보호가 유지돼요. 상위 보호는 설정에서 관리할 수 있어요."
                    direct -> "개별 파일 보호와 즐겨찾기는 유지돼요. 파일을 옮기지 않아요."
                    else -> "사진과 영상은 계속 볼 수 있고 정리 후보에서 제외돼요. 파일을 옮기지 않아요."
                })
            }
        },
        confirmButton = {
            TextButton(enabled = impact != null, onClick = {
                dismiss()
                if (!inheritedOnly && impact != null && scope == impact) onChange(path, !direct)
            }) { Text(if (inheritedOnly) "확인" else if (direct) "보호 해제" else "보호하기") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("취소") } },
    )
}

private val FileFolderKey.storage: String
    get() = if (volume.isBlank()) "저장 위치 미상" else storageVolumeLabel(volume)

private val FileFolderKey.location: String
    get() = storage + path.substringBeforeLast('/', "").let {
        if (it.isEmpty()) "" else " · $it"
    }

@Composable
internal fun FileFolderBrowser(
    folders: List<FileFolder>,
    gridView: Boolean,
    gridState: LazyGridState,
    onOpen: (FileFolderKey) -> Unit,
    modifier: Modifier = Modifier,
    protectedFolders: Set<String> = emptySet(),
) {
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    LazyVerticalGrid(
        columns = if (gridView) GridCells.Adaptive(144.dp * scale) else GridCells.Fixed(1),
        state = gridState,
        modifier = modifier.fillMaxWidth().semantics { contentDescription = "기기 폴더 목록" },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(top = 4.dp, bottom = 12.dp),
    ) {
        items(folders, key = { it.key.stableKey }) { folder ->
            val key = folder.key
            val previews: @Composable () -> Unit = {
                for (item in listOfNotNull(folder.photo, folder.video)) {
                    Box(Modifier.size(56.dp).clip(RoundedCornerShape(GalliUiMetrics.buttonCorner))) {
                        MediaThumbnail(item, Modifier.fillMaxSize(), contentDescription = null)
                        if (item.kind == MediaKind.VIDEO) {
                            Surface(Modifier.align(Alignment.BottomEnd), color = AppSurface) {
                                GalliIcon(Icons.Outlined.PlayCircle, null, Modifier.size(20.dp), tint = Ink)
                            }
                        }
                    }
                }
            }
            val details: @Composable () -> Unit = {
                Text(key.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Medium,
                    color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (folder.items.firstOrNull()?.hasFolderProtection(protectedFolders) == true) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        GalliIcon(Icons.Outlined.Shield, null, Modifier.size(16.dp), tint = Primary)
                        Text("폴더 보호 중", style = MaterialTheme.typography.labelMedium, color = Primary)
                    }
                }
                Text(key.location, style = MaterialTheme.typography.bodySmall, color = Muted,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("사진 ${folder.photoCount} · 동영상 ${folder.videoCount}",
                    style = MaterialTheme.typography.bodySmall, color = Ink)
                Text("${folder.items.size}개 · ${bytesLabel(folder.bytes)}",
                    style = MaterialTheme.typography.labelLarge, color = Primary)
            }
            val card = Modifier.fillMaxWidth().galliCardSurface()
                .semantics {
                    role = Role.Button
                    contentDescription = "${key.storage} · ${key.path.ifEmpty { key.title }} 열기"
                }
                .plainClick { onOpen(key) }.padding(10.dp)
            if (gridView) {
                Column(card, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { previews() }
                    details()
                }
            } else {
                Row(card, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) { previews() }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) { details() }
                }
            }
        }
    }
}
