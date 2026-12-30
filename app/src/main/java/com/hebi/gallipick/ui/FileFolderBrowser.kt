package com.hebi.gallipick.ui

import androidx.compose.foundation.layout.*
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
import com.hebi.gallipick.domain.MediaItem
import com.hebi.gallipick.domain.MediaKind
import com.hebi.gallipick.domain.storageVolumeLabel
import kotlinx.coroutines.Dispatchers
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
        }
    }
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
